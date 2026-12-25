package com.coolplayer.android;

import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.charset.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;

/** Reads and rewrites the details stored inside music files. The input file is never changed. */
final class TagFile {
  // The same order as the bits of Track.editedFields.
  static final int TITLE = 0, ARTIST = 1, ALBUM = 2, ALBUM_ARTIST = 3, YEAR = 4, DISC = 5, TRACK = 6,
      GENRE = 7, COMPOSER = 8, FIELDS = 9;
  static final int TEXT = 1, LYRICS = 2, COVER = 4, ALL = 7;
  static final int TEXT_LIMIT = 2_000_000;
  private static final int FRAME_LIMIT = 4 * TEXT_LIMIT, COVER_LIMIT = 24 << 20, TAG_LIMIT = 48 << 20;

  enum Kind { MP3, FLAC, MP4, WAV, OGG, AIFF, OTHER }

  /** null keeps what the file has, an empty value removes it. */
  static final class Tags {
    final String[] text = new String[FIELDS];
    String lyrics;
    byte[] cover;

    Tags set(int field, String value) {
      text[field] = value;
      return this;
    }

    boolean empty() {
      for (String s : text) if (s != null) return false;
      return lyrics == null && cover == null;
    }
  }

  /** The message can be shown to the user as it is. */
  static final class Refused extends IOException {
    Refused(String words) { super(words); }
  }

  private static Refused unsupported() {
    return new Refused("이 형식의 파일에는 곡 정보를 저장할 수 없습니다. MP3, FLAC, M4A 파일만 됩니다.");
  }

  private static Refused damaged() {
    return new Refused("파일이 손상되었거나 끝까지 저장되지 않아 곡 정보를 바꿀 수 없습니다.");
  }

  // ---- Random access -------------------------------------------------------------------------

  interface Source extends Closeable {
    long size();

    /** Returns how many bytes were read, 0 at the end. */
    int read(long at, byte[] into, int from, int count) throws IOException;

    default void close() throws IOException {}
  }

  private static final class Channel implements Source {
    private final FileChannel channel;
    private final Closeable owner;
    private final long size;

    Channel(FileChannel channel, Closeable owner) throws IOException {
      this.channel = channel;
      this.owner = owner;
      size = channel.size();
    }

    public long size() { return size; }

    public int read(long at, byte[] into, int from, int count) throws IOException {
      if (at < 0 || at >= size) return 0;
      ByteBuffer b = ByteBuffer.wrap(into, from, count);
      while (b.hasRemaining()) if (channel.read(b, at + b.position() - from) <= 0) break;
      return b.position() - from;
    }

    public void close() throws IOException { owner.close(); }
  }

  private static final class Bytes implements Source {
    private final byte[] data;

    Bytes(byte[] data) { this.data = data; }

    public long size() { return data.length; }

    public int read(long at, byte[] into, int from, int count) {
      if (at < 0 || at >= data.length) return 0;
      int n = (int) Math.min(count, data.length - at);
      System.arraycopy(data, (int) at, into, from, n);
      return n;
    }
  }

  static Source open(File f) throws IOException {
    FileInputStream in = new FileInputStream(f);
    try {
      return new Channel(in.getChannel(), in);
    } catch (IOException e) {
      in.close();
      throw e;
    }
  }

