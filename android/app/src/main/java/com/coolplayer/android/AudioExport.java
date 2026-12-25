package com.coolplayer.android;

import android.content.Context;
import android.media.*;
import android.net.Uri;
import java.io.*;
import java.nio.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * All ranges are absolute source times. Compressed copy is packet aligned, PCM trims are sample
 * aligned.
 */
final class AudioExport {
  enum Mode {
    ORIGINAL,
    AAC,
    MP3,
    WAV,
    FLAC
  }

  interface Sink extends AutoCloseable {
    void open(int rate, int channels) throws Exception;

    void samples(ByteBuffer pcm) throws Exception;

    void finish() throws Exception;

    default void close() {}
  }

  interface Progress {
    void update(int percent);
  }

  static void check(AtomicBoolean cancel) throws InterruptedIOException {
    if (cancel.get() || Thread.currentThread().isInterrupted())
      throw new InterruptedIOException("작업을 취소했습니다.");
  }

  static final ThreadLocal<Integer> exportAudio = new ThreadLocal<>();

  static final int DEFAULT_KBPS = 256;

  static int[] rates(Mode mode) {
    return mode == Mode.MP3 ? new int[] {128, 192, 256, 320}
        : mode == Mode.AAC ? new int[] {128, 192, 256} : new int[0];
  }

