package com.coolplayer.android;

import android.app.Activity;
import android.app.RecoverableSecurityException;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.system.*;
import android.widget.*;
import androidx.media3.common.*;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.nio.channels.FileChannel;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

/**
 * Saves what was edited in the app into the music files themselves, only when asked to. A copy of
 * each original is kept until the new file has been read back and found to be right.
 */
final class TagEditor {
  static final int GRANT = 7101, FOLDER = 7102;
  private static final int CHUNK = 500;
  private static final Handler main = new Handler(Looper.getMainLooper());
  // Not the activity's executor: closing the screen must not interrupt a file being written.
  private static final ExecutorService work = Executors.newSingleThreadExecutor();
  static final AtomicBoolean busy = new AtomicBoolean();
  private static TagEditor current;

  private static final String[] NAMES = {
    "제목", "가수", "앨범", "앨범 가수", "연도", "디스크 번호", "트랙 번호", "장르", "작곡가"
  };
  private static final String NO_ACCESS = "파일을 고칠 권한이 없습니다";

  private final MainActivity a;
  private final Context c;
  private final AtomicBoolean stop = new AtomicBoolean();
  private CountDownLatch gate;
  private volatile boolean granted;
  /** At start-up nothing may pop up out of nowhere. */
  private volatile boolean quiet;
  private List<Item> forCopies = new ArrayList<>();

  private TagEditor(MainActivity a) {
    this.a = a;
    c = a.getApplicationContext();
  }

  static final class Item {
    final Track song;
    final TagFile.Tags tags, before;

    Item(Track song, TagFile.Tags tags, TagFile.Tags before) {
      this.song = song;
      this.tags = tags;
      this.before = before;
    }
  }

  static String say(Context c, String pattern, Object... values) {
    return String.format(Locale.getDefault(), AppLanguage.text(c, pattern), values);
  }

  // ---- What to write -------------------------------------------------------------------------

  private static String value(Track t, int field) {
    switch (field) {
      case TagFile.TITLE: return t.title;
      case TagFile.ARTIST: return t.artist;
      case TagFile.ALBUM: return t.album;
      case TagFile.ALBUM_ARTIST: return t.albumArtist;
      case TagFile.YEAR: return t.year;
      case TagFile.DISC: return t.disc;
      case TagFile.TRACK: return t.number;
      case TagFile.GENRE: return t.genre;
      default: return t.composer;
    }
  }

  /** Everything the app knows about a song, without the words it shows for unknown values. */
  static TagFile.Tags tags(Context c, Track t) {
    TagFile.Tags out = new TagFile.Tags();
    for (int i = 0; i < TagFile.FIELDS; i++) {
      String v = TagFile.clean(value(t, i));
      if (v.isEmpty() || i == TagFile.ARTIST && v.equals("알 수 없는 아티스트")
          || i == TagFile.ALBUM && v.equals("앨범 없음")) continue;
      if (i == TagFile.TRACK || i == TagFile.DISC) {
        int[] n = TagFile.pair(v);
        if (n == null) continue;
        v = n[0] + (n[1] > 0 ? "/" + n[1] : "");
      }
      out.text[i] = v;
    }
    if (!t.lyrics.trim().isEmpty())
      out.lyrics = TagFile.shift(t.lyrics, LyricFiles.offset(c, t), 0, Long.MAX_VALUE);
    out.cover = cover(t.art);
    return out;
  }

