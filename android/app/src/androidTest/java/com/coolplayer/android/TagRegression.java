package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.media.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.*;
import android.widget.TextView;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.json.*;

/** Tags inside files, exports that carry them, saving into originals, and splitting a recording. */
public final class TagRegression extends Instrumentation {
  static final String WORDS = "[00:01.000]첫 줄\n[00:03.000]二行目\n[00:06.500]Third 😀";
  int count;
  String step = "start";
  Context c;
  File dir;

  @Override
  public void onCreate(Bundle args) {
    super.onCreate(args);
    start();
  }

  void check(boolean condition, String label) {
    if (!condition) throw new AssertionError(label);
    count++;
  }

  void same(Object got, Object wanted, String label) {
    check(Objects.equals(got, wanted), label + ": [" + got + "] wanted [" + wanted + "]");
  }

  void waitFor(BooleanSupplier ready, String label) throws Exception {
    for (int i = 0; i < 300; i++) {
      AtomicBoolean state = new AtomicBoolean();
      runOnMainSync(() -> state.set(ready.getAsBoolean()));
      if (state.get()) {
        count++;
        return;
      }
      Thread.sleep(100);
    }
    throw new AssertionError(label);
  }

  static View find(View v, String words) {
    if (v.getVisibility() != View.VISIBLE) return null;
    if (v instanceof TextView && v.isClickable() && ((TextView) v).getText().toString().equals(words)) return v;
    if (v instanceof ViewGroup)
      for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
        View found = find(((ViewGroup) v).getChildAt(i), words);
        if (found != null) return found;
      }
    return null;
  }

  /** Presses a button in whichever sheet shows it. */
  void press(MainActivity a, String words) throws Exception {
    AtomicBoolean done = new AtomicBoolean();
    waitFor(() -> {
      if (done.get()) return true;
      List<View> roots = new ArrayList<>();
      for (SheetDialog d : SheetDialog.open) if (d.isShowing()) roots.add(d.getWindow().getDecorView());
      roots.add(a.getWindow().getDecorView());
      for (View root : roots) {
        View key = find(root, a.tr(words));
        if (key == null) continue;
        done.set(true);
        key.performClick();
        return true;
      }
      return false;
    }, "button " + words);
  }

  static void wipe(File folder) {
    File[] files = folder.listFiles();
    if (files != null) for (File f : files) f.delete();
    folder.delete();
  }

  void closeSheets() {
    runOnMainSync(() -> {
      for (SheetDialog d : new ArrayList<>(SheetDialog.open)) d.dismiss();
    });
  }

  File asset(String name, String as) throws IOException {
    File out = new File(dir, as);
    try (InputStream in = c.getAssets().open(name); OutputStream to = new FileOutputStream(out)) {
      byte[] b = new byte[65536];
      int n;
      while ((n = in.read(b)) != -1) to.write(b, 0, n);
    }
    return out;
  }

  String hash(File f) throws Exception { return FolderSync.hash(c, Uri.fromFile(f), new AtomicBoolean()); }

  static TagFile.Tags read(File f) throws IOException {
    try (TagFile.Source s = TagFile.open(f)) {
      return TagFile.read(s, TagFile.ALL);
    }
  }

  static long duration(File f) throws Exception {
    MediaMetadataRetriever r = new MediaMetadataRetriever();
    try {
      r.setDataSource(f.getPath());
      return Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
    } finally {
      r.release();
    }
  }

  Library.Track song(File f, String title) throws Exception {
    Library.Track t = new Library.Track();
    t.id = "tagtest-" + UUID.randomUUID();
    t.uri = Uri.fromFile(f).toString();
    t.title = title;
    t.artist = "시험 가수";
    t.album = "시험 앨범";
    t.albumArtist = "여러 가수";
    t.number = "7";
    t.year = "2024";
    t.genre = "발라드";
    t.composer = "작곡가";
    t.lyrics = WORDS;
    t.art = new File(dir, "cover.png").getPath();
    t.duration = duration(f);
    return t;
  }

  void tags(File mp3) throws Exception {
    step = "tags on the device";
    TagFile.Tags wanted = TagEditor.tags(c, song(mp3, "제목 タイトル 😀"));
    check(wanted.cover != null && wanted.cover.length > 100, "cover read");
    File out = new File(dir, "tagged.mp3");
    TagFile.write(mp3, out, wanted);
    TagFile.verify(mp3, out, wanted);
    check(Arrays.equals(TagFile.sound(mp3), TagFile.sound(out)), "same sound");
    MediaMetadataRetriever r = new MediaMetadataRetriever();
    try {
      r.setDataSource(out.getPath());
      same(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE), "제목 タイトル 😀", "system reads title");
      same(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST), "시험 가수", "system reads artist");
      check(Arrays.equals(r.getEmbeddedPicture(), wanted.cover), "system reads cover");
    } finally {
      r.release();
    }
    check(TagFile.sameLyrics(TagFile.lyrics(c, Uri.fromFile(out).toString()), WORDS), "lyrics in the file");
    same(TagFile.lyrics(c, "content://com.coolplayer.testfixture/none"), null, "missing file");
    same(TagFile.lyrics(c, "not an address"), null, "bad address");
    File junk = new File(dir, "junk.mp3");
    byte[] noise = new byte[200000];
    new Random(4).nextBytes(noise);
    System.arraycopy(new byte[] {'I', 'D', '3', 3, 0, 0, 127, 127, 127, 127}, 0, noise, 0, 10);
    Files.write(junk.toPath(), noise);
    TagFile.lyrics(c, Uri.fromFile(junk).toString());
    count++;
  }

  void exports(File mp3) throws Exception {
    step = "exports";
    Library.Track t = song(mp3, "내보낼 곡");
    Uri uri = Uri.fromFile(mp3);
    Object[][] kinds = {{AudioExport.Mode.MP3, 128}, {AudioExport.Mode.MP3, 320}, {AudioExport.Mode.AAC, 128},
        {AudioExport.Mode.AAC, 256}, {AudioExport.Mode.FLAC, 0}, {AudioExport.Mode.WAV, 0}, {AudioExport.Mode.ORIGINAL, 0}};
    Map<String, Long> sizes = new HashMap<>();
    for (Object[] kind : kinds) {
      AudioExport.Mode mode = (AudioExport.Mode) kind[0];
      int kbps = (Integer) kind[1];
      step = "export " + mode + " " + kbps;
      File raw = File.createTempFile("audio-", "." + AudioExport.extension(c, uri, mode), dir);
      AudioExport.export(c, uri, 2000, 8000, mode, kbps, raw, new AtomicBoolean(), v -> {});
      sizes.put(mode + "" + kbps, raw.length());
      File made = AudioExport.tagged(c, raw, t, 2000, 8000);
      check(made != raw && !raw.exists(), step + " has tags");
      TagFile.Tags got = read(made);
      same(got.text[TagFile.TITLE], "내보낼 곡", step + " title");
      same(got.text[TagFile.ARTIST], "시험 가수", step + " artist");
      same(got.text[TagFile.ALBUM], "시험 앨범", step + " album");
      same(TagFile.pair(got.text[TagFile.TRACK])[0], 7, step + " number");
      check(got.cover != null, step + " cover");
      check(TagFile.sameLyrics(got.lyrics, "[00:00.000]첫 줄\n[00:01.000]二行目\n[00:04.500]Third 😀"),
          step + " lyrics cut to the part: " + got.lyrics);
      check(Math.abs(duration(made) - 6000) < 400, step + " length " + duration(made));
      MediaExtractor player = new MediaExtractor();
      player.setDataSource(made.getPath());
      check(player.getTrackCount() > 0, step + " opens");
      player.release();
      check(made.delete(), step + " removed");
    }
    check(sizes.get("MP3320") > sizes.get("MP3128") * 2, "MP3 quality changes the size");
    check(sizes.get("AAC256") > sizes.get("AAC128") * 5 / 4, "AAC quality changes the size " + sizes);
    same(AudioExport.fileName(3, 12, "AC/DC", "곡: 하나?"), "03 AC_DC - 곡_ 하나_", "file name");
    check(AudioExport.safeName(String.join("", Collections.nCopies(300, "가"))).getBytes("UTF-8").length <= 180, "long file name");
    same(AudioExport.mime("mp3"), "audio/mpeg", "type");
  }

  void batch(MainActivity a, File mp3) throws Exception {
    step = "batch";
    SharedPreferences p = ExportService.state(c);
    if (p.contains("source") || ExportService.busy) return;
    File out = FixtureProvider.folder(c);
    wipe(out);
    Library.Track one = song(mp3, "하나"), two = song(new File(dir, "tagged.mp3"), "둘"), gone = song(mp3, "사라진 곡");
    gone.uri = Uri.fromFile(new File(dir, "none.mp3")).toString();
    two.artist = "알 수 없는 아티스트";
    add(a, one, gone, two);
    Uri tree = DocumentsContract.buildTreeDocumentUri("com.coolplayer.testfixture", "root");
    p.edit().clear().putString("source", "batch").putString("title", "시험").putString("tree", tree.toString())
        .putString("batch", new JSONArray(Arrays.asList(one.id, gone.id, two.id)).toString())
        .putString("mode", "MP3").putInt("kbps", 128).commit();
    runOnMainSync(() -> ExportService.start(a, null));
    waitFor(() -> !ExportService.busy, "batch finished");
    same(p.getInt("batchDone", -1), 2, "songs saved " + p.getAll());
    same(new JSONArray(p.getString("failed", "[]")).optString(0), "사라진 곡", "failed song named");
    same(p.getInt("untagged", -1), 0, "all have tags");
    File first = new File(out, "01 시험 가수 - 하나.mp3"), last = new File(out, "03 둘.mp3");
    check(first.isFile() && last.isFile(), "file names " + Arrays.toString(out.list()));
    same(out.list().length, 2, "nothing else in the folder");
    same(read(first).text[TagFile.TITLE], "하나", "batch title");
    check(read(first).cover != null, "batch cover");
    check(TagFile.sameLyrics(read(first).lyrics, WORDS), "batch lyrics");
    runOnMainSync(() -> a.media.exportStatus());
    check(!p.contains("batchDone"), "result shown once");
    closeSheets();
    wipe(out);
  }

  void add(MainActivity a, Library.Track... songs) throws Exception {
    AtomicBoolean stored = new AtomicBoolean();
    runOnMainSync(() -> {
      for (Library.Track t : songs) a.library.append(t);
      a.library.save(null, stored::set);
    });
    waitFor(stored::get, "stored");
  }

  void originals(MainActivity a) throws Exception {
    step = "original file";
    File f = asset("amazing-grace.mp3", "original.mp3");
    byte[] sound = TagFile.sound(f);
    Library.Track t = song(f, "원본에 쓸 제목");
    t.fingerprint = hash(f);
    add(a, t);
    String before = t.fingerprint;
    runOnMainSync(() -> TagEditor.open(a, Collections.singletonList(t)));
    waitFor(() -> SheetDialog.open.stream().anyMatch(d -> d.isShowing()
        && find(d.getWindow().getDecorView(), a.tr("원본 파일에 저장")) != null), "sheet");
    same(hash(f), before, "nothing is written before the button is pressed");
    press(a, "원본 파일에 저장");
    waitFor(() -> !TagEditor.busy.get() && a.library.find(t.id) != null
        && !a.library.find(t.id).fingerprint.equals(before), "saved");
    TagFile.Tags got = read(f);
    same(got.text[TagFile.TITLE], "원본에 쓸 제목", "title in the original");
    same(got.text[TagFile.COMPOSER], "작곡가", "composer in the original");
    check(got.cover != null && TagFile.sameLyrics(got.lyrics, WORDS), "cover and lyrics in the original");
    check(Arrays.equals(TagFile.sound(f), sound), "sound of the original unchanged");
    same(a.library.find(t.id).fingerprint, hash(f), "library knows the new file");
    check(journal().getAll().isEmpty() && backups().length == 0, "no leftovers");
    closeSheets();
    runOnMainSync(() -> TagEditor.open(a, Collections.singletonList(a.library.find(t.id))));
    waitFor(() -> SheetDialog.top(a) != null || TagEditor.busy.get() == false && SheetDialog.open.isEmpty(), "answered");
    Thread.sleep(700);
    runOnMainSync(() -> check(SheetDialog.top(a) != null && find(SheetDialog.top(a).getWindow().getDecorView(), a.tr("원본 파일에 저장")) == null,
        "nothing is left to change"));
    closeSheets();

    step = "interrupted write";
    byte[] good = Files.readAllBytes(f.toPath());
    String was = hash(f);
    File backup = new File(TagEditor.folder(c), "interrupted.original");
    Files.write(backup.toPath(), good);
    Files.write(f.toPath(), Arrays.copyOf(good, good.length / 3));
    note("interrupted", f, t.id, was, "never");
    runOnMainSync(() -> TagEditor.recover(a));
    waitFor(() -> !TagEditor.busy.get() && journal().getAll().isEmpty(), "recovered");
    check(Arrays.equals(Files.readAllBytes(f.toPath()), good) && !backup.exists(), "original put back");

    step = "backup that cannot be used";
    Files.write(backup.toPath(), new byte[10]);
    note("interrupted", f, t.id, "other", "never");
    runOnMainSync(() -> TagEditor.recover(a));
    press(a, "나중에");
    check(journal().contains("interrupted") && backup.exists(), "unresolved backup is kept");
    same(hash(f), was, "file left alone");
    journal().edit().clear().commit();
    backup.delete();

    step = "finished before the library heard";
    a.library.find(t.id).fingerprint = "old";
    note("interrupted", f, t.id, "older", was);
    runOnMainSync(() -> TagEditor.recover(a));
    waitFor(() -> !TagEditor.busy.get() && journal().getAll().isEmpty(), "settled");
    same(a.library.find(t.id).fingerprint, was, "fingerprint caught up");
  }

  SharedPreferences journal() { return c.getSharedPreferences("tag_writes", 0); }

  String[] backups() throws IOException { return TagEditor.folder(c).list(); }

  void note(String id, File f, String track, String before, String after) throws Exception {
    journal().edit().putString(id, new JSONObject().put("uri", Uri.fromFile(f).toString()).put("title", "시험")
        .put("id", track).put("name", f.getName()).put("before", before).put("after", after).toString()).commit();
  }

  void sync() throws Exception {
    step = "folder sync";
    String root = DocumentsContract.buildTreeDocumentUri("com.coolplayer.testfixture", "root").toString();
    FixtureProvider.entry = "A.mp3";
    FixtureProvider.modified = 1;
    Library lib = Library.empty(c);
    FolderSync.Scan first = new FolderSync.Scan(c, new AtomicBoolean());
    first.read(lib, root);
    first.reconcile(lib);
    lib.reindex();
    Library.Track t = lib.tracks.get(0);
    String id = t.id, real = t.fingerprint;
    t.fileStamp += "|A.lrc:1:2";
    t.fingerprint = "before the write";
    FixtureProvider.modified = 2;
    same(TagEditor.adopt(c, lib, t, real).size(), 1, "one song updated");
    check(t.fileStamp.endsWith(":2|A.lrc:1:2"), "stamp follows the file " + t.fileStamp);
    t.fileStamp = TagEditor.restamp(t.fileStamp.substring(0, t.fileStamp.indexOf('|')), "100000:2");
    FolderSync.Scan again = new FolderSync.Scan(c, new AtomicBoolean());
    again.read(lib, root);
    check(again.incoming.isEmpty(), "sync sees no change");
    again.reconcile(lib);
    check(lib.tracks.size() == 1 && lib.tracks.get(0).id.equals(id) && again.added + again.lost == 0, "still the same song");
    FixtureProvider.modified = 1;
    same(TagEditor.restamp("", "1:2"), "", "songs outside folders have no stamp");
  }

  void split(MainActivity a, File mp3) throws Exception {
    step = "split";
    Library.Track src = song(mp3, "긴 음원 " + UUID.randomUUID());
    src.artist = "밴드";
    src.album = "앨범 없음";
    add(a, src);
    ArrayList<Library.Track> parts = Chapters.parse(src, "00:00 첫 곡\n00:03 손님 - 둘째\n00:06 셋째");
    same(parts.get(1).artist + parts.get(1).album + parts.get(1).albumArtist, "손님" + src.title + src.albumArtist, "details");
    same(parts.get(0).art, src.art, "cover comes along");
    parts.get(1).lyrics = "[00:01.000]줄";
    runOnMainSync(() -> a.media.commit(src, parts));
    List<String> ids = new ArrayList<>(a.library.playlists.get(src.title));
    same(ids.size(), 3, "three songs");
    runOnMainSync(() -> {
      List<Library.Track> cut = Concert.cut(a, src);
      check(cut.size() == 3, "split is found again");
      a.media.commit(src, Chapters.parse(src, "00:00 첫 곡\n00:04 손님 - 둘째와 셋째"), Collections.emptyList(), cut);
    });
    same(a.library.playlists.get(src.title), ids.subList(0, 2), "same songs, same list");
    same(a.library.find(ids.get(1)).startMs, 4000L, "time changed");
    same(a.library.find(ids.get(1)).title, "둘째와 셋째", "name changed");
    same(LyricFiles.offset(c, a.library.find(ids.get(1))), -1000L, "lyrics still fit");
    check(a.library.find(ids.get(2)) == null, "joined song removed");
    press(a, "실행 취소");
    waitFor(() -> a.library.find(ids.get(2)) != null && a.library.playlists.get(src.title).equals(ids), "undone");
    same(a.library.find(ids.get(1)).startMs, 3000L, "time restored");
    same(LyricFiles.offset(c, a.library.find(ids.get(1))), 0L, "lyric offset restored");
    for (String id : ids) c.getSharedPreferences("settings", 0).edit().remove("offset:" + id).apply();
    runOnMainSync(() -> {
      Concert.names(a.studio, src, Chapters.parse(src, "00:00 a\n00:03 b"), "", Collections.emptyList());
      Concert.show(a.studio, src);
      a.media.split(src, "");
      a.media.range(src);
      a.media.export(Concert.cut(a, src));
    });
    closeSheets();
    runOnMainSync(() -> a.library.playlists.remove(src.title));
  }

  @Override
  public void onStart() {
    Bundle report = new Bundle();
    MainActivity[] host = {null};
    try {
      c = getTargetContext();
      dir = new File(c.getCacheDir(), "tagtest");
      wipe(dir);
      dir.mkdirs();
      check(LibraryStore.get(c).failure == null && journal().getAll().isEmpty(), "clean start");
      asset("morning-blue-cover.png", "cover.png");
      File mp3 = asset("amazing-grace.mp3", "source.mp3");
      check(duration(mp3) > 10000, "long enough");
      tags(mp3);
      exports(mp3);
      MainActivity a = host[0] = (MainActivity) startActivitySync(
          new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      waitFor(() -> a.library != null && a.player != null && PlaybackService.active() != null, "activity");
      sync();
      originals(a);
      batch(a, mp3);
      split(a, mp3);
      report.putString("stream", "PASS " + count + " checks: tags, exports, original files, sync and splitting\n");
      clean(host[0]);
      finish(-1, report);
    } catch (Throwable e) {
      clean(host[0]);
      report.putString("stream", "FAIL " + step + " after " + count + " " + android.util.Log.getStackTraceString(e));
      finish(0, report);
    }
  }

  void clean(MainActivity a) {
    if (a != null)
      runOnMainSync(() -> {
        for (SheetDialog d : new ArrayList<>(SheetDialog.open)) d.dismiss();
        String folder = Uri.fromFile(dir).toString();
        Set<String> mine = new HashSet<>();
        for (Library.Track t : a.library.tracks) if (t.uri.startsWith(folder)) mine.add(t.id);
        a.library.tracks.removeIf(t -> mine.contains(t.id));
        for (List<String> list : a.library.playlists.values()) list.removeAll(mine);
        a.library.reindex();
        a.library.save();
        a.finish();
      });
    if (dir != null) wipe(dir);
  }
}