  static Source open(android.content.Context c, String address) throws IOException {
    android.net.Uri uri = android.net.Uri.parse(address);
    if (!"content".equals(uri.getScheme()) && !"file".equals(uri.getScheme()))
      throw new IOException("Not a local file");
    android.os.ParcelFileDescriptor fd = c.getContentResolver().openFileDescriptor(uri, "r");
    if (fd == null) throw new IOException("No file");
    InputStream in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd);
    try {
      if (fd.getStatSize() > 0) return new Channel(((FileInputStream) in).getChannel(), in);
      // Some cloud folders hand out a pipe. Tags are nearly always within the first part.
      byte[] head = new byte[4 << 20];
      int n = 0, got;
      while (n < head.length && (got = in.read(head, n, head.length - n)) > 0) n += got;
      in.close();
      return new Bytes(Arrays.copyOf(head, n));
    } catch (IOException | RuntimeException e) {
      in.close();
      throw e;
    }
  }

  private static byte[] bytes(Source s, long at, long count) throws IOException {
    if (count < 0 || count > TAG_LIMIT || at < 0 || at + count > s.size()) throw new EOFException();
    byte[] b = new byte[(int) count];
    if (s.read(at, b, 0, b.length) != b.length) throw new EOFException();
    return b;
  }

  private static final class Slice {
    final Source source;
    final long at, size;

    Slice(Source source, long at, long size) {
      this.source = source;
      this.at = at;
      this.size = size;
    }

    Slice(byte[] data) { this(new Bytes(data), 0, data.length); }
  }

  private static long total(List<Slice> pieces) {
    long n = 0;
    for (Slice p : pieces) n += p.size;
    return n;
  }

  private interface Sink { void accept(byte[] data, int count) throws IOException; }

  private static void copy(Slice p, byte[] buffer, Sink out) throws IOException {
    for (long done = 0; done < p.size; ) {
      if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
      int n = p.source.read(p.at + done, buffer, 0, (int) Math.min(buffer.length, p.size - done));
      if (n <= 0) throw damaged();
      out.accept(buffer, n);
      done += n;
    }
  }

  // ---- Public operations ---------------------------------------------------------------------

  /** LRC when the file has timed lyrics, plain text otherwise, or null. Call off the main thread. */
  static String lyrics(android.content.Context c, String uri) {
    try (Source s = open(c, uri)) {
      return lyrics(s);
    } catch (Exception | OutOfMemoryError e) {
      return null;
    }
  }

  static String lyrics(Source s) throws IOException { return read(s, LYRICS).lyrics; }

  static Tags read(Source s, int want) throws IOException {
    Tags t = new Tags();
    switch (kind(s)) {
      case FLAC: {
        Flac f = flac(s);
        if (f.comment != null) comments(new Comments(s, f.comment.at, f.comment.at + f.comment.size, want), t, want);
        if ((want & COVER) != 0) t.cover = flacCover(f);
        break;
      }
      case OGG: {
        byte[] packet = oggComments(s);
        if (packet != null) comments(new Comments(new Bytes(packet), 0, packet.length, want), t, want);
        break;
      }
      case MP4: {
        Box moov = find(boxes(s, 0, s.size()), "moov");
        if (moov != null) mp4Tags(s, moov, t, want);
        break;
      }
      case WAV:
      case AIFF: {
        for (Box b : chunks(s))
          if (b.type.equalsIgnoreCase("id3 ")) {
            Id3 tag = id3(s, b.at + 8);
            if (tag != null) id3Tags(tag, t, want, 0);
            break;
          }
        break;
      }
      default: {
        Id3 tag = id3(s, 0);
        if (tag != null) id3Tags(tag, t, want, (want & LYRICS) == 0 ? 0 : frameMillis(s, tag.end));
      }
    }
    return t;
  }

  static Kind kind(Source s) throws IOException {
    byte[] b = new byte[16];
    int n = s.read(0, b, 0, 16);
    String head = new String(b, 0, n, StandardCharsets.ISO_8859_1);
    if (head.startsWith("fLaC")) return Kind.FLAC;
    if (head.startsWith("OggS")) return Kind.OGG;
    if (head.startsWith("ftyp", 4)) return Kind.MP4;
    if (head.startsWith("RIFF") && head.startsWith("WAVE", 8)) return Kind.WAV;
    if (head.startsWith("FORM") && head.startsWith("AIF", 8)) return Kind.AIFF;
    Id3 tag = id3(s, 0);
    long audio = tag == null ? 0 : tag.end;
    if (tag != null && s.read(audio, b, 0, 4) == 4
        && new String(b, 0, 4, StandardCharsets.ISO_8859_1).equals("fLaC")) return Kind.FLAC;
    return mpeg(s, audio) == null ? Kind.OTHER : Kind.MP3;
  }

  /** Writes a new file with the given tags. The audio is copied byte for byte. */
  static void write(File in, File out, Tags tags) throws IOException {
    if (in.getCanonicalFile().equals(out.getCanonicalFile())) throw new IOException("Same file");
    if (tags.cover != null && tags.cover.length > 0 && !jpeg(tags.cover) && !png(tags.cover))
      throw new Refused("표지는 JPEG 또는 PNG 이미지여야 합니다.");
    boolean done = false;
    try (Source s = open(in); FileOutputStream file = new FileOutputStream(out)) {
      List<Slice> pieces;
      try {
        switch (kind(s)) {
          case MP3: pieces = mp3(s, tags); break;
          case FLAC: pieces = flac(s, tags); break;
          case MP4: pieces = mp4(s, tags); break;
          case WAV: pieces = wav(s, tags); break;
          default: throw unsupported();
        }
      } catch (EOFException e) {
        throw damaged();
      }
      BufferedOutputStream stream = new BufferedOutputStream(file, 1 << 16);
      byte[] buffer = new byte[1 << 16];
      for (Slice p : pieces) copy(p, buffer, (data, n) -> stream.write(data, 0, n));
      stream.flush();
      file.getFD().sync();
      done = true;
    } finally {
      if (!done) out.delete();
    }
  }

  /** Proves that the sound is untouched and that the new tags can be read back. */
  static void verify(File in, File out, Tags tags) throws IOException {
    try (Source a = open(in); Source b = open(out)) {
      Kind kind = kind(a);
      if (kind != kind(b)) throw new IOException("Different format");
      if (!Arrays.equals(sound(a, kind), sound(b, kind))) throw new IOException("Audio differs");
      if (kind == Kind.MP4 && !chunkMap(a).equals(chunkMap(b))) throw new IOException("Chunk table differs");
      Tags now = read(b, ALL);
      for (int i = 0; i < FIELDS; i++)
        if (tags.text[i] != null && !same(i, now.text[i], tags.text[i])) throw new IOException("Tag " + i + " differs");
      if (tags.lyrics != null && !sameLyrics(now.lyrics, tags.lyrics)) throw new IOException("Lyrics differ");
      if (tags.cover != null && !Arrays.equals(tags.cover, now.cover == null ? new byte[0] : now.cover))
        throw new IOException("Cover differs");
    } catch (EOFException e) {
      throw damaged();
    }
  }

  static byte[] sound(File f) throws IOException {
    try (Source s = open(f)) { return sound(s, kind(s)); }
  }

  private static byte[] sound(Source s, Kind kind) throws IOException {
    List<Slice> parts = new ArrayList<>();
    if (kind == Kind.MP3) {
      Id3 tag = id3(s, 0);
      long from = tag == null ? 0 : tag.end;
      parts.add(new Slice(s, from, s.size() - from - (hasV1(s, from) ? 128 : 0)));
    } else if (kind == Kind.FLAC) {
      Flac f = flac(s);
      for (Block b : f.blocks) if (b.type != 1 && b.type != 4 && b.type != 6) parts.add(new Slice(s, b.at, b.size));
      parts.add(new Slice(s, f.audio, s.size() - f.audio));
    } else if (kind == Kind.MP4) {
      for (Box b : boxes(s, 0, s.size())) if (b.type.equals("mdat")) parts.add(new Slice(s, b.at + b.head, b.size - b.head));
    } else if (kind == Kind.WAV) {
      for (Box b : chunks(s)) if (!b.type.equalsIgnoreCase("id3 ")) parts.add(new Slice(s, b.at + 8, b.size - 8));
    } else throw unsupported();
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] buffer = new byte[1 << 16];
      for (Slice p : parts) copy(p, buffer, (data, n) -> digest.update(data, 0, n));
      return digest.digest();
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  // ---- Values --------------------------------------------------------------------------------

  static String clean(String s) {
    return s == null ? "" : s.replaceAll("[\\p{Cntrl}\\uFEFF]+", " ").trim();
  }

  /** "3/12" as {3, 12}, "3" as {3, 0}, anything else as null. */
  static int[] pair(String s) {
    Matcher m = Pattern.compile("\\s*(\\d{1,5})\\s*(?:/\\s*(\\d{0,5})\\s*)?").matcher(s == null ? "" : s);
    if (!m.matches()) return null;
    int n = Integer.parseInt(m.group(1)), all = m.group(2) == null || m.group(2).isEmpty() ? 0 : Integer.parseInt(m.group(2));
    return n < 1 || n > 65535 || all > 65535 ? null : new int[] {n, all};
  }

  /** Whether the stored value already says what is wanted, allowing for "3/12" and full dates. */
  static boolean same(int field, String stored, String wanted) {
    String a = clean(stored), b = clean(wanted);
    if (a.equals(b)) return true;
    if (a.isEmpty() || b.isEmpty()) return false;
    if (field == TRACK || field == DISC) {
      int[] x = pair(a), y = pair(b);
      return x != null && y != null && x[0] == y[0] && (y[1] == 0 || x[1] == y[1]);
    }
    return field == YEAR && a.length() >= 4 && b.length() >= 4 && a.matches("\\d{4}.*") && a.regionMatches(0, b, 0, 4);
  }

  /** Keeps a known total, so changing track 3/12 to 5 gives 5/12. */
  private static String merged(int field, String stored, String wanted) {
    String value = clean(wanted);
    if (field != TRACK && field != DISC) return value;
    int[] x = pair(stored), y = pair(value);
    return y != null && y[1] == 0 && x != null && x[1] >= y[0] ? y[0] + "/" + x[1] : value;
  }

  private static String join(List<String> values) {
    LinkedHashSet<String> all = new LinkedHashSet<>();
    for (String v : values) if (!clean(v).isEmpty()) all.add(clean(v));
    return all.isEmpty() ? null : String.join("; ", all);
  }

  // ---- Lyrics --------------------------------------------------------------------------------

  static final class Cue {
    final long ms;
    final String text;

    Cue(long ms, String text) {
      this.ms = ms;
      this.text = text;
    }
  }

  static String stamp(long ms) {
    ms = Math.max(0, ms);
    return ms % 10 == 0
        ? String.format(Locale.ROOT, "[%02d:%02d.%02d]", ms / 60000, ms / 1000 % 60, ms % 1000 / 10)
        : String.format(Locale.ROOT, "[%02d:%02d.%03d]", ms / 60000, ms / 1000 % 60, ms % 1000);
  }

  static boolean timed(String s) { return s != null && LyricData.STAMP.matcher(s).find(); }

  private static String lines(String s) {
    return s.replace("\uFEFF", "").replace("\u0000", "").replace("\r\n", "\n").replace('\r', '\n');
  }

  private static final Pattern OFFSET = Pattern.compile("(?i)\\[offset:\\s*([+-]?\\d{1,9})\\]");
  private static final Pattern WORD_TIME = Pattern.compile("<\\d{1,3}:[0-5]\\d(?:[.:]\\d{1,3})?>");

  /** Every line with its time, or null when some of the words have none. */
  static List<Cue> cues(String lrc) {
    List<Cue> out = new ArrayList<>();
    long offset = 0;
    Matcher shift = OFFSET.matcher(lrc);
    if (shift.find()) offset = Long.parseLong(shift.group(1).replace("+", ""));
    for (String row : lines(lrc).split("\n")) {
      String line = row.trim();
      if (line.isEmpty() || LyricData.META.matcher(line).matches()) continue;
      Matcher m = LyricData.STAMP.matcher(line);
      int end = 0;
      List<Long> times = new ArrayList<>();
      while (m.find()) {
        if (!line.substring(end, m.start()).trim().isEmpty()) return null;
        long at = LyricData.stamp(m) + offset;
        if (at > Integer.MAX_VALUE) return null;
        times.add(Math.max(0, at));
        end = m.end();
      }
      if (times.isEmpty()) return null;
      String words = WORD_TIME.matcher(line.substring(end)).replaceAll("").trim();
      for (long at : times) out.add(new Cue(at, words));
      if (out.size() > 5000) return null;
    }
    out.sort(Comparator.comparingLong(c -> c.ms));
    return out.isEmpty() ? null : out;
  }

  private static String lrc(List<Cue> cues) {
    StringBuilder b = new StringBuilder();
    for (Cue c : cues) b.append(stamp(c.ms)).append(c.text).append('\n');
    return b.toString().trim();
  }

  private static String plain(List<Cue> cues) {
    StringBuilder b = new StringBuilder();
    for (Cue c : cues) b.append(c.text).append('\n');
    return b.toString().trim();
  }

  static boolean sameLyrics(String stored, String wanted) {
    String a = stored == null ? "" : lines(stored).trim(), b = wanted == null ? "" : lines(wanted).trim();
    if (a.equals(b)) return true;
    if (!timed(a) || !timed(b)) return false;
    List<Cue> x = cues(a), y = cues(b);
    return x != null && y != null && lrc(x).equals(lrc(y));
  }

  /** Moves timed lyrics by {@code add} ms and keeps the part between from and to, counted from zero. */
  static String shift(String lyrics, long add, long from, long to) {
    if (!timed(lyrics) || add == 0 && from <= 0 && to == Long.MAX_VALUE) return lyrics;
    Matcher built = OFFSET.matcher(lyrics);
    if (built.find()) {
      add += Long.parseLong(built.group(1).replace("+", ""));
      lyrics = built.replaceAll("");
    }
    StringBuilder out = new StringBuilder();
    String before = null;
    long latest = -1;
    boolean opening = false;
    for (String row : lines(lyrics).split("\n")) {
      Matcher m = LyricData.STAMP.matcher(row);
      StringBuilder marks = new StringBuilder();
      int end = 0;
      long passed = -1;
      boolean any = false;
      while (m.find()) {
        any = true;
        end = m.end();
        long at = Math.max(0, LyricData.stamp(m) + add);
        if (at < from) passed = Math.max(passed, at);
        else if (at < to) {
          opening |= at == from;
          marks.append(stamp(at - from));
        }
      }
      if (!any) {
        out.append(row).append('\n');
        continue;
      }
      if (passed > latest) {
        latest = passed;
        before = row.substring(end);
      }
      if (marks.length() > 0) out.append(marks).append(row.substring(end)).append('\n');
    }
    // The line being sung at the cut belongs to the first moment of the new part.
    return ((opening || before == null || before.trim().isEmpty() ? "" : stamp(0) + before + "\n") + out).trim();
  }

  private static final class Words {
    private final List<String> found = new ArrayList<>();

    void add(String s) {
      if (s == null) return;
      s = lines(s).trim();
      if (!s.isEmpty() && s.getBytes(StandardCharsets.UTF_8).length <= TEXT_LIMIT) found.add(s);
    }

    String best() {
      for (String s : found) if (timed(s)) return s;
      return found.isEmpty() ? null : found.get(0);
    }
  }

  private static int lyricKey(String name) {
    switch (name.toUpperCase(Locale.ROOT).replaceAll("[ _-]", "")) {
      case "SYNCEDLYRICS": return 0;
      case "LYRICS": return 1;
      case "UNSYNCEDLYRICS": return 2;
      default: return -1;
    }
  }

  // ---- ID3v2 ---------------------------------------------------------------------------------

  private static final class Frame {
    String id;
    int flags;
    Source source;
    long at;
    int size;
  }

  private static final class Id3 {
    int version;
    long end;
    /** The tag is there but cannot be taken apart safely. */
    boolean opaque, unsync;
    final List<Frame> frames = new ArrayList<>();
  }

  private static final String[][] FRAMES = {
    {"TIT2"}, {"TPE1"}, {"TALB"}, {"TPE2"}, {"TDRC", "TYER", "TDAT", "TIME"}, {"TPOS"}, {"TRCK"}, {"TCON"}, {"TCOM"}
  };
  private static final String[][] SHORT_FRAMES = {
    {"TT2"}, {"TP1"}, {"TAL"}, {"TP2"}, {"TYE", "TDA", "TIM"}, {"TPA"}, {"TRK"}, {"TCO"}, {"TCM"}
  };

  private static int safe(byte[] b, int at) {
    return (b[at] & 127) << 21 | (b[at + 1] & 127) << 14 | (b[at + 2] & 127) << 7 | b[at + 3] & 127;
  }

  private static int big(byte[] b, int at) {
    return (b[at] & 255) << 24 | (b[at + 1] & 255) << 16 | (b[at + 2] & 255) << 8 | b[at + 3] & 255;
  }

  private static byte[] resync(byte[] b, int from) {
    int n = 0;
    byte[] out = new byte[b.length - from];
    for (int i = from; i < b.length; i++) {
      out[n++] = b[i];
      if (b[i] == -1 && i + 1 < b.length && b[i + 1] == 0) i++;
    }
    return Arrays.copyOf(out, n);
  }

  private static boolean frameId(byte[] b, int length) {
    for (int i = 0; i < length; i++) if (!(b[i] >= 'A' && b[i] <= 'Z' || i > 0 && b[i] >= '0' && b[i] <= '9')) return false;
    return true;
  }

  private static Id3 id3(Source s, long at) throws IOException {
    byte[] h = new byte[10];
    if (s.read(at, h, 0, 10) != 10 || h[0] != 'I' || h[1] != 'D' || h[2] != '3' || h[3] == -1 || h[4] == -1
        || ((h[6] | h[7] | h[8] | h[9]) & 128) != 0) return null;
    Id3 tag = new Id3();
    tag.version = h[3];
    int size = safe(h, 6), flags = h[5];
    long from = at + 10, to = from + size;
    tag.end = to + (tag.version == 4 && (flags & 16) != 0 ? 10 : 0);
    if (tag.version < 2 || tag.version > 4 || tag.version == 2 && (flags & 64) != 0) {
      tag.opaque = true;
      return tag;
    }
    to = Math.min(to, s.size());
    if ((flags & 128) != 0) {
      if (tag.version == 4) tag.unsync = true;
      else {
        if (to - from > TAG_LIMIT) {
          tag.opaque = true;
          return tag;
        }
        s = new Bytes(resync(bytes(s, from, to - from), 0));
        from = 0;
        to = s.size();
      }
    }
    byte[] b = new byte[10];
    if ((flags & 64) != 0 && tag.version > 2) {
      if (s.read(from, b, 0, 4) != 4) return tag;
      long skip = tag.version == 4 ? safe(b, 0) : 4 + (big(b, 0) & 0xffffffffL);
      if (skip < 4 || skip > to - from) {
        tag.opaque = true;
        return tag;
      }
      from += skip;
    }
    int id = tag.version == 2 ? 3 : 4, head = tag.version == 2 ? 6 : 10;
    while (from + head < to && tag.frames.size() < 20000) {
      if (s.read(from, b, 0, head) != head || !frameId(b, id)) break;
      long length = tag.version == 2 ? big(b, 2) & 0xffffff : big(b, 4) & 0xffffffffL;
      if (tag.version == 4) {
        long right = safe(b, 4);
        // Old iTunes wrote plain sizes. Trust whichever one leads to another frame.
        if ((length & 0x80808080L) == 0 && (right == length || follows(s, from + 10 + right, to)
            || !follows(s, from + 10 + length, to))) length = right;
      }
      if (length > to - from - head) break;
      if (length > 0) {
        Frame f = new Frame();
        f.id = new String(b, 0, id, StandardCharsets.ISO_8859_1);
        f.flags = tag.version == 2 ? 0 : (b[8] & 255) << 8 | b[9] & 255;
        f.source = s;
        f.at = from + head;
        f.size = (int) length;
        tag.frames.add(f);
      }
      from += head + length;
    }
    return tag;
  }

  private static boolean follows(Source s, long at, long to) throws IOException {
    if (at == to) return true;
    byte[] b = new byte[4];
    return at < to && s.read(at, b, 0, (int) Math.min(4, to - at)) > 0 && (b[0] == 0 || frameId(b, 4));
  }

  /** The content of a frame without its optional extras, or null when it cannot be used. */
  private static byte[] content(Id3 tag, Frame f, int limit) throws IOException {
    if (f.size > limit) return null;
    byte[] b = bytes(f.source, f.at, f.size);
    int skip = 0;
    boolean packed, locked, unsync = false;
    if (tag.version == 4) {
      packed = (f.flags & 8) != 0;
      locked = (f.flags & 4) != 0;
      unsync = tag.unsync || (f.flags & 2) != 0;
      skip = ((f.flags & 64) != 0 ? 1 : 0) + ((f.flags & 1) != 0 ? 4 : 0);
    } else {
      packed = (f.flags & 128) != 0;
      locked = (f.flags & 64) != 0;
      skip = ((f.flags & 32) != 0 ? 1 : 0) + (packed ? 4 : 0);
    }
    if (locked || skip > b.length) return null;
    b = unsync ? resync(b, skip) : skip == 0 ? b : Arrays.copyOfRange(b, skip, b.length);
    if (!packed) return b;
    java.util.zip.Inflater z = new java.util.zip.Inflater();
    try {
      z.setInput(b);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int n;
      while ((n = z.inflate(buffer)) > 0) {
        if (out.size() + n > limit) return null;
        out.write(buffer, 0, n);
      }
      return out.toByteArray();
    } catch (java.util.zip.DataFormatException e) {
      return null;
    } finally {
      z.end();
    }
  }

  /** Walks the strings inside one frame, which share an encoding. */
  private static final class Text {
    final byte[] b;
    final int encoding;
    int at;
    private Charset wide;

    Text(byte[] b, int encoding, int at) {
      this.b = b;
      this.encoding = encoding;
      this.at = at;
    }

    boolean more() { return at < b.length; }

    String next() {
      int from = at, end = b.length;
      if (encoding == 1 || encoding == 2) {
        for (int i = at; i + 1 < b.length; i += 2)
          if (b[i] == 0 && b[i + 1] == 0) {
            end = i;
            break;
          }
        at = Math.min(b.length, end + 2);
      } else {
        for (int i = at; i < b.length; i++)
          if (b[i] == 0) {
            end = i;
            break;
          }
        at = Math.min(b.length, end + 1);
      }
      if (encoding == 3) return new String(b, from, end - from, StandardCharsets.UTF_8);
      if (encoding != 1 && encoding != 2) return legacy(Arrays.copyOfRange(b, from, end));
      if (encoding == 2) wide = StandardCharsets.UTF_16BE;
      if (end - from >= 2 && (b[from] & 255) + (b[from + 1] & 255) == 0xff + 0xfe && (b[from] == -1 || b[from] == -2)) {
        wide = b[from] == -1 ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE;
        from += 2;
      }
      if (wide == null) {
        int even = 0, odd = 0;
        for (int i = from; i + 1 < end; i += 2) {
          if (b[i] == 0) even++;
          if (b[i + 1] == 0) odd++;
        }
        wide = even > odd ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE;
      }
      return new String(b, from, (end - from) & ~1, wide);
    }
  }

  private static String strict(byte[] b, String charset) {
    try {
      return Charset.forName(charset).newDecoder().onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString();
    } catch (CharacterCodingException | IllegalArgumentException e) {
      return null;
    }
  }

  /** The text of a CUE or lyric file, whichever encoding it was saved in. */
  static String words(byte[] raw) {
    if (raw.length > 1 && (raw[0] == -1 && raw[1] == -2 || raw[0] == -2 && raw[1] == -1))
      return new String(raw, StandardCharsets.UTF_16);
    return legacy(raw);
  }

  /** Old Korean and Japanese files keep their own encoding under the Latin-1 label. */
  private static String legacy(byte[] b) {
    int high = 0, korean = 0;
    for (int i = 0; i < b.length; i++) {
      if (b[i] >= 0) continue;
      high++;
      if ((b[i] & 255) >= 0xb0 && (b[i] & 255) <= 0xc8 && i + 1 < b.length && (b[i + 1] & 255) >= 0xa1) {
        korean++;
        high++;
        i++;
      }
    }
    if (high == 0) return new String(b, StandardCharsets.US_ASCII);
    String s = strict(b, "UTF-8");
    if (s != null) return s;
    if (korean * 2 >= high * .6) {
      for (String name : new String[] {"x-windows-949", "EUC-KR"}) {
        s = strict(b, name);
        if (s != null) return s;
      }
    }
    s = strict(b, "Shift_JIS");
    if (s != null) {
      int kana = 0, other = 0;
      for (int i = 0; i < s.length(); i++) {
        char c = s.charAt(i);
        if (c >= 0x3040 && c <= 0x30ff) kana++;
        else if (c > 127) other++;
      }
      if (kana > 0 && kana * 3 >= other) return s;
    }
    return new String(b, StandardCharsets.ISO_8859_1);
  }

  private static List<String> strings(Id3 tag, Frame f) throws IOException {
    List<String> out = new ArrayList<>();
    byte[] b = content(tag, f, FRAME_LIMIT);
    if (b == null || b.length < 2) return out;
    Text text = new Text(b, b[0], 1);
    while (text.more() && out.size() < 1000) out.add(text.next());
    return out;
  }

  private static String userName(Id3 tag, Frame f) throws IOException {
    if (!f.id.equals("TXXX") && !f.id.equals("TXX")) return "";
    List<String> parts = strings(tag, f);
    return parts.isEmpty() ? "" : parts.get(0);
  }

  private static boolean lyricFrame(Id3 tag, Frame f) throws IOException {
    return f.id.equals("USLT") || f.id.equals("ULT") || f.id.equals("SYLT") || f.id.equals("SLT")
        || lyricKey(userName(tag, f)) >= 0;
  }

  /** The kind of picture, 3 for a front cover, or -1. The image itself goes to {@code image[0]}. */
  private static int picture(Id3 tag, Frame f, byte[][] image) throws IOException {
    if (!f.id.equals("APIC") && !f.id.equals("PIC")) return -1;
    byte[] b = content(tag, f, COVER_LIMIT);
    if (b == null) return 255;
    int at = 1;
    if (tag.version == 2) at = 4;
    else {
      while (at < b.length && b[at] != 0) at++;
      at++;
    }
    if (at >= b.length) return 255;
    int type = b[at] & 255;
    Text skip = new Text(b, b[0], at + 1);
    skip.next();
    image[0] = Arrays.copyOfRange(b, skip.at, b.length);
    return type;
  }

  private static String text(Id3 tag, int field) throws IOException {
    String[] ids = (tag.version == 2 ? SHORT_FRAMES : FRAMES)[field];
    for (int i = 0; i < (field == YEAR && tag.version > 2 ? 2 : 1); i++)
      for (Frame f : tag.frames)
        if (f.id.equals(ids[i])) {
          String value = join(strings(tag, f));
          if (value != null) return value;
        }
    return null;
  }

  private static void id3Tags(Id3 tag, Tags t, int want, double frameMillis) throws IOException {
    if ((want & TEXT) != 0) for (int i = 0; i < FIELDS; i++) t.text[i] = text(tag, i);
    if ((want & LYRICS) != 0) {
      Words words = new Words();
      for (Frame f : tag.frames)
        if (f.id.equals("SYLT") || f.id.equals("SLT")) words.add(synced(content(tag, f, FRAME_LIMIT), frameMillis));
      String[] named = new String[3];
      for (Frame f : tag.frames) {
        if (f.id.equals("USLT") || f.id.equals("ULT")) {
          byte[] b = content(tag, f, FRAME_LIMIT);
          if (b == null || b.length < 5) continue;
          Text text = new Text(b, b[0], 4);
          text.next();
          if (text.more()) words.add(text.next());
        } else if (f.id.startsWith("TXX")) {
          List<String> parts = strings(tag, f);
          int key = parts.size() < 2 ? -1 : lyricKey(parts.get(0));
          if (key >= 0 && named[key] == null) named[key] = parts.get(1);
        }
      }
      for (String s : named) words.add(s);
      t.lyrics = words.best();
    }
    if ((want & COVER) != 0) {
      int best = 256;
      for (Frame f : tag.frames) {
        byte[][] image = new byte[1][];
        int type = picture(tag, f, image);
        int rank = type == 3 ? 0 : type == 0 ? 1 : 2;
        if (type >= 0 && image[0] != null && image[0].length > 0 && rank < best) {
          best = rank;
          t.cover = image[0];
        }
      }
    }
  }

  private static String synced(byte[] b, double frameMillis) {
    if (b == null || b.length < 7 || b[5] > 2 || b[4] != 2 && (b[4] != 1 || frameMillis <= 0)) return null;
    double unit = b[4] == 2 ? 1 : frameMillis;
    Text text = new Text(b, b[0], 6);
    text.next();
    List<Cue> parts = new ArrayList<>();
    boolean syllables = false;
    while (text.more() && parts.size() < 100000) {
      String s = lines(text.next());
      if (text.at + 4 > b.length) break;
      long at = Math.round((big(b, text.at) & 0xffffffffL) * unit);
      text.at += 4;
      syllables |= !parts.isEmpty() && s.startsWith("\n") || s.endsWith("\n");
      parts.add(new Cue(at, s));
    }
    if (parts.isEmpty()) return null;
    List<Cue> out = new ArrayList<>();
    if (!syllables) for (Cue c : parts) out.add(new Cue(c.ms, c.text.replace('\n', ' ').trim()));
    else {
      StringBuilder line = new StringBuilder();
      long start = -1;
      for (Cue c : parts) {
        String[] pieces = c.text.split("\n", -1);
        for (int i = 0; i < pieces.length; i++) {
          if (i > 0) {
            if (start >= 0) out.add(new Cue(start, line.toString().trim()));
            line.setLength(0);
            start = -1;
          }
          if (start < 0 && !pieces[i].isEmpty()) start = c.ms;
          line.append(pieces[i]);
        }
      }
      if (start >= 0) out.add(new Cue(start, line.toString().trim()));
    }
    boolean words = false;
    for (Cue c : out) words |= !c.text.isEmpty();
    out.sort(Comparator.comparingLong(c -> c.ms));
    return words ? lrc(out) : null;
  }

  private static byte[] frame(int version, String id, byte[] body) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream(body.length + 10);
    out.write(frameHead(version, id, body.length, 0));
    out.write(body);
    return out.toByteArray();
  }

  private static byte[] frameHead(int version, String id, int size, int flags) throws IOException {
    if (size >= 1 << (version == 2 ? 24 : 28)) throw new Refused("표지나 가사가 너무 커서 이 파일에 넣을 수 없습니다.");
    ByteBuffer b = ByteBuffer.allocate(version == 2 ? 6 : 10);
    b.put(id.getBytes(StandardCharsets.ISO_8859_1));
    if (version == 2) b.put((byte) (size >> 16)).putShort((short) size);
    else b.putInt(version == 4 ? spread(size) : size).putShort((short) flags);
    return b.array();
  }

  private static int spread(int n) {
    return (n & 0xfe00000) << 3 | (n & 0x1fc000) << 2 | (n & 0x3f80) << 1 | n & 127;
  }

  private static int encoding(int version, String s) {
    return StandardCharsets.US_ASCII.newEncoder().canEncode(s) ? 0 : version == 4 ? 3 : 1;
  }

  private static byte[] encode(int encoding, String s, boolean end) {
    byte[] b = encoding == 1 ? ("\uFEFF" + s).getBytes(StandardCharsets.UTF_16LE) : s.getBytes(StandardCharsets.UTF_8);
    return end ? Arrays.copyOf(b, b.length + (encoding == 1 ? 2 : 1)) : b;
  }

  private static byte[] language(String s) {
    String code = "eng";
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c >= 0xac00 && c <= 0xd7a3) {
        code = "kor";
        break;
      }
      if (c >= 0x3040 && c <= 0x30ff) code = "jpn";
    }
    return code.getBytes(StandardCharsets.US_ASCII);
  }

  private static void id3Lyrics(int version, String lyrics, List<Slice> out) throws IOException {
    lyrics = lines(lyrics).trim();
    if (lyrics.isEmpty()) return;
    List<Cue> cues = timed(lyrics) ? cues(lyrics) : null;
    // Players without LRC support show plain words, the others get real timing.
    String words = cues == null ? lyrics : plain(cues);
    int code = encoding(version, words);
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    b.write(code);
    b.write(language(words));
    b.write(encode(code, "", true));
    b.write(encode(code, words, false));
    out.add(new Slice(frame(version, version == 2 ? "ULT" : "USLT", b.toByteArray())));
    if (cues == null) return;
    b.reset();
    b.write(code);
    b.write(language(words));
    b.write(2);
    b.write(1);
    b.write(encode(code, "", true));
    for (Cue c : cues) {
      b.write(encode(code, c.text, true));
      b.write(ByteBuffer.allocate(4).putInt((int) c.ms).array());
    }
    out.add(new Slice(frame(version, version == 2 ? "SLT" : "SYLT", b.toByteArray())));
  }

  /** Known frames are replaced, everything else goes over unchanged. */
  private static List<Slice> frames(Id3 old, Tags tags, double frameMillis) throws IOException {
    int version = old == null ? 3 : old.version;
    String[][] names = version == 2 ? SHORT_FRAMES : FRAMES;
    Set<String> drop = new HashSet<>();
    List<Slice> head = new ArrayList<>(), tail = new ArrayList<>(), pictures = new ArrayList<>();
    boolean albumArtist = false;
    Tags now = new Tags();
    if (old != null) id3Tags(old, now, TEXT | (tags.lyrics == null ? 0 : LYRICS) | (tags.cover == null ? 0 : COVER), frameMillis);
    for (int i = 0; i < FIELDS; i++) {
      if (tags.text[i] == null || same(i, now.text[i], tags.text[i])) continue;
      drop.addAll(Arrays.asList(names[i]));
      albumArtist |= i == ALBUM_ARTIST;
      String value = merged(i, now.text[i], tags.text[i]);
      if (value.isEmpty()) continue;
      if (i == YEAR && version < 4 && value.matches("\\d{4}.+")) value = value.substring(0, 4);
      String id = names[i][i == YEAR && version == 3 ? 1 : 0];
      int code = encoding(version, value);
      ByteArrayOutputStream b = new ByteArrayOutputStream();
      b.write(code);
      b.write(encode(code, value, false));
      head.add(new Slice(frame(version, id, b.toByteArray())));
    }
    boolean lyrics = tags.lyrics != null && !sameLyrics(now.lyrics, tags.lyrics);
    boolean cover = tags.cover != null && !Arrays.equals(tags.cover, now.cover == null ? new byte[0] : now.cover);
    if (old != null)
      for (Frame f : old.frames) {
        if (drop.contains(f.id) || lyrics && lyricFrame(old, f)) continue;
        if (albumArtist && userName(old, f).toUpperCase(Locale.ROOT).replaceAll("[ _]", "").equals("ALBUMARTIST")) continue;
        boolean image = f.id.equals("APIC") || f.id.equals("PIC");
        if (cover && image) {
          int type = picture(old, f, new byte[1][]);
          if (type == 3 || type == 0) continue;
        }
        List<Slice> to = image ? pictures : head;
        // The new header is not unsynchronised as a whole, so each old frame has to say it is.
        to.add(new Slice(frameHead(version, f.id, f.size, old.unsync ? f.flags | 2 : f.flags)));
        to.add(new Slice(f.source, f.at, f.size));
      }
    if (lyrics) id3Lyrics(version, tags.lyrics, tail);
    if (cover && tags.cover.length > 0) {
      ByteArrayOutputStream b = new ByteArrayOutputStream(tags.cover.length + 32);
      b.write(0);
      if (version == 2) b.write((png(tags.cover) ? "PNG" : "JPG").getBytes(StandardCharsets.US_ASCII));
      else b.write((mime(tags.cover) + "\0").getBytes(StandardCharsets.US_ASCII));
      b.write(3);
      b.write(0);
      b.write(tags.cover);
      tail.add(new Slice(frame(version, version == 2 ? "PIC" : "APIC", b.toByteArray())));
    }
    head.addAll(tail);
    head.addAll(pictures);
    return head;
  }

  private static byte[] id3Head(int version, long size) throws IOException {
    if (size >= 1 << 28) throw new Refused("표지나 가사가 너무 커서 이 파일에 넣을 수 없습니다.");
    return ByteBuffer.allocate(10).put((byte) 'I').put((byte) 'D').put((byte) '3').put((byte) version).put((byte) 0)
        .put((byte) 0).putInt(spread((int) size)).array();
  }

  // ---- MP3 -----------------------------------------------------------------------------------

  /** {length, samples, rate} of a layer III frame, or null. */
  private static int[] mpegFrame(byte[] b, int at) {
    if (at + 4 > b.length || b[at] != -1 || (b[at + 1] & 0xe0) != 0xe0) return null;
    int version = b[at + 1] >> 3 & 3, layer = b[at + 1] >> 1 & 3, bits = b[at + 2] >> 4 & 15, hz = b[at + 2] >> 2 & 3;
    if (version == 1 || layer != 1 || bits == 0 || bits == 15 || hz == 3) return null;
    int[] full = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    int[] half = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
    int rate = new int[] {44100, 48000, 32000}[hz] >> (version == 3 ? 0 : version == 2 ? 1 : 2);
    int samples = version == 3 ? 1152 : 576;
    return new int[] {samples / 8 * 1000 * (version == 3 ? full : half)[bits] / rate + (b[at + 2] >> 1 & 1), samples, rate};
  }

  /** The first MP3 frame near a position. Three in a row are needed to believe it. */
  private static int[] mpeg(Source s, long at) throws IOException {
    byte[] b = new byte[1 << 17];
    int n = s.read(at, b, 0, b.length);
    b = n == b.length ? b : Arrays.copyOf(b, n);
    for (int i = 0; i + 4 <= n; i++) {
      int[] f = mpegFrame(b, i);
      if (f == null) continue;
      int next = i, good = 0;
      while (good < 3) {
        int[] g = mpegFrame(b, next);
        if (g == null || g[2] != f[2]) break;
        good++;
        next += g[0];
      }
      if (good == 3 || good > 0 && at + next >= s.size() - 128) return f;
    }
    return null;
  }

  private static double frameMillis(Source s, long at) throws IOException {
    int[] f = mpeg(s, at);
    return f == null ? 0 : f[1] * 1000.0 / f[2];
  }

  private static boolean hasV1(Source s, long from) throws IOException {
    byte[] b = new byte[3];
    return s.size() - 128 >= from && s.read(s.size() - 128, b, 0, 3) == 3 && b[0] == 'T' && b[1] == 'A' && b[2] == 'G';
  }

  private static List<Slice> mp3(Source s, Tags tags) throws IOException {
    Id3 old = id3(s, 0);
    if (old != null && old.opaque) throw new Refused("이 파일의 곡 정보는 지원하지 않는 방식으로 저장되어 있어 바꿀 수 없습니다.");
    long audio = old == null ? 0 : old.end;
    List<Slice> out = frames(old, tags, frameMillis(s, audio));
    int version = old == null ? 3 : old.version;
    long body = total(out), room = audio - 10;
    long size = body <= room && room - body < 1 << 16 ? room : body + 2048;
    out.add(0, new Slice(id3Head(version, size)));
    if (size > body) out.add(new Slice(new byte[(int) (size - body)]));
    boolean v1 = hasV1(s, audio);
    out.add(new Slice(s, audio, s.size() - audio - (v1 ? 128 : 0)));
    if (v1) out.add(new Slice(oldTag(bytes(s, s.size() - 128, 128), tags)));
    return out;
  }

  /** The old 30 letter tag must not contradict the new one. It holds Latin letters only. */
  private static byte[] oldTag(byte[] b, Tags tags) {
    int[][] places = {{TITLE, 3, 30}, {ARTIST, 33, 30}, {ALBUM, 63, 30}, {YEAR, 93, 4}};
    for (int[] p : places) {
      if (tags.text[p[0]] == null) continue;
      String value = clean(tags.text[p[0]]);
      Arrays.fill(b, p[1], p[1] + p[2], (byte) 0);
      if (!StandardCharsets.ISO_8859_1.newEncoder().canEncode(value)) continue;
      byte[] v = value.getBytes(StandardCharsets.ISO_8859_1);
      System.arraycopy(v, 0, b, p[1], Math.min(v.length, p[2]));
    }
    int[] track = pair(tags.text[TRACK]);
    if (tags.text[TRACK] != null && b[125] == 0) b[126] = (byte) (track == null || track[0] > 255 ? 0 : track[0]);
    if (tags.text[GENRE] != null) b[127] = -1;
    return b;
  }

  // ---- FLAC, Ogg -----------------------------------------------------------------------------

  private static final class Block {
    int type;
    long at;
    int size;
    Source source;
  }

  private static final class Flac {
    long start, audio;
    Block comment;
    final List<Block> blocks = new ArrayList<>();
  }

  private static Flac flac(Source s) throws IOException {
    Flac f = new Flac();
    Id3 before = id3(s, 0);
    f.start = before == null ? 0 : before.end;
    long at = f.start + 4;
    byte[] h = new byte[4];
    boolean last = false;
    while (!last) {
      if (f.blocks.size() > 5000 || s.read(at, h, 0, 4) != 4) throw new EOFException();
      Block b = new Block();
      last = (h[0] & 128) != 0;
      b.type = h[0] & 127;
      b.at = at + 4;
      b.size = big(h, 0) & 0xffffff;
      b.source = s;
      at = b.at + b.size;
      if (at > s.size() || b.type == 127) throw new EOFException();
      f.blocks.add(b);
      if (b.type == 4 && f.comment == null) f.comment = b;
    }
    f.audio = at;
    return f;
  }

  private static final String[][] KEYS = {
    {"TITLE"}, {"ARTIST"}, {"ALBUM"}, {"ALBUMARTIST", "ALBUM ARTIST", "ALBUM_ARTIST"}, {"DATE", "YEAR"},
    {"DISCNUMBER"}, {"TRACKNUMBER"}, {"GENRE"}, {"COMPOSER"}
  };
  private static final List<String> TRACKS = Arrays.asList("TRACKTOTAL", "TOTALTRACKS"),
      DISCS = Arrays.asList("DISCTOTAL", "TOTALDISCS");

  /** Vorbis comments. Values nobody asked for are not loaded, only their place is kept. */
  private static final class Comments {
    byte[] vendor = new byte[0];
    final List<String> keys = new ArrayList<>(), values = new ArrayList<>();
    final List<Slice> raw = new ArrayList<>();

    Comments() {}

    Comments(Source s, long at, long end, int want) throws IOException {
      byte[] n = new byte[4];
      if (s.read(at, n, 0, 4) != 4) return;
      long size = Integer.reverseBytes(big(n, 0)) & 0xffffffffL;
      if (size > 1 << 16 || at + 4 + size > end) return;
      vendor = bytes(s, at + 4, size);
      at += 4 + size;
      if (s.read(at, n, 0, 4) != 4) return;
      long count = Integer.reverseBytes(big(n, 0)) & 0xffffffffL;
      at += 4;
      for (long i = 0; i < count && at + 4 <= end && keys.size() < 100000; i++) {
        if (s.read(at, n, 0, 4) != 4) return;
        size = Integer.reverseBytes(big(n, 0)) & 0xffffffffL;
        at += 4;
        if (at + size > end) return;
        byte[] head = new byte[(int) Math.min(size, 64)];
        s.read(at, head, 0, head.length);
        int cut = 0;
        while (cut < head.length && head[cut] != '=') cut++;
        String key = cut == head.length ? "" : new String(head, 0, cut, StandardCharsets.US_ASCII).toUpperCase(Locale.ROOT);
        boolean load = size <= FRAME_LIMIT && (lyricKey(key) >= 0 ? (want & LYRICS) != 0
            : (want & TEXT) != 0 && size < 1 << 16);
        keys.add(key);
        values.add(load && !key.isEmpty() ? new String(bytes(s, at + cut + 1, size - cut - 1), StandardCharsets.UTF_8) : "");
        raw.add(new Slice(s, at, size));
        at += size;
      }
    }

    String get(List<String> names) {
      List<String> found = new ArrayList<>();
      for (String name : names) {
        for (int i = 0; i < keys.size(); i++) if (keys.get(i).equals(name)) found.add(values.get(i));
        if (join(found) != null) break;
      }
      return join(found);
    }
  }

  private static void comments(Comments c, Tags t, int want) {
    if ((want & TEXT) != 0)
      for (int i = 0; i < FIELDS; i++) {
        t.text[i] = c.get(Arrays.asList(KEYS[i]));
        int[] n = i == TRACK || i == DISC ? pair(t.text[i]) : null;
        int[] all = n == null || n[1] > 0 ? null : pair(c.get(i == TRACK ? TRACKS : DISCS));
        if (all != null) t.text[i] = n[0] + "/" + all[0];
      }
    if ((want & LYRICS) != 0) {
      Words words = new Words();
      for (int order : new int[] {1, 0, 2})
        for (int i = 0; i < c.keys.size(); i++) if (lyricKey(c.keys.get(i)) == order) words.add(c.values.get(i));
      t.lyrics = words.best();
    }
  }

  /** {type, start of the image, its size} of a FLAC picture block. */
  private static long[] flacPicture(Block b) throws IOException {
    byte[] n = new byte[4];
    long at = b.at, end = b.at + b.size;
    if (b.source.read(at, n, 0, 4) != 4) return null;
    int type = big(n, 0);
    at += 4;
    for (int i = 0; i < 2; i++) {
      if (b.source.read(at, n, 0, 4) != 4) return null;
      at += 4 + (big(n, 0) & 0xffffffffL);
      if (at > end) return null;
    }
    at += 16;
    if (b.source.read(at, n, 0, 4) != 4) return null;
    long size = big(n, 0) & 0xffffffffL;
    return at + 4 + size > end ? null : new long[] {type, at + 4, size};
  }

  private static byte[] flacCover(Flac f) throws IOException {
    byte[] found = null;
    int best = 3;
    for (Block b : f.blocks) {
      long[] p = b.type == 6 ? flacPicture(b) : null;
      int rank = p == null ? 3 : p[0] == 3 ? 0 : p[0] == 0 ? 1 : 2;
      if (rank < best && p[2] > 0) {
        best = rank;
        found = bytes(b.source, p[1], p[2]);
      }
    }
    return found;
  }

  private static byte[] little(int n) { return ByteBuffer.allocate(4).putInt(Integer.reverseBytes(n)).array(); }

  private static byte[] vorbis(Comments c, Tags now, Tags tags) throws IOException {
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    Set<String> drop = new HashSet<>();
    List<String> add = new ArrayList<>();
    for (int i = 0; i < FIELDS; i++) {
      if (tags.text[i] == null || same(i, now.text[i], tags.text[i])) continue;
      drop.addAll(Arrays.asList(KEYS[i]));
      String value = clean(tags.text[i]);
      if (i == TRACK || i == DISC) {
        List<String> totals = i == TRACK ? TRACKS : DISCS;
        boolean apart = c.get(totals) != null;
        int[] n = pair(merged(i, now.text[i], value));
        if (n != null) {
          value = String.valueOf(n[0]);
          if (n[1] > 0 && apart) {
            drop.addAll(totals);
            add.add(totals.get(0) + "=" + n[1]);
          } else if (n[1] > 0) value = n[0] + "/" + n[1];
        }
      }
      if (!value.isEmpty()) add.add(KEYS[i][0] + "=" + value);
    }
    boolean lyrics = tags.lyrics != null && !sameLyrics(now.lyrics, tags.lyrics);
    if (lyrics && !lines(tags.lyrics).trim().isEmpty()) add.add("LYRICS=" + lines(tags.lyrics).trim());
    byte[] vendor = c.vendor.length == 0 ? "Cool Player".getBytes(StandardCharsets.US_ASCII) : c.vendor;
    int count = add.size();
    for (String s : add) {
      byte[] b = s.getBytes(StandardCharsets.UTF_8);
      body.write(little(b.length));
      body.write(b);
    }
    byte[] buffer = new byte[8192];
    for (int i = 0; i < c.keys.size(); i++) {
      String key = c.keys.get(i);
      if (drop.contains(key) || lyrics && lyricKey(key) >= 0
          || tags.cover != null && (key.equals("METADATA_BLOCK_PICTURE") || key.startsWith("COVERART"))) continue;
      body.write(little((int) c.raw.get(i).size));
      copy(c.raw.get(i), buffer, (data, n) -> body.write(data, 0, n));
      count++;
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream(body.size() + 64);
    out.write(little(vendor.length));
    out.write(vendor);
    out.write(little(count));
    body.writeTo(out);
    return out.toByteArray();
  }

  private static List<Slice> flac(Source s, Tags tags) throws IOException {
    Flac f = flac(s);
    byte[] sync = new byte[2];
    if (f.blocks.get(0).type != 0 || f.blocks.get(0).size != 34 || s.read(f.audio, sync, 0, 2) != 2 || sync[0] != -1
        || (sync[1] & 0xfe) != 0xf8) throw damaged();
    Tags now = read(s, ALL);
    Comments c = f.comment == null ? new Comments() : new Comments(s, f.comment.at, f.comment.at + f.comment.size, ALL);
    boolean cover = tags.cover != null && !Arrays.equals(tags.cover, now.cover == null ? new byte[0] : now.cover);
    List<Slice> blocks = new ArrayList<>();
    List<Integer> types = new ArrayList<>();
    for (Block b : f.blocks) {
      if (b.type == 1 || b.type == 4) continue;
      if (b.type == 6 && cover) {
        long[] p = flacPicture(b);
        if (p == null || p[0] == 3 || p[0] == 0) continue;
      }
      types.add(b.type);
      blocks.add(new Slice(s, b.at, b.size));
    }
    types.add(1, 4);
    blocks.add(1, new Slice(vorbis(c, now, tags)));
    if (cover && tags.cover.length > 0) {
      int at = types.contains(6) ? types.indexOf(6) : types.size();
      byte[] mime = mime(tags.cover).getBytes(StandardCharsets.US_ASCII);
      int[] size = dimensions(tags.cover);
      ByteBuffer b = ByteBuffer.allocate(32 + mime.length + tags.cover.length);
      b.putInt(3).putInt(mime.length).put(mime).putInt(0).putInt(size[0]).putInt(size[1])
          .putInt(size[0] == 0 ? 0 : 24).putInt(0).putInt(tags.cover.length).put(tags.cover);
      types.add(at, 6);
      blocks.add(at, new Slice(b.array()));
    }
    long used = total(blocks) + 4L * blocks.size(), room = f.audio - f.start - 4 - used;
    int pad = room >= 4 && room < 1 << 17 ? (int) room - 4 : room == 0 ? -1 : 4096;
    List<Slice> out = new ArrayList<>();
    out.add(new Slice(s, 0, f.start + 4));
    for (int i = 0; i < blocks.size(); i++) {
      if (blocks.get(i).size >= 1 << 24) throw new Refused("표지나 가사가 너무 커서 이 파일에 넣을 수 없습니다.");
      boolean last = i == blocks.size() - 1 && pad < 0;
      out.add(new Slice(ByteBuffer.allocate(4).putInt((types.get(i) | (last ? 128 : 0)) << 24 | (int) blocks.get(i).size).array()));
      out.add(blocks.get(i));
    }
    if (pad >= 0) {
      out.add(new Slice(ByteBuffer.allocate(4).putInt(129 << 24 | pad).array()));
      out.add(new Slice(new byte[pad]));
    }
    out.add(new Slice(s, f.audio, s.size() - f.audio));
    return out;
  }

  /** The comment packet of the first Vorbis, Opus or FLAC stream, cut at 16 MB. */
  private static byte[] oggComments(Source s) throws IOException {
    long at = 0;
    int serial = 0, skip = 0;
    boolean chosen = false, done = false;
    ByteArrayOutputStream packet = new ByteArrayOutputStream();
    byte[] h = new byte[27], sizes = new byte[255];
    for (int page = 0; page < 20000 && !done; page++) {
      if (s.read(at, h, 0, 27) != 27 || h[0] != 'O' || h[1] != 'g' || h[2] != 'g' || h[3] != 'S') break;
      int n = h[26] & 255, id = big(h, 14);
      if (s.read(at + 27, sizes, 0, n) != n) break;
      long data = at + 27 + n, next = data;
      for (int i = 0; i < n; i++) next += sizes[i] & 255;
      if (!chosen) {
        byte[] b = new byte[8];
        int got = s.read(data, b, 0, 8);
        String name = new String(b, 0, got, StandardCharsets.ISO_8859_1);
        if (name.startsWith("\u0001vorbis") || name.equals("OpusHead") || name.startsWith("\u007fFLAC")) {
          chosen = true;
          serial = id;
          skip = name.startsWith("\u0001vorbis") ? 7 : name.equals("OpusHead") ? 8 : 4;
        }
      } else if (id == serial) {
        for (int i = 0; i < n && !done; i++) {
          int size = sizes[i] & 255;
          byte[] b = new byte[size];
          int got = s.read(data, b, 0, size);
          packet.write(b, 0, got);
          data += size;
          done = size < 255 || got < size || packet.size() > 16 << 20;
        }
      }
      at = next;
    }
    byte[] b = packet.toByteArray();
    return b.length <= skip ? null : Arrays.copyOfRange(b, skip, b.length);
  }

  // ---- MP4 -----------------------------------------------------------------------------------

  private static final class Box {
    String type;
    long at, size;
    int head;

    long end() { return at + size; }
  }

  private static final class Boxes extends ArrayList<Box> {
    /** Where the readable boxes stop. */
    long end;
  }

  private static Boxes boxes(Source s, long from, long to) throws IOException {
    Boxes out = new Boxes();
    byte[] h = new byte[16];
    while (from + 8 <= to && out.size() < 200000) {
      if (s.read(from, h, 0, 8) != 8) break;
      Box b = new Box();
      b.at = from;
      b.head = 8;
      b.size = big(h, 0) & 0xffffffffL;
      b.type = new String(h, 4, 4, StandardCharsets.ISO_8859_1);
      if (b.size == 1) {
        if (s.read(from + 8, h, 8, 8) != 8) break;
        b.size = ByteBuffer.wrap(h, 8, 8).getLong();
        b.head = 16;
      } else if (b.size == 0 && from > 0 && to == s.size() && b.type.matches("mdat|moov|free")) b.size = to - from;
      if (b.size < b.head || b.size > to - from) break;
      out.add(b);
      from += b.size;
    }
    out.end = from;
    return out;
  }

  private static Box find(List<Box> boxes, String type) {
    for (Box b : boxes) if (b.type.equals(type)) return b;
    return null;
  }

  private static long metaStart(Source s, Box meta) throws IOException {
    byte[] b = new byte[8];
    boolean plain = s.read(meta.at + meta.head, b, 0, 8) == 8
        && new String(b, 4, 4, StandardCharsets.ISO_8859_1).equals("hdlr");
    return meta.at + meta.head + (plain ? 0 : 4);
  }

  private static Box itemList(Source s, Box moov) throws IOException {
    Box udta = find(boxes(s, moov.at + moov.head, moov.end()), "udta");
    Box meta = udta == null ? null : find(boxes(s, udta.at + udta.head, udta.end()), "meta");
    return meta == null ? null : find(boxes(s, metaStart(s, meta), meta.end()), "ilst");
  }

  private static final String[][] ATOMS = {
    {"\u00a9nam"}, {"\u00a9ART"}, {"\u00a9alb"}, {"aART"}, {"\u00a9day"}, {"disk"}, {"trkn"}, {"\u00a9gen", "gnre"}, {"\u00a9wrt"}
  };

  /** The value of an item, without its 8 byte type and locale. {@code type[0]} gets the type. */
  private static byte[] value(Source s, Box item, int limit, int[] type) throws IOException {
    Box data = find(boxes(s, item.at + item.head, item.end()), "data");
    if (data == null || data.size - data.head < 8 || data.size > limit) return null;
    byte[] b = bytes(s, data.at + data.head, data.size - data.head);
    type[0] = big(b, 0) & 0xffffff;
    return Arrays.copyOfRange(b, 8, b.length);
  }

  private static String freeName(Source s, Box item) throws IOException {
    if (!item.type.equals("----")) return "";
    Box name = find(boxes(s, item.at + item.head, item.end()), "name");
    if (name == null || name.size > 200 || name.size < 12) return "";
    byte[] b = bytes(s, name.at + name.head, name.size - name.head);
    return new String(b, 4, b.length - 4, StandardCharsets.UTF_8);
  }

  private static void mp4Tags(Source s, Box moov, Tags t, int want) throws IOException {
    Box ilst = itemList(s, moov);
    if (ilst == null) return;
    Words words = new Words();
    int[] type = new int[1];
    for (Box item : boxes(s, ilst.at + ilst.head, ilst.end())) {
      if ((want & LYRICS) != 0 && (item.type.equals("\u00a9lyr") || lyricKey(freeName(s, item)) >= 0)) {
        byte[] b = value(s, item, FRAME_LIMIT, type);
        if (b != null) words.add(new String(b, type[0] == 2 ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_8));
      } else if ((want & COVER) != 0 && item.type.equals("covr") && t.cover == null) {
        byte[] b = value(s, item, COVER_LIMIT, type);
        if (b != null && b.length > 0) t.cover = b;
      } else if ((want & TEXT) != 0)
        for (int i = 0; i < FIELDS; i++) {
          if (t.text[i] != null || !Arrays.asList(ATOMS[i]).contains(item.type)) continue;
          byte[] b = value(s, item, 1 << 16, type);
          if (b == null) continue;
          if (i == TRACK || i == DISC) {
            if (b.length < 4) continue;
            int n = big(b, 0) & 0xffff, all = b.length < 6 ? 0 : (b[4] & 255) << 8 | b[5] & 255;
            if (n > 0) t.text[i] = all > 0 ? n + "/" + all : "" + n;
          } else if (item.type.equals("gnre")) {
            if (b.length >= 2) t.text[i] = "" + ((b[0] & 255) * 256 + (b[1] & 255) - 1);
          } else
            t.text[i] = join(Collections.singletonList(
                new String(b, type[0] == 2 ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_8)));
        }
    }
    if ((want & LYRICS) != 0) t.lyrics = words.best();
  }

  private static byte[] box(String type, byte[]... parts) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int size = 8;
    for (byte[] p : parts) size += p.length;
    out.write(ByteBuffer.allocate(4).putInt(size).array());
    out.write(type.getBytes(StandardCharsets.ISO_8859_1));
    for (byte[] p : parts) out.write(p);
    return out.toByteArray();
  }

  private static byte[] item(String name, int type, byte[] value) throws IOException {
    return box(name, box("data", ByteBuffer.allocate(8).putInt(type).putInt(0).array(), value));
  }

  private static byte[] itemList(Source s, Box moov, Tags tags) throws IOException {
    Tags now = new Tags();
    mp4Tags(s, moov, now, ALL);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    Set<String> drop = new HashSet<>();
    for (int i = 0; i < FIELDS; i++) {
      if (tags.text[i] == null || same(i, now.text[i], tags.text[i])) continue;
      drop.addAll(Arrays.asList(ATOMS[i]));
      String value = merged(i, now.text[i], tags.text[i]);
      if (value.isEmpty()) continue;
      if (i == TRACK || i == DISC) {
        int[] n = pair(value);
        if (n == null) throw new Refused("M4A 파일의 트랙 번호와 디스크 번호에는 숫자만 넣을 수 있습니다.");
        ByteBuffer b = ByteBuffer.allocate(i == TRACK ? 8 : 6).putInt(n[0]).putShort((short) n[1]);
        out.write(item(ATOMS[i][0], 0, b.array()));
      } else out.write(item(ATOMS[i][0], 1, value.getBytes(StandardCharsets.UTF_8)));
    }
    boolean lyrics = tags.lyrics != null && !sameLyrics(now.lyrics, tags.lyrics);
    if (lyrics && !lines(tags.lyrics).trim().isEmpty())
      out.write(item("\u00a9lyr", 1, lines(tags.lyrics).trim().getBytes(StandardCharsets.UTF_8)));
    boolean cover = tags.cover != null && !Arrays.equals(tags.cover, now.cover == null ? new byte[0] : now.cover);
    if (cover && tags.cover.length > 0) out.write(item("covr", png(tags.cover) ? 14 : 13, tags.cover));
    Box old = itemList(s, moov);
    if (old != null)
      for (Box b : boxes(s, old.at + old.head, old.end()))
        if (!drop.contains(b.type) && !(cover && b.type.equals("covr"))
            && !(lyrics && (b.type.equals("\u00a9lyr") || lyricKey(freeName(s, b)) >= 0))) out.write(bytes(s, b.at, b.size));
    return box("ilst", out.toByteArray());
  }

  /** Copies the children of a box, putting {@code fresh} in the place of the one with its type. */
  private static byte[] replaced(Source s, long from, long to, String type, byte[] fresh) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    Boxes all = boxes(s, from, to);
    boolean placed = false;
    for (Box b : all) {
      if (b.type.equals(type) && !placed) {
        out.write(fresh);
        placed = true;
      } else if (!type.equals("ilst") || !b.type.equals("free")) out.write(bytes(s, b.at, b.size));
    }
    if (!placed) out.write(fresh);
    out.write(bytes(s, all.end, to - all.end));
    return out.toByteArray();
  }

  private static byte[] movie(byte[] old, int head, Tags tags) throws IOException {
    Source s = new Bytes(old);
    Box moov = new Box();
    moov.size = old.length;
    moov.head = head;
    byte[] list = itemList(s, moov, tags);
    Box udta = find(boxes(s, head, old.length), "udta");
    Box meta = udta == null ? null : find(boxes(s, udta.at + udta.head, udta.end()), "meta");
    byte[] fresh;
    if (meta == null)
      fresh = box("meta", new byte[4], box("hdlr", new byte[8], "mdirappl".getBytes(StandardCharsets.US_ASCII), new byte[9]), list);
    else {
      long start = metaStart(s, meta);
      Box handler = find(boxes(s, start, meta.end()), "hdlr");
      if (handler == null || handler.size < 20
          || !new String(bytes(s, handler.at + handler.head + 8, 4), StandardCharsets.ISO_8859_1).equals("mdir"))
        throw new Refused("이 파일의 곡 정보는 지원하지 않는 방식으로 저장되어 있어 바꿀 수 없습니다.");
      fresh = box("meta", bytes(s, meta.at + meta.head, start - meta.at - meta.head), replaced(s, start, meta.end(), "ilst", list));
    }
    fresh = box("udta", udta == null ? fresh : replaced(s, udta.at + udta.head, udta.end(), "meta", fresh));
    return box("moov", replaced(s, head, old.length, "udta", fresh));
  }

  private interface Table { void found(long at, boolean wide, int count) throws IOException; }

  /** Finds every table of chunk positions inside a movie box. */
  private static void tables(Source s, Box moov, Table each) throws IOException {
    for (Box track : boxes(s, moov.at + moov.head, moov.end())) {
      if (!track.type.equals("trak")) continue;
      Box b = track;
      for (String name : new String[] {"mdia", "minf", "stbl"}) if (b != null) b = find(boxes(s, b.at + b.head, b.end()), name);
      if (b == null) throw damaged();
      for (Box t : boxes(s, b.at + b.head, b.end())) {
        if (t.type.equals("saio")) throw new Refused("보호된 파일이라 곡 정보를 바꿀 수 없습니다.");
        boolean wide = t.type.equals("co64");
        if (!wide && !t.type.equals("stco")) continue;
        long count = big(bytes(s, t.at + t.head + 4, 4), 0) & 0xffffffffL;
        if (count * (wide ? 8 : 4) > t.size - t.head - 8) throw damaged();
        each.found(t.at + t.head + 8, wide, (int) count);
      }
    }
  }

  private static List<Slice> mp4(Source s, Tags tags) throws IOException {
    Boxes top = boxes(s, 0, s.size());
    Box moov = null;
    boolean media = false;
    for (Box b : top) {
      if (b.type.equals("moof") || b.type.equals("mfra"))
        throw new Refused("조각으로 나뉜 MP4 파일에는 곡 정보를 저장할 수 없습니다.");
      if (b.type.equals("moov")) {
        if (moov != null) throw damaged();
        moov = b;
      }
      media |= b.type.equals("mdat");
    }
    if (moov == null || !media) throw damaged();
    if (moov.size > TAG_LIMIT) throw new Refused("파일이 너무 커서 곡 정보를 바꿀 수 없습니다.");
    byte[] old = bytes(s, moov.at, moov.size);
    for (Box b : boxes(new Bytes(old), moov.head, old.length))
      if (b.type.equals("mvex") || b.type.equals("cmov"))
        throw new Refused("조각으로 나뉜 MP4 파일에는 곡 정보를 저장할 수 없습니다.");
    byte[] fresh = movie(old, moov.head, tags);
    long grow = fresh.length - moov.size, rest = moov.end(), spare = 0;
    int next = top.indexOf(moov) + 1;
    boolean last = next == top.size();
    if (!last && top.get(next).type.matches("free|skip")) spare = top.get(next).size;
    long pad = spare - grow;
    // Free space next to the movie box takes up the difference, so the sound stays where it was.
    boolean absorbed = pad == 0 || pad >= 8 && pad < 1 << 24;
    if (last) pad = 0;
    else if (absorbed) rest += spare;
    else {
      pad = 0;
      long moved = grow, from = rest;
      if (find(top, "meta") != null) throw unsupported();
      ByteBuffer b = ByteBuffer.wrap(fresh);
      Box now = new Box();
      now.size = fresh.length;
      now.head = 8;
      tables(new Bytes(fresh), now, (at, wide, count) -> {
        for (int i = 0; i < count; i++) {
          int place = (int) at + i * (wide ? 8 : 4);
          long value = wide ? b.getLong(place) : b.getInt(place) & 0xffffffffL;
          if (value < from) continue;
          value += moved;
          if (wide) b.putLong(place, value);
          else if (value > 0xffffffffL) throw new Refused("파일이 너무 커서 곡 정보를 바꿀 수 없습니다.");
          else b.putInt(place, (int) value);
        }
      });
    }
    List<Slice> out = new ArrayList<>();
    out.add(new Slice(s, 0, moov.at));
    out.add(new Slice(fresh));
    if (pad > 0) out.add(new Slice(box("free", new byte[(int) pad - 8])));
    out.add(new Slice(s, rest, s.size() - rest));
    return out;
  }

  /** Where each chunk points, counted within the media data only. */
  private static List<Long> chunkMap(Source s) throws IOException {
    List<Box> media = new ArrayList<>();
    Box moov = null;
    for (Box b : boxes(s, 0, s.size())) {
      if (b.type.equals("mdat")) media.add(b);
      if (b.type.equals("moov")) moov = b;
    }
    if (moov == null) throw damaged();
    List<Long> out = new ArrayList<>();
    Source inner = new Bytes(bytes(s, moov.at, moov.size));
    Box whole = new Box();
    whole.size = moov.size;
    whole.head = moov.head;
    tables(inner, whole, (at, wide, count) -> {
      byte[] table = bytes(inner, at, (long) count * (wide ? 8 : 4));
      ByteBuffer b = ByteBuffer.wrap(table);
      for (int i = 0; i < count; i++) {
        long value = wide ? b.getLong() : b.getInt() & 0xffffffffL, before = 0, place = -1;
        for (Box m : media) {
          if (value >= m.at + m.head && value <= m.end()) place = before + value - m.at - m.head;
          before += m.size - m.head;
        }
        out.add(place);
      }
      out.add(-2L);
    });
    return out;
  }

  // ---- WAV, AIFF -----------------------------------------------------------------------------

  private static List<Box> chunks(Source s) throws IOException {
    List<Box> out = new ArrayList<>();
    byte[] h = new byte[8];
    boolean little = s.read(0, h, 0, 4) == 4 && h[0] == 'R';
    for (long at = 12; at + 8 <= s.size() && out.size() < 100000; ) {
      if (s.read(at, h, 0, 8) != 8) break;
      int raw = big(h, 4);
      Box b = new Box();
      b.type = new String(h, 0, 4, StandardCharsets.ISO_8859_1);
      b.at = at;
      b.head = 8;
      b.size = 8 + ((little ? Integer.reverseBytes(raw) : raw) & 0xffffffffL);
      if (b.end() > s.size()) break;
      out.add(b);
      at = b.end() + (b.size & 1);
    }
    return out;
  }

  private static List<Slice> wav(Source s, Tags tags) throws IOException {
    Id3 old = null;
    List<Slice> out = new ArrayList<>();
    boolean data = false;
    long end = 12;
    for (Box b : chunks(s)) {
      end = Math.min(s.size(), b.end() + (b.size & 1));
      data |= b.type.equals("data");
      if (b.type.equalsIgnoreCase("id3 ")) old = id3(s, b.at + 8);
      else {
        out.add(new Slice(s, b.at, b.size));
        if ((b.size & 1) != 0) out.add(new Slice(new byte[1]));
      }
    }
    if (!data || end + 8 < s.size() || old != null && old.opaque) throw damaged();
    List<Slice> tag = frames(old, tags, 0);
    long size = total(tag), odd = size & 1;
    tag.add(0, new Slice(id3Head(old == null ? 3 : old.version, size + odd)));
    if (odd != 0) tag.add(new Slice(new byte[1]));
    out.add(new Slice("id3 ".getBytes(StandardCharsets.US_ASCII)));
    out.add(new Slice(little((int) (size + odd + 10))));
    out.addAll(tag);
    long all = total(out) + 4;
    if (all > 0xffffffffL) throw new Refused("파일이 너무 커서 곡 정보를 바꿀 수 없습니다.");
    out.add(0, new Slice("WAVE".getBytes(StandardCharsets.US_ASCII)));
    out.add(0, new Slice(little((int) all)));
    out.add(0, new Slice("RIFF".getBytes(StandardCharsets.US_ASCII)));
    return out;
  }

  // ---- Pictures ------------------------------------------------------------------------------

  static boolean jpeg(byte[] b) { return b.length > 3 && b[0] == -1 && b[1] == -40 && b[2] == -1; }

  static boolean png(byte[] b) { return b.length > 24 && b[0] == -119 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'; }

  private static String mime(byte[] b) { return png(b) ? "image/png" : "image/jpeg"; }

  private static int[] dimensions(byte[] b) {
    if (png(b)) return new int[] {big(b, 16), big(b, 20)};
    for (int at = 2; at + 9 < b.length && b[at] == -1; ) {
      int mark = b[at + 1] & 255, size = (b[at + 2] & 255) << 8 | b[at + 3] & 255;
      if (mark >= 0xc0 && mark <= 0xcf && mark != 0xc4 && mark != 0xc8 && mark != 0xcc)
        return new int[] {(b[at + 7] & 255) << 8 | b[at + 8] & 255, (b[at + 5] & 255) << 8 | b[at + 6] & 255};
      at += 2 + size;
    }
    return new int[2];
  }
}