  static byte[] cover(String path) {
    File f = new File(path);
    if (path.isEmpty() || !f.isFile() || f.length() < 32) return null;
    try {
      if (f.length() <= 5 << 20) {
        byte[] raw = java.nio.file.Files.readAllBytes(f.toPath());
        if (TagFile.jpeg(raw) || TagFile.png(raw)) return raw;
      }
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inJustDecodeBounds = true;
      BitmapFactory.decodeFile(path, o);
      if (o.outWidth <= 0 || o.outHeight <= 0) return null;
      o.inSampleSize = 1;
      while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 1600) o.inSampleSize *= 2;
      o.inJustDecodeBounds = false;
      Bitmap image = BitmapFactory.decodeFile(path, o);
      if (image == null) return null;
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      image.compress(Bitmap.CompressFormat.JPEG, 92, out);
      image.recycle();
      return out.toByteArray();
    } catch (IOException | OutOfMemoryError e) {
      return null;
    }
  }

  /** Only what differs from the file. Values nobody edited do not replace richer ones in the file. */
  static TagFile.Tags changes(Context c, Track t, TagFile.Tags now) {
    TagFile.Tags want = tags(c, t), out = new TagFile.Tags();
    String stem = MusicFiles.name(c, Uri.parse(t.uri)).replaceFirst("\\.[^.]+$", "");
    for (int i = 0; i < TagFile.FIELDS; i++) {
      boolean edited = (t.editedFields & 1 << i) != 0;
      String v = want.text[i], old = TagFile.clean(now.text[i]);
      if (v == null) {
        if (edited && value(t, i).trim().isEmpty() && !old.isEmpty()) out.text[i] = "";
        continue;
      }
      if (TagFile.same(i, old, v)) continue;
      if (!edited && (Arrays.asList(old.split("; ")).contains(v)
          || i == TagFile.TITLE && old.isEmpty() && v.equals(stem))) continue;
      out.text[i] = v;
    }
    if (want.lyrics != null && !TagFile.sameLyrics(now.lyrics, want.lyrics)
        && !(TagFile.timed(now.lyrics) && !TagFile.timed(want.lyrics)
            && LyricData.body(now.lyrics).equals(LyricData.body(want.lyrics)))) out.lyrics = want.lyrics;
    if (want.cover != null && !Arrays.equals(want.cover, now.cover)) out.cover = want.cover;
    return out;
  }

  // ---- Asking --------------------------------------------------------------------------------

  /** Whether this song has a file of its own that details can be written into. */
  static boolean can(Track t) {
    String scheme = Uri.parse(t.uri).getScheme();
    return !t.clip() && !t.missing && !t.video && ("content".equals(scheme) || "file".equals(scheme));
  }

  static void open(MainActivity a, List<Track> tracks) {
    if (LibraryStore.get(a).failure != null) {
      a.toast("보관함을 먼저 복구해 주세요.");
      return;
    }
    if (busy.get()) {
      a.toast("다른 파일을 저장하고 있습니다. 끝난 뒤 다시 시도해 주세요.");
      return;
    }
    TagEditor editor = current = new TagEditor(a);
    LinkedHashMap<String, Track> files = new LinkedHashMap<>();
    LinkedHashMap<String, Integer> skipped = new LinkedHashMap<>();
    for (Track t : tracks) {
      String scheme = Uri.parse(t.uri).getScheme();
      if (t.clip()) skipped.merge("긴 음원에서 나눈 곡", 1, Integer::sum);
      else if (t.missing) skipped.merge("파일을 찾을 수 없는 곡", 1, Integer::sum);
      else if (t.video) skipped.merge("동영상", 1, Integer::sum);
      else if (!"content".equals(scheme) && !"file".equals(scheme)) skipped.merge("서버에 있는 곡", 1, Integer::sum);
      else files.putIfAbsent(MusicFiles.key(t.uri), t.copy());
    }
    editor.inspect(new ArrayList<>(files.values()), skipped);
  }

  private void inspect(List<Track> songs, Map<String, Integer> skipped) {
    Progress progress = new Progress("파일 확인 중", "취소");
    progress.sheet.setOnCancelListener(d -> stop.set(true));
    work.execute(() -> {
      List<Item> items = new ArrayList<>();
      int same = 0, n = 0;
      for (Track t : songs) {
        if (stop.get()) break;
        progress.update(++n, songs.size(), t.title);
        try (TagFile.Source s = TagFile.open(c, t.uri)) {
          TagFile.Kind kind = TagFile.kind(s);
          if (kind != TagFile.Kind.MP3 && kind != TagFile.Kind.FLAC && kind != TagFile.Kind.MP4) {
            skipped.merge("지원하지 않는 형식", 1, Integer::sum);
            continue;
          }
          TagFile.Tags now = TagFile.read(s, TagFile.ALL), change = changes(c, t, now);
          if (change.empty()) same++;
          else {
            now.cover = null;
            items.add(new Item(t, change, now));
          }
        } catch (Exception | OutOfMemoryError e) {
          skipped.merge("열 수 없는 파일", 1, Integer::sum);
        }
      }
      int equal = same;
      main.post(() -> {
        progress.close();
        if (!stop.get() && !a.destroyed) explain(items, equal, skipped);
      });
    });
  }

  private static List<Item> chosen(List<Item> items, boolean[] on) {
    List<Item> out = new ArrayList<>();
    for (Item item : items) {
      TagFile.Tags t = new TagFile.Tags();
      if (on[0]) System.arraycopy(item.tags.text, 0, t.text, 0, TagFile.FIELDS);
      if (on[1]) t.lyrics = item.tags.lyrics;
      if (on[2]) t.cover = item.tags.cover;
      if (!t.empty()) out.add(new Item(item.song, t, item.before));
    }
    return out;
  }

  private void explain(List<Item> items, int same, Map<String, Integer> skipped) {
    StringBuilder left = new StringBuilder();
    if (same > 0) left.append(say(a, "이미 같은 정보가 들어 있는 파일 %1$d개", same));
    for (Map.Entry<String, Integer> e : skipped.entrySet())
      left.append(left.length() == 0 ? "" : "\n").append(say(a, "저장하지 않는 파일 %1$d개", e.getValue()))
          .append(" · ").append(a.tr(e.getKey()));
    if (skipped.containsKey("지원하지 않는 형식")) left.append("\n").append(a.tr("MP3, FLAC, M4A 파일에만 저장할 수 있습니다."));
    if (items.isEmpty()) {
      new SheetDialog.Builder(a).setTitle("바꿀 내용이 없습니다")
          .setMessage(left.length() == 0 ? "저장할 파일이 없습니다." : left.toString())
          .setPositiveButton("확인", null).show();
      return;
    }
    int[] fields = new int[TagFile.FIELDS];
    int lyrics = 0, covers = 0;
    for (Item item : items) {
      for (int i = 0; i < fields.length; i++) if (item.tags.text[i] != null) fields[i]++;
      if (item.tags.lyrics != null) lyrics++;
      if (item.tags.cover != null) covers++;
    }
    StringBuilder details = new StringBuilder();
    for (int i = 0; i < fields.length; i++) {
      if (fields[i] == 0) continue;
      if (items.size() == 1) {
        String old = TagFile.clean(items.get(0).before.text[i]), next = items.get(0).tags.text[i];
        details.append(a.tr(NAMES[i])).append("  ").append(old.isEmpty() ? a.tr("없음") : old).append(" → ")
            .append(next.isEmpty() ? a.tr("지움") : next).append("\n");
      } else details.append(details.length() == 0 ? "" : " · ").append(a.tr(NAMES[i])).append(" ").append(fields[i]);
    }
    Panel p = new Panel(a, "원본 파일에 저장");
    p.note("앱에서 고친 내용을 음악 파일 안에 저장합니다. 다른 앱과 기기에서도 같은 정보가 보입니다. 소리는 바뀌지 않습니다.");
    if (items.size() == 1) p.section(items.get(0).song.title);
    boolean[] on = {true, true, true};
    TextView summary = a.text("", 15, a.ink);
    summary.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
    summary.setPadding(a.dp(4), a.dp(14), a.dp(4), a.dp(8));
    Runnable draw = () -> summary.setText(say(a, "원본 파일 %1$d개를 바꿉니다.", chosen(items, on).size()));
    if (details.length() > 0) {
      p.toggle("곡 정보", true, v -> {
        on[0] = v;
        draw.run();
      });
      p.note(details.toString().trim());
    }
    if (lyrics > 0) p.toggle(items.size() == 1 ? "가사" : say(a, "가사 · %1$d곡", lyrics), true, v -> {
      on[1] = v;
      draw.run();
    });
    if (covers > 0) p.toggle(items.size() == 1 ? "표지" : say(a, "표지 · %1$d곡", covers), true, v -> {
      on[2] = v;
      draw.run();
    });
    draw.run();
    p.view(summary);
    if (left.length() > 0) p.note(left.toString());
    if (a.current() != null)
      for (Item item : items)
        if (item.song.uri.equals(a.current().uri)) {
          p.note("재생 중인 곡은 저장하는 동안 잠깐 멈춥니다.");
          break;
        }
    p.also("원본은 두고 복사본 만들기", () -> {
      List<Item> picked = chosen(items, on);
      if (picked.isEmpty()) a.toast("저장할 내용을 하나 이상 켜 주세요.");
      else chooseFolder(picked);
    });
    p.show("원본 파일에 저장", () -> {
      List<Item> picked = chosen(items, on);
      if (picked.isEmpty()) return "저장할 내용을 하나 이상 켜 주세요.";
      start(picked, null);
      return null;
    });
  }

  private void chooseFolder(List<Item> items) {
    forCopies = items;
    current = this;
    try {
      a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), FOLDER);
    } catch (ActivityNotFoundException e) {
      a.toast("폴더를 고를 수 있는 앱이 없습니다.");
    }
  }

  /** Call first in onActivityResult: the answer to a write request arrives without any data. */
  static boolean result(int request, int resultCode, Intent data) {
    if (request != GRANT && request != FOLDER) return false;
    TagEditor editor = current;
    if (editor == null) return true;
    if (request == GRANT) {
      editor.granted = resultCode == Activity.RESULT_OK;
      CountDownLatch gate = editor.gate;
      if (gate != null) gate.countDown();
    } else if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null && !editor.forCopies.isEmpty()) {
      List<Item> items = editor.forCopies;
      editor.forCopies = new ArrayList<>();
      editor.start(items, data.getData());
    }
    return true;
  }

  private boolean ask(IntentSender question) throws InterruptedException {
    if (quiet) return false;
    CountDownLatch answer = gate = new CountDownLatch(1);
    granted = false;
    main.post(() -> {
      try {
        if (a.destroyed) throw new IllegalStateException();
        a.startIntentSenderForResult(question, GRANT, null, 0, 0, 0);
      } catch (Exception e) {
        answer.countDown();
      }
    });
    answer.await(10, TimeUnit.MINUTES);
    return granted;
  }

  // ---- Saving --------------------------------------------------------------------------------

  private final class Progress {
    final TextView label = a.text("", 15, a.ink);
    final ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    final SheetDialog sheet;

    Progress(String title, String button) {
      LinearLayout box = a.column();
      label.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(10));
      box.addView(label);
      box.addView(bar, new LinearLayout.LayoutParams(-1, a.dp(24)));
      sheet = new SheetDialog.Builder(a).setTitle(title).setView(box)
          .setNegativeButton(button, (d, w) -> stop.set(true)).show();
    }

    void update(int n, int all, String name) {
      main.post(() -> {
        if (a.destroyed || !sheet.isShowing()) return;
        bar.setMax(all);
        bar.setProgress(n);
        label.setText(say(a, "%1$d개 중 %2$d번째", all, n) + "\n" + name);
      });
    }

    void close() {
      if (!a.destroyed && sheet.isShowing()) sheet.dismiss();
    }
  }

  /** @param folder where to put copies, or null to change the originals. */
  private void start(List<Item> items, Uri folder) {
    if (ExportService.busy) {
      a.toast("음원 파일을 만들고 있습니다. 끝난 뒤 다시 시도해 주세요.");
      return;
    }
    if (!busy.compareAndSet(false, true)) return;
    stop.set(false);
    Progress progress = new Progress(folder == null ? "원본 파일에 저장 중" : "복사본 만드는 중", "멈추기");
    work.execute(() -> {
      int saved = 0;
      LinkedHashMap<String, List<String>> failed = new LinkedHashMap<>();
      List<Item> locked = new ArrayList<>();
      boolean paused = false;
      try {
        sweep(c);
        paused = folder == null && pauseSync();
        if (folder == null && !paused) throw new IOException("폴더 동기화가 끝난 뒤 다시 시도해 주세요.");
        for (int from = 0; from < items.size() && !stop.get(); from += CHUNK) {
          List<Item> part = items.subList(from, Math.min(items.size(), from + CHUNK));
          Map<Item, Uri> targets = folder == null ? targets(part) : null;
          for (int i = 0; i < part.size() && !stop.get(); i++) {
            Item item = part.get(i);
            progress.update(from + i + 1, items.size(), item.song.title);
            String problem;
            if (folder != null) problem = copy(item, folder);
            else if (targets.get(item) == null) problem = NO_ACCESS;
            else problem = save(item, targets.get(item));
            if (problem == null) saved++;
            else if (!problem.isEmpty()) {
              failed.computeIfAbsent(problem, k -> new ArrayList<>()).add(item.song.title);
              if (problem.equals(NO_ACCESS)) locked.add(item);
            }
          }
        }
      } catch (Exception e) {
        failed.computeIfAbsent(reason(e), k -> new ArrayList<>());
      } finally {
        if (paused) FolderSync.busy.set(false);
        busy.set(false);
      }
      int done = saved;
      main.post(() -> {
        progress.close();
        if (!a.destroyed) finish(done, items.size(), failed, locked, folder != null);
      });
    });
  }

  private void finish(int saved, int all, Map<String, List<String>> failed, List<Item> locked, boolean copies) {
    a.render();
    String result = say(a, copies ? "복사본 %1$d개를 만들었습니다." : "원본 파일 %1$d개에 저장했습니다.", saved);
    if (failed.isEmpty() && !stop.get()) {
      a.toast(result);
      return;
    }
    StringBuilder b = new StringBuilder(result);
    if (stop.get()) b.append("\n").append(a.tr("나머지는 바꾸지 않고 멈췄습니다."));
    for (Map.Entry<String, List<String>> e : failed.entrySet()) {
      b.append("\n\n").append(a.tr(e.getKey()));
      List<String> names = e.getValue();
      for (int i = 0; i < Math.min(5, names.size()); i++) b.append("\n· ").append(names.get(i));
      if (names.size() > 5) b.append("\n").append(say(a, "외 %1$d곡", names.size() - 5));
    }
    SheetDialog.Builder sheet = new SheetDialog.Builder(a)
        .setTitle(saved == all ? "저장했습니다" : saved == 0 ? "저장하지 못했습니다" : "일부만 저장했습니다")
        .setMessage(b.toString()).setNegativeButton("닫기", null);
    if (!locked.isEmpty()) sheet.setPositiveButton("곡 정보를 넣은 복사본 만들기", (d, w) -> chooseFolder(locked));
    sheet.show();
  }

  private boolean pauseSync() throws InterruptedException {
    for (int i = 0; i < 150 && !stop.get(); i++) {
      if (FolderSync.busy.compareAndSet(false, true)) return true;
      Thread.sleep(200);
    }
    return false;
  }

  private boolean writable(Uri uri) {
    return c.checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
        Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED;
  }

  /** The address to write each file through. Files that cannot be written are left out. */
  private Map<Item, Uri> targets(List<Item> items) throws InterruptedException {
    Map<Item, Uri> out = new HashMap<>();
    LinkedHashMap<Uri, Item> ask = new LinkedHashMap<>();
    for (Item item : items) {
      Uri uri = Uri.parse(item.song.uri);
      Uri media = target(uri);
      if (media == null) continue;
      if (Build.VERSION.SDK_INT >= 30 && "media".equals(media.getAuthority()) && !writable(media)) ask.put(media, item);
      else out.put(item, media);
    }
    if (Build.VERSION.SDK_INT >= 30 && !ask.isEmpty() && request(ask.keySet())) // Leaves only the granted ones.
      for (Map.Entry<Uri, Item> e : ask.entrySet()) out.put(e.getValue(), e.getKey());
    return out;
  }

  @androidx.annotation.RequiresApi(30)
  private boolean request(Collection<Uri> files) throws InterruptedException {
    // One address the system does not accept would turn down the whole request.
    files.removeIf(uri -> question(Collections.singletonList(uri)) == null);
    IntentSender all = files.isEmpty() ? null : question(files);
    return all != null && ask(all);
  }

  @androidx.annotation.RequiresApi(30)
  private IntentSender question(Collection<Uri> files) {
    try {
      return MediaStore.createWriteRequest(c.getContentResolver(), new ArrayList<>(files)).getIntentSender();
    } catch (RuntimeException e) {
      return null;
    }
  }

  /** Write requests only take the address of a song, not the general address of a file. */
  private static Uri song(Uri media) {
    List<String> path = media.getPathSegments();
    return path.size() == 3 && path.get(1).equals("file")
        ? Uri.withAppendedPath(MediaStore.Audio.Media.getContentUri(path.get(0)), path.get(2)) : media;
  }

  private Uri target(Uri uri) {
    if ("file".equals(uri.getScheme())) return new File(uri.getPath()).canWrite() ? uri : null;
    if ("media".equals(uri.getAuthority())) return uri;
    if (writable(uri) && supportsWrite(uri)) return uri;
    // Older imports took read access only. The same file can often be reached through the media list.
    if (Build.VERSION.SDK_INT >= 29)
      try {
        Uri media = MediaStore.getMediaUri(c, uri);
        if (media != null) return song(media);
      } catch (RuntimeException ignored) {
      }
    return null;
  }

  private boolean supportsWrite(Uri uri) {
    if (!DocumentsContract.isDocumentUri(c, uri)) return true;
    try (Cursor row = c.getContentResolver()
        .query(uri, new String[] {DocumentsContract.Document.COLUMN_FLAGS}, null, null, null)) {
      return row != null && row.moveToFirst()
          && (row.getInt(0) & DocumentsContract.Document.FLAG_SUPPORTS_WRITE) != 0;
    } catch (RuntimeException e) {
      return false;
    }
  }

  static File folder(Context c) throws IOException {
    File dir = new File(c.getNoBackupFilesDir(), "tags");
    if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("No folder");
    return dir;
  }

  private static SharedPreferences journal(Context c) { return c.getSharedPreferences("tag_writes", 0); }

  /** Clears leftovers, but never the backup of a file whose fate is unknown. */
  private static void sweep(Context c) throws IOException {
    File[] files = folder(c).listFiles();
    if (files == null) return;
    for (File f : files) if (!journal(c).contains(f.getName().replaceFirst("\\..*$", ""))) f.delete();
  }

  private String hash(File f) { return hash(Uri.fromFile(f)); }

  private String hash(Uri uri) {
    try {
      return FolderSync.hash(c, uri, new AtomicBoolean());
    } catch (Exception e) {
      return "";
    }
  }

  private static String reason(Exception e) {
    String words = e.getMessage();
    if (words != null && words.matches("(?s).*[가-힣].*")) return words;
    if (e instanceof SecurityException) return NO_ACCESS;
    if (e.getCause() instanceof ErrnoException && ((ErrnoException) e.getCause()).errno == OsConstants.ENOSPC)
      return "저장공간이 부족합니다";
    return "파일을 읽거나 저장하지 못했습니다";
  }

  /** Copies the original and builds the new file next to it. Nothing outside the app changes yet. */
  private void prepare(Item item, File backup, File fresh) throws Exception {
    long size;
    Uri uri = Uri.parse(item.song.uri);
    try (ParcelFileDescriptor fd = c.getContentResolver().openFileDescriptor(uri, "r")) {
      size = fd == null ? 0 : fd.getStatSize();
    }
    long extra = (item.tags.cover == null ? 0 : item.tags.cover.length) + (32L << 20);
    if (backup.getParentFile().getUsableSpace() < 2 * Math.max(0, size) + extra) throw new IOException("저장공간이 부족합니다");
    try (InputStream in = c.getContentResolver().openInputStream(uri);
        FileOutputStream out = new FileOutputStream(backup)) {
      if (in == null) throw new IOException("파일을 열 수 없습니다");
      byte[] buffer = new byte[1 << 16];
      int n;
      while ((n = in.read(buffer)) != -1) {
        if (stop.get()) throw new InterruptedIOException();
        out.write(buffer, 0, n);
      }
      out.getFD().sync();
    }
    if (size > 0 && backup.length() != size) throw new IOException("파일을 끝까지 읽지 못했습니다");
    TagFile.write(backup, fresh, item.tags);
    try {
      TagFile.verify(backup, fresh, item.tags);
    } catch (TagFile.Refused e) {
      throw e;
    } catch (IOException e) {
      throw new IOException("새 파일이 원본과 맞지 않아 저장하지 않았습니다");
    }
    if (stop.get()) throw new InterruptedIOException();
  }

  /** @return null when saved, an empty text when stopped, or what went wrong. */
  private String save(Item item, Uri target) {
    String id = UUID.randomUUID().toString();
    File backup = null, fresh = null;
    boolean keep = false;
    try {
      backup = new File(folder(c), id + ".original");
      fresh = new File(folder(c), id + ".new");
      String analysed = AnalysisStore.get(item.song) == null ? "" : AnalysisStore.stamp(c, item.song);
      prepare(item, backup, fresh);
      String before = hash(backup), after = hash(fresh);
      if (!before.equals(hash(target))) return "저장하는 동안 다른 앱이 파일을 바꿔 건너뛰었습니다";
      if (before.equals(after)) return null;
      JSONObject note = new JSONObject().put("uri", target.toString()).put("title", item.song.title).put("id", item.song.id)
          .put("name", MusicFiles.name(c, Uri.parse(item.song.uri))).put("before", before).put("after", after);
      if (!journal(c).edit().putString(id, note.toString()).commit()) throw new IOException("저장공간이 부족합니다");
      keep = true;
      boolean paused = hold(item.song.uri);
      String problem = null;
      try {
        try {
          overwrite(target, fresh);
        } catch (Exception e) {
          problem = reason(e);
        }
        String now = hash(target);
        if (now.equals(after)) problem = null;
        else if (now.equals(before)) problem = problem == null ? "파일이 바뀌지 않았습니다" : problem;
        else if (restored(target, backup, before)) problem = "저장하다 문제가 생겨 원본으로 되돌렸습니다";
        else return "원본으로 되돌리지 못했습니다. 백업을 보관하고 있으니 앱을 다시 열어 되돌려 주세요.";
      } finally {
        if (paused) resume();
      }
      keep = false;
      if (problem == null) remember(item.song, after, analysed);
      journal(c).edit().remove(id).commit();
      return problem;
    } catch (InterruptedIOException e) {
      return "";
    } catch (Exception | OutOfMemoryError e) {
      return e instanceof Exception ? reason((Exception) e) : "파일이 너무 커서 처리하지 못했습니다";
    } finally {
      if (fresh != null) fresh.delete();
      if (backup != null && !keep) backup.delete();
    }
  }

  private boolean restored(Uri target, File backup, String before) {
    for (int i = 0; i < 2; i++) {
      try {
        overwrite(target, backup);
      } catch (Exception e) {
        android.util.Log.w("CoolPlayer", "Restore", e);
      }
      if (before.equals(hash(target))) return true;
    }
    return false;
  }

  private ParcelFileDescriptor descriptor(Uri uri) throws Exception {
    Exception last = null;
    // "rw" leaves the content alone until the first byte is written, so it is tried first.
    for (String mode : new String[] {"rw", "rwt", "wt"})
      for (int attempt = 0; attempt < 2; attempt++)
        try {
          ParcelFileDescriptor fd = c.getContentResolver().openFileDescriptor(uri, mode);
          if (fd != null) return fd;
          break;
        } catch (SecurityException e) {
          if (Build.VERSION.SDK_INT != 29 || attempt > 0 || !(e instanceof RecoverableSecurityException)
              || !ask(((RecoverableSecurityException) e).getUserAction().getActionIntent().getIntentSender())) throw e;
        } catch (FileNotFoundException | IllegalArgumentException | UnsupportedOperationException e) {
          last = e;
          break;
        }
    throw last == null ? new IOException("파일을 열 수 없습니다") : last;
  }

  /** From here on nothing is cancelled: a half-written original is worse than a slow answer. */
  private void overwrite(Uri target, File from) throws Exception {
    ParcelFileDescriptor fd = descriptor(target);
    try (FileInputStream in = new FileInputStream(from);
        FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(fd)) {
      FileChannel channel = out.getChannel();
      try {
        StructStatVfs disk = Os.fstatvfs(fd.getFileDescriptor());
        long grow = from.length() - channel.size();
        if (grow > 0 && disk.f_bavail * disk.f_frsize < grow + (1 << 20)) throw new IOException("저장공간이 부족합니다");
      } catch (ErrnoException ignored) {
      }
      channel.position(0);
      byte[] buffer = new byte[1 << 16];
      int n;
      while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
      channel.truncate(from.length());
      try {
        fd.getFileDescriptor().sync();
      } catch (SyncFailedException ignored) {
        // Some providers cannot sync. The content is read back right after this anyway.
      }
    }
  }

  private static <T> T onMain(Callable<T> job) throws Exception {
    FutureTask<T> task = new FutureTask<>(job);
    main.post(task);
    return task.get();
  }

  /** The player keeps reading at the old positions, so it has to let go of the file first. */
  private static boolean hold(String uri) throws Exception {
    String key = MusicFiles.key(uri);
    return onMain(() -> {
      PlaybackService s = PlaybackService.active();
      if (s == null || s.player == null || s.player.getPlaybackState() == Player.STATE_IDLE) return false;
      for (int i : new int[] {s.player.getCurrentMediaItemIndex(), s.player.getNextMediaItemIndex()}) {
        if (i < 0 || i >= s.player.getMediaItemCount()) continue;
        MediaItem item = s.player.getMediaItemAt(i);
        if (item.localConfiguration == null || !MusicFiles.key(item.localConfiguration.uri.toString()).equals(key)) continue;
        s.player.stop();
        return true;
      }
      return false;
    });
  }

  private static void resume() {
    main.post(() -> {
      PlaybackService s = PlaybackService.active();
      if (s != null && s.player != null && s.player.getPlaybackState() == Player.STATE_IDLE) s.player.prepare();
    });
  }

  // ---- Keeping the library in step -----------------------------------------------------------

  static boolean sameFile(Track a, Track b) {
    String x = MusicFiles.key(a.uri), y = MusicFiles.key(b.uri);
    return x.equals(y) || !a.mediaDocument.isEmpty() && (a.documentKey().equals(y) || a.mediaDocument.equals(b.mediaDocument))
        || !b.mediaDocument.isEmpty() && b.documentKey().equals(x);
  }

  /** The first part of the stamp is the song itself, the others are its lyric and cover files. */
  static String restamp(String old, String now) {
    if (old.isEmpty() || now.isEmpty()) return "";
    int cut = old.indexOf('|');
    return now + (cut < 0 ? "" : old.substring(cut));
  }

  private static String stamp(Context c, String uri) {
    try (Cursor row = c.getContentResolver().query(Uri.parse(uri), new String[] {
        DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED}, null, null, null)) {
      return row != null && row.moveToFirst() && row.getLong(1) > 0 ? row.getLong(0) + ":" + row.getLong(1) : "";
    } catch (RuntimeException e) {
      return "";
    }
  }

  /** Folder sync compares these two values, so without them the song would look like a new file. */
  static List<Track> adopt(Context c, Library lib, Track song, String hash) {
    List<Track> changed = new ArrayList<>();
    for (Track t : lib.tracks) {
      if (!sameFile(t, song) || t.fingerprint.isEmpty() && t.fileStamp.isEmpty()) continue;
      if (!t.fingerprint.isEmpty()) t.fingerprint = hash;
      t.fileStamp = restamp(t.fileStamp, stamp(c, t.uri));
      changed.add(t);
    }
    return changed;
  }

  private void remember(Track song, String hash, String analysed) {
    try {
      onMain(() -> {
        Library lib = LibraryStore.get(c).editing();
        for (Track t : adopt(c, lib, song, hash)) lib.save(t);
        return null;
      });
    } catch (Exception e) {
      android.util.Log.w("CoolPlayer", "Library not updated", e);
    }
    if (analysed.isEmpty()) return;
    // The sound is the same, so its measurements stay valid for the new file.
    AnalysisStore.work.execute(() -> {
      AnalysisStore.Value old = AnalysisStore.get(song);
      if (old == null || !analysed.equals(old.stamp)) return;
      synchronized (AnalysisStore.class) {
        AnalysisStore.open(c);
        AnalysisStore.Value next = new AnalysisStore.Value(old.loud, old.peak, old.bpm, AnalysisStore.stamp(c, song));
        AnalysisStore.write(AnalysisStore.db, song, next);
        AnalysisStore.tracks.put(song.id, next);
      }
    });
  }

  // ---- Copies --------------------------------------------------------------------------------

  private String copy(Item item, Uri tree) {
    String id = UUID.randomUUID().toString();
    File source = null, fresh = null;
    try {
      source = new File(folder(c), id + ".original");
      fresh = new File(folder(c), id + ".new");
      prepare(item, source, fresh);
      String name = MusicFiles.name(c, Uri.parse(item.song.uri));
      if (name.isEmpty()) name = AudioExport.fileName(item.song) + "." + item.song.format.toLowerCase(Locale.ROOT);
      put(fresh, tree, name);
      return null;
    } catch (InterruptedIOException e) {
      return "";
    } catch (Exception | OutOfMemoryError e) {
      return e instanceof Exception ? reason((Exception) e) : "파일이 너무 커서 처리하지 못했습니다";
    } finally {
      if (fresh != null) fresh.delete();
      if (source != null) source.delete();
    }
  }

  private void put(File from, Uri tree, String name) throws Exception {
    Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
    ContentResolver cr = c.getContentResolver();
    Uri made = DocumentsContract.createDocument(cr, parent,
        AudioExport.mime(name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)), name);
    if (made == null) throw new IOException("선택한 폴더에 파일을 만들 수 없습니다");
    try {
      MediaPanel.transfer(c, from, made);
      if (!hash(from).equals(hash(made))) throw new IOException("선택한 폴더에 파일을 끝까지 저장하지 못했습니다");
    } catch (Exception e) {
      DocumentsContract.deleteDocument(cr, made);
      throw e;
    }
  }

  // ---- After an interruption -----------------------------------------------------------------

  /** Call once after the library is ready. Puts back an original the app was closed in the middle of writing. */
  static void recover(MainActivity a) {
    Context c = a.getApplicationContext();
    if (journal(c).getAll().isEmpty() || !busy.compareAndSet(false, true)) return;
    TagEditor editor = current = new TagEditor(a);
    editor.quiet = true;
    work.execute(() -> {
      List<String> left = new ArrayList<>();
      int[] restored = {0};
      try {
        for (String id : journal(c).getAll().keySet()) if (!editor.settle(id, false, restored)) left.add(id);
      } finally {
        busy.set(false);
      }
      main.post(() -> {
        if (a.destroyed) return;
        if (restored[0] > 0) a.toast(say(a, "저장하다 멈춘 파일 %1$d개를 원본으로 되돌렸습니다.", restored[0]));
        if (!left.isEmpty()) editor.offerBackups(left);
      });
    });
  }

  /** @return whether nothing is left to do for this file. */
  private boolean settle(String id, boolean ask, int[] restored) {
    try {
      JSONObject note = new JSONObject(journal(c).getString(id, "{}"));
      File backup = new File(folder(c), id + ".original");
      Uri target = Uri.parse(note.getString("uri"));
      String now = hash(target), before = note.getString("before");
      if (!now.equals(note.getString("after")) && !now.equals(before)) {
        if (!backup.isFile() || !before.equals(hash(backup))) return false;
        if (ask && Build.VERSION.SDK_INT >= 30 && "media".equals(target.getAuthority()) && !writable(target)
            && !request(new ArrayList<>(Collections.singletonList(target)))) return false;
        if (!restored(target, backup, before)) return false;
        restored[0]++;
      }
      // The file was finished but the app closed before the library heard about it.
      if (now.equals(note.getString("after"))) {
        Track t = Library.catalog(c).find(note.optString("id"));
        if (t != null) remember(t, now, "");
      }
      journal(c).edit().remove(id).commit();
      backup.delete();
      new File(folder(c), id + ".new").delete();
      return true;
    } catch (Exception e) {
      return false;
    }
  }

  private void offerBackups(List<String> ids) {
    StringBuilder names = new StringBuilder();
    for (String id : ids)
      try {
        names.append("\n· ").append(new JSONObject(journal(c).getString(id, "{}")).optString("title"));
      } catch (JSONException ignored) {
      }
    new SheetDialog.Builder(a).setTitle("저장하다 멈춘 파일이 있습니다")
        .setMessage(a.tr("원본에 저장하는 도중 앱이 닫혀 파일이 온전하지 않을 수 있습니다. 저장하기 전 원본을 앱에 보관하고 있습니다.") + names)
        .setPositiveButton("원본으로 되돌리기", (d, w) -> {
          if (!busy.compareAndSet(false, true)) return;
          current = this;
          quiet = false;
          work.execute(() -> {
            int[] restored = {0};
            int failed = 0;
            try {
              for (String id : ids) if (!settle(id, true, restored)) failed++;
            } finally {
              busy.set(false);
            }
            boolean complete = failed == 0;
            main.post(() -> {
              if (!a.destroyed) a.toast(complete ? "원본으로 되돌렸습니다."
                  : "되돌리지 못한 파일이 있습니다. 저장장치가 연결되어 있는지 확인해 주세요. 백업은 그대로 보관합니다.");
            });
          });
        })
        .setNegativeButton("나중에", null).show();
  }
}