  /** Letters no file system accepts are replaced, and long names are cut between characters. */
  static String safeName(String name) {
    String s = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFC)
        .replaceAll("[\\p{Cntrl}\u200e\u200f\u202a-\u202e\ufeff]", "")
        .replaceAll("[\\\\/:*?\"<>|]", "_").replaceAll("\\s+", " ").trim();
    int end = 0, bytes = 0;
    while (end < s.length()) {
      int c = s.codePointAt(end);
      bytes += c < 0x80 ? 1 : c < 0x800 ? 2 : c < 0x10000 ? 3 : 4;
      if (bytes > 180) break;
      end += Character.charCount(c);
    }
    s = s.substring(0, end).replaceAll("^[. ]+|[. ]+$", "");
    if (s.matches("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?")) s = "_" + s;
    return s.isEmpty() ? "음악" : s;
  }

  /** "03 가수 - 제목", leaving out whatever is not known. */
  static String fileName(int number, int count, String artist, String title) {
    String who = artist.trim().isEmpty() || artist.equals("알 수 없는 아티스트") ? "" : artist.trim() + " - ";
    String at = number < 1 ? ""
        : String.format(java.util.Locale.ROOT, "%0" + Math.max(2, String.valueOf(count).length()) + "d ", number);
    return safeName(at + who + title.trim());
  }

  static String fileName(Library.Track t) {
    int[] n = TagFile.pair(t.number);
    return fileName(n == null ? 0 : n[0], 0, t.artist, t.title);
  }

  static String mime(String ext) {
    String known = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
    if (known != null) return known;
    return ext.equals("mp4") ? "video/mp4"
        : ext.equals("mp3") ? "audio/mpeg" : ext.equals("m4a") ? "audio/mp4" : "audio/" + ext;
  }

  /** Puts the details into a finished file. An untagged file is better than none, so this never fails. */
  static File tagged(Context c, File made, Library.Track t, long from, long to) {
    File next = null;
    try {
      TagFile.Tags tags = TagEditor.tags(c, t);
      if (from > 0 || to < t.duration)
        tags.lyrics = TagFile.timed(tags.lyrics) ? TagFile.shift(tags.lyrics, 0, from, to) : null;
      if (tags.empty()) return made;
      String name = made.getName();
      next = File.createTempFile("audio-", name.substring(name.lastIndexOf('.')), made.getParentFile());
      TagFile.write(made, next, tags);
      TagFile.verify(made, next, tags);
      made.delete();
      return next;
    } catch (Exception | OutOfMemoryError e) {
      if (next != null) next.delete();
      android.util.Log.w("CoolPlayer", "Exported without tags", e);
      return made;
    }
  }

  static MediaFormat select(Context context, Uri uri, MediaExtractor extractor) throws Exception {
    if (RemoteTracks.remote(uri.toString())) extractor.setDataSource(new RemoteSource.Pieces(context, uri));
    else extractor.setDataSource(context, uri, null);
    int selected = exportAudio.get() == null ? 0 : exportAudio.get();
    for (int i = 0; i < extractor.getTrackCount(); i++) {
      MediaFormat f = extractor.getTrackFormat(i);
      if (f.getString(MediaFormat.KEY_MIME).startsWith("audio/")) {
        if (selected-- > 0) continue;
        extractor.selectTrack(i);
        return f;
      }
    }
    throw new IOException("재생할 수 있는 소리가 없는 파일입니다.");
  }

  static String copyExtension(String type) throws IOException {
    if (MediaFormat.MIMETYPE_AUDIO_AAC.equals(type)) return "m4a";
    if (MediaFormat.MIMETYPE_AUDIO_MPEG.equals(type)) return "mp3";
    if (MediaFormat.MIMETYPE_AUDIO_VORBIS.equals(type)) return "webm";
    if (MediaFormat.MIMETYPE_AUDIO_OPUS.equals(type) && android.os.Build.VERSION.SDK_INT >= 29)
      return "ogg";
    throw new IOException("이 파일은 원본 그대로 저장할 수 없습니다. MP3나 AAC를 선택해 주세요.");
  }

  static String extension(Context c, Uri uri, Mode mode) throws Exception {
    if (mode == Mode.WAV || mode == Mode.FLAC)
      return mode.name().toLowerCase(java.util.Locale.ROOT);
    if (mode != Mode.ORIGINAL) return mode == Mode.MP3 ? "mp3" : "m4a";
    MediaExtractor x = new MediaExtractor();
    try {
      return copyExtension(select(c, uri, x).getString(MediaFormat.KEY_MIME));
    } finally {
      x.release();
    }
  }

  static void export(
      Context c,
      Uri uri,
      long fromMs,
      long toMs,
      Mode mode,
      File file,
      AtomicBoolean cancel,
      Progress progress)
      throws Exception {
    export(c, uri, fromMs, toMs, mode, 0, file, cancel, progress);
  }

  /** @param kbps for stereo MP3 and AAC, 0 for the default. */
  static void export(
      Context c,
      Uri uri,
      long fromMs,
      long toMs,
      Mode mode,
      int kbps,
      File file,
      AtomicBoolean cancel,
      Progress progress)
      throws Exception {
    if (fromMs < 0 || toMs <= fromMs) throw new IOException("저장할 구간을 확인해 주세요.");
    check(cancel);
    if (mode == Mode.ORIGINAL) copy(c, uri, fromMs * 1000, toMs * 1000, file, cancel, progress);
    else
      try (Sink sink =
          mode == Mode.WAV || mode == Mode.FLAC
              ? new LosslessWriter(file, mode == Mode.FLAC, cancel)
              : mode == Mode.MP3 ? new Mp3Writer(file, kbps) : new AacWriter(file, cancel, kbps)) {
        decode(c, uri, fromMs, toMs, sink, cancel, progress);
      }
    check(cancel);
    if (file.length() == 0) throw new IOException("저장할 소리가 없습니다.");
  }

  static void copy(
      Context c, Uri uri, long start, long end, File file, AtomicBoolean cancel, Progress progress)
      throws Exception {
    MediaExtractor x = new MediaExtractor();
    MediaMuxer mux = null;
    try {
      MediaFormat f = select(c, uri, x);
      String ext = copyExtension(f.getString(MediaFormat.KEY_MIME));
      int track = -1;
      if (!ext.equals("mp3")) {
        int type =
            android.os.Build.VERSION.SDK_INT >= 29 && ext.equals("ogg")
                ? MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
                : ext.equals("webm")
                    ? MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                    : MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4;
        mux = new MediaMuxer(file.getAbsolutePath(), type);
        track = mux.addTrack(f);
        mux.start();
      }
      try (FileOutputStream raw = mux == null ? new FileOutputStream(file) : null) {
        if (start > 0) x.seekTo(start, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        ByteBuffer buffer = ByteBuffer.allocate(1024 * 1024);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long base = -1, last = -1;
        while (x.getSampleTrackIndex() >= 0 && x.getSampleTime() < end) {
          check(cancel);
          long time = x.getSampleTime();
          if (time >= start && time > last) {
            if (x.getSampleTrackIndex() >= 0
                && (x.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0)
              throw new IOException("복사 방지가 걸린 파일이라 저장할 수 없습니다.");
            buffer.clear();
            int size = x.readSampleData(buffer, 0);
            if (size < 0) break;
            if (base < 0) base = time;
            info.set(0, size, time - base, MediaCodec.BUFFER_FLAG_KEY_FRAME);
            if (raw != null) raw.write(buffer.array(), buffer.arrayOffset(), size);
            else mux.writeSampleData(track, buffer, info);
            last = time;
            progress.update((int) ((time - start) * 100 / (end - start)));
          }
          if (!x.advance()) break;
        }
        if (base < 0) throw new IOException("선택한 구간에 소리가 없습니다.");
        if (mux != null) mux.stop();
      }
    } finally {
      x.release();
      if (mux != null) mux.release();
    }
  }

  static void decode(
      Context c,
      Uri uri,
      long fromMs,
      long toMs,
      Sink sink,
      AtomicBoolean cancel,
      Progress progress)
      throws Exception {
    MediaExtractor x = new MediaExtractor();
    MediaCodec codec = null;
    long start = fromMs * 1000, end = toMs * 1000;
    try {
      MediaFormat input = select(c, uri, x);
      if (start > 0) x.seekTo(start, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      codec = MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME));
      codec.configure(input, null, null, 0);
      codec.start();
      MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
      boolean sent = false, opened = false, got = false;
      int channels = 0, rate = 0, encoding = 0, stalls = 0;
      while (true) {
        check(cancel);
        if (!sent) {
          int i = codec.dequeueInputBuffer(5000);
          if (i >= 0) {
            long time = x.getSampleTime();
            if (x.getSampleTrackIndex() >= 0
                && (x.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0)
              throw new IOException("복사 방지가 걸린 파일이라 저장할 수 없습니다.");
            int size =
                x.getSampleTrackIndex() < 0 || time >= end
                    ? -1
                    : x.readSampleData(codec.getInputBuffer(i), 0);
            sent = size < 0;
            codec.queueInputBuffer(
                i,
                0,
                Math.max(0, size),
                sent ? end : time,
                sent ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
            if (!sent) x.advance();
            stalls = 0;
          }
        }
        int n = codec.dequeueOutputBuffer(info, 5000);
        if (n < 0) {
          if (++stalls > 1500) throw new IOException("기기가 이 파일을 읽지 못했습니다. 잠시 뒤 다시 시도해 주세요.");
          continue;
        }
        stalls = 0;
        try {
          if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
            MediaFormat output = codec.getOutputFormat(n);
            if (!opened) {
              channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
              rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE);
              encoding =
                  output.containsKey(MediaFormat.KEY_PCM_ENCODING)
                      ? output.getInteger(MediaFormat.KEY_PCM_ENCODING)
                      : AudioFormat.ENCODING_PCM_16BIT;
              if (channels < 1
                  || channels > 8
                  || rate < 8000
                  || rate > 384000
                  || (encoding != AudioFormat.ENCODING_PCM_16BIT
                      && encoding != AudioFormat.ENCODING_PCM_FLOAT))
                throw new IOException("이 파일의 소리 형식은 변환할 수 없습니다.");
              sink.open(rate, Math.min(channels, 2));
              opened = true;
            }
            if (rate != output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                || channels != output.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
              throw new IOException("중간에 소리 형식이 바뀌는 파일이라 변환할 수 없습니다.");
            int stride = channels * (encoding == AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2);
            long time = info.presentationTimeUs;
            int first =
                (int)
                    Math.min(
                        info.size / stride,
                        Math.max(0, ((start - time) * rate + 999999) / 1000000));
            int limit =
                (int)
                    Math.min(
                        info.size / stride, Math.max(0, ((end - time) * rate + 999999) / 1000000));
            if (limit > first) {
              ByteBuffer b = codec.getOutputBuffer(n).order(ByteOrder.nativeOrder());
              b.position(info.offset + first * stride);
              b.limit(info.offset + limit * stride);
              if (channels <= 2 && encoding == AudioFormat.ENCODING_PCM_16BIT) sink.samples(b);
              else {
                ByteBuffer mixed =
                    ByteBuffer.allocate((limit - first) * Math.min(2, channels) * 2)
                        .order(ByteOrder.nativeOrder());
                while (b.hasRemaining()) {
                  double l = 0, r = 0;
                  for (int ch = 0; ch < channels; ch++) {
                    double sample =
                        encoding == AudioFormat.ENCODING_PCM_FLOAT
                            ? b.getFloat() * 32768
                            : b.getShort();
                    if (ch == 0) l += sample;
                    else if (ch == 1) r += sample;
                    else if (ch == 2) {
                      l += .707 * sample;
                      r += .707 * sample;
                    } else if (ch != 3) {
                      if (ch % 2 == 0) l += .5 * sample;
                      else r += .5 * sample;
                    }
                  }
                  double scale = channels > 2 ? .45 : 1;
                  mixed.putShort(clamp(l * scale));
                  if (channels > 1) mixed.putShort(clamp(r * scale));
                }
                mixed.flip();
                sink.samples(mixed);
              }
              got = true;
              progress.update((int) Math.min(99, Math.max(0, time - start) * 100 / (end - start)));
            }
          }
        } finally {
          codec.releaseOutputBuffer(n, false);
        }
        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
      }
      if (!got) throw new IOException("선택한 구간에 소리가 없습니다.");
      sink.finish();
    } finally {
      x.release();
      if (codec != null) codec.release();
    }
  }

  static short clamp(double sample) {
    return (short) Math.min(32767, Math.max(-32768, Math.round(sample)));
  }

  static final class AacWriter implements Sink {
    final File file;
    final AtomicBoolean cancel;
    MediaCodec codec;
    MediaMuxer mux;
    final int kbps;
    int rate, channels, track = -1;
    long frames;
    final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

    AacWriter(File f, AtomicBoolean stop, int kbps) {
      file = f;
      cancel = stop;
      this.kbps = kbps > 0 ? kbps : DEFAULT_KBPS;
    }

    public void open(int r, int ch) throws Exception {
      rate = r;
      channels = ch;
      MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, r, ch);
      f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
      f.setInteger(MediaFormat.KEY_BIT_RATE, Math.min(ch * kbps * 500, r * ch * 4));
      codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
      codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
      codec.start();
      mux = new MediaMuxer(file.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }

    public void samples(ByteBuffer pcm) throws Exception {
      int stalls = 0;
      do {
        check(cancel);
        int i = codec.dequeueInputBuffer(5000);
        if (i >= 0) {
          int size = 0;
          stalls = 0;
          if (pcm != null) {
            ByteBuffer b = codec.getInputBuffer(i);
            b.clear();
            size = Math.min(b.remaining(), pcm.remaining());
            size -= size % (2 * channels);
            if (size <= 0) throw new IOException("파일을 변환하지 못했습니다. 다른 형식을 선택해 주세요.");
            int limit = pcm.limit();
            pcm.limit(pcm.position() + size);
            b.put(pcm);
            pcm.limit(limit);
          }
          codec.queueInputBuffer(
              i,
              0,
              size,
              frames * 1000000L / rate,
              pcm == null ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
          frames += size / (2 * channels);
        } else if (++stalls > 1500) throw new IOException("파일 변환이 멈췄습니다. 잠시 뒤 다시 시도해 주세요.");
        drain(pcm == null && i >= 0);
        if (pcm == null && i >= 0) return;
      } while (pcm == null || pcm.hasRemaining());
    }

    void drain(boolean eos) throws Exception {
      int stalls = 0;
      for (; ; ) {
        check(cancel);
        int n = codec.dequeueOutputBuffer(info, eos ? 10000 : 0);
        if (n == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          track = mux.addTrack(codec.getOutputFormat());
          mux.start();
        } else if (n >= 0) {
          stalls = 0;
          if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0)
            mux.writeSampleData(track, codec.getOutputBuffer(n), info);
          codec.releaseOutputBuffer(n, false);
          if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
        } else if (!eos) return;
        else if (++stalls > 800) throw new IOException("파일 변환이 멈췄습니다. 잠시 뒤 다시 시도해 주세요.");
      }
    }

    public void finish() throws Exception {
      samples(null);
      mux.stop();
    }

    public void close() {
      if (codec != null) codec.release();
      if (mux != null) mux.release();
    }
  }
}
