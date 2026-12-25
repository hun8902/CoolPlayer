package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import androidx.media3.common.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

public final class LibraryToolsRegression extends Instrumentation {
  int count;
  Context c;
  String root =
      DocumentsContract.buildTreeDocumentUri("com.coolplayer.testfixture", "root").toString();

  @Override
  public void onCreate(Bundle args) {
    super.onCreate(args);
    start();
  }

  void check(boolean condition, String label) {
    if (!condition) throw new AssertionError(label);
    count++;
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

  FolderSync.Scan scan(Library lib) throws Exception {
    FolderSync.Scan scan = new FolderSync.Scan(c, new AtomicBoolean());
    scan.read(lib, root);
    scan.reconcile(lib);
    lib.reindex();
    return scan;
  }

  void sound() throws Exception {
    ToneProcessor t = new ToneProcessor();
    t.configure(
        new androidx.media3.common.audio.AudioProcessor.AudioFormat(
            48000, 2, C.ENCODING_PCM_16BIT));
    t.flush();
    ToneProcessor.Profile p = new ToneProcessor.Profile();
    p.db[5] = 6;
    t.next = new ToneProcessor.Settings(p, 2);
    ByteBuffer b = ByteBuffer.allocateDirect(192000).order(ByteOrder.nativeOrder());
    for (int i = 0; i < 48000; i++) {
      short v = (short) (23198 * Math.sin(i * Math.PI / 24));
      b.putShort(v).putShort((short) (v / 2));
    }
    b.flip();
    t.queueInput(b);
    ByteBuffer out = t.getOutput();
    int max = 0;
    int delta = 0;
    while (out.hasRemaining()) {
      int l = out.getShort(), r = out.getShort();
      max = Math.max(max, Math.abs(l));
      delta = Math.max(delta, Math.abs(l - 2 * r));
    }
    check(max <= 29204 && max > 29000, "linked peak");
    check(delta < 8, "linked balance");
    int[] cfg = SoundLab.parse("");
    cfg[0] = 2;
    double[] pair = {321, -876};
    new SoundLab.Chain(SoundLab.encode(cfg), 48000).apply(pair);
    check(pair[0] == -876 && pair[1] == 321, "channel swap");
    cfg[0] = 1;
    new SoundLab.Chain(SoundLab.encode(cfg), 48000).apply(pair);
    check(pair[0] == pair[1], "mono");
    SoundLab.Meter meter = new SoundLab.Meter();
    for (int j = 0; j < 20000; j++) meter.tick(334, -334, 48000);
    check(
        Practice.subtitles("1\n00:00:01,234 --> 00:00:03,456\n<i>hello</i>\n\n")
            .equals("[00:01.234]hello\n"),
        "SRT to LRC");
    check(
        Practice.subtitles("Dialogue: 0,0:00:01.50,0:00:02.20,a,b,0,0,0,,hello")
            .contains("[00:01.500]hello"),
        "ASS to LRC");
    check(
        Concert.cue("TITLE \"Song\"\nINDEX 01 01:10:15").equals("01:10.200 Song\n"),
        "CUE frame conversion");
    double[] leftEnv = new double[430], rightEnv = new double[455];
    Random gen = new Random(17);
    for (int j = 0; j < 430; j++) rightEnv[j + 25] = leftEnv[j] = gen.nextDouble();
    check(VideoLab.match(leftEnv, rightEnv) == 500, "sync offset");
    Library.Track song = new Library.Track();
    song.title = "A";
    song.artist = "B";
    song.duration = 12345;
    song.uri = "file:///private";
    String json = Exchange.encode("QA", Arrays.asList(song, song), song, 333, false);
    check(
        !json.contains("private")
            && new org.json.JSONObject(json).getJSONArray("items").length() == 2,
        "portable repeated tracks");
    check(Exchange.match(Arrays.asList(song, song), 12345) == null, "ambiguous song skipped");
    check(Exchange.match(Collections.singletonList(song), 12400) == song, "music match");
    check(
        RemoteMusic.parse(
                    RemoteMusic.address("https://music.invalid/a/list.m3u"),
                    "#EXTM3U\n"
                        + "#EXTINF:52,Song\n"
                        + "song.flac\n"
                        + "http://music.invalid/b.mp3\n"
                        + "https://other.invalid/c.mp3")
                .size()
            == 1,
        "same server only");
    check(Discovery.cell("=1+1").equals("\"'=1+1\""), "spreadsheet value escaped");
    Listening.Row row = new Listening.Row();
    row.bpm = 110;
    row.last = 0;
    song.rating = 3;
    String[] rule = {"mix", "b", "", "", "", "3", "100", "120", "20", "1"};
    check(Discovery.matches(song, row, rule, 22000), "rule match");
    row.bpm = 0;
    check(!Discovery.matches(song, row, rule, 22000), "unknown BPM rejected");
    check(
        Migration.parse("Track Name,Artist Name(s)\n\"A, B\",C")
            .get(0)
            .equals(Exchange.key("A, B", "C")),
        "CSV quoted");
    check(
        Migration.parse("[playlist]\nTitle1=C - Song").get(0).equals(Exchange.key("Song", "C")),
        "PLS");
    check(
        Migration.parse(
                "<playlist><trackList><track><title>T</title><creator>A</creator></track></trackList></playlist>")
            .get(0)
            .equals(Exchange.key("T", "A")),
        "XSPF");
    // One import for every kind of list: the content decides, not the person.
    for (String raw : new String[] {"Track Name,Artist Name(s)\n\"A, B\",C", "\ufeff[playlist]\nTitle1=C - Song", "<playlist/>", "제목,가수\n가,나"})
      check(Migration.reads(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8)), "a table: " + raw);
    for (String raw : new String[] {"#EXTM3U\n#EXTINF:1,Title, Song\na.mp3", "Music/title, one.mp3\n", "a.flac\nb.flac"})
      check(!Migration.reads(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8)), "a list of files: " + raw);
    check(Social.checked(new org.json.JSONArray("[0,2]"), 3).size() == 2, "votes");
    try {
      Social.checked(new org.json.JSONArray("[0,0]"), 3);
      throw new AssertionError("duplicate vote");
    } catch (org.json.JSONException ok) {
      check(true, "duplicate vote");
    }
    check(meter.phase < -.99, "negative phase");
    t.next = new ToneProcessor.Settings(new ToneProcessor.Profile(), 0);
    b.rewind();
    t.queueInput(b);
    check(t.getOutput().equals(b.rewind()), "flat bypass");
  }

  @Override
  public void onStart() {
    Bundle report = new Bundle();
    try {
      c = getTargetContext();
      sound();
      LibraryStore store = LibraryStore.get(c);
      Library editor = store.editing();
      check(store.failure == null, "existing catalog");
      Library lib = Library.empty(c);
      FixtureProvider.entry = "A.mp3";
      check(scan(lib).added == 1, "SAF add");
      Library.Track t = lib.tracks.get(0);
      String id = t.id;
      check(t.fingerprint.length() > 32, "fingerprint");
      Library.Track saved = t.copy();
      saved.tags = "피아노";
      saved.title = "나의 음악";
      saved.rating = 5;
      saved.editedFields = 128;
      saved.note = "practice";
      saved.group = "cover";
      saved.alias = "ABC";
      check(
          saved.searchText().contains("ㄴㅇㅇㅇ")
              && saved.searchText().contains("나의음악")
              && saved.searchText().contains("피아노"),
          "initial and tag search");
      Library.Track update = saved.copy();
      update.genre = "changed";
      update.tree = "content://fixture";
      update.fingerprint = "other";
      saved.fingerprint = "first";
      saved.genre = "kept";
      FolderSync.link(Collections.singletonList(saved), update);
      check(saved.genre.equals("kept"), "manual tags survive sync");
      check(saved.same(Library.Track.from(saved.json())), "studio metadata roundtrip");
      check(scan(lib).incoming.isEmpty(), "unchanged skip");
      t.favorite = true;
      t.lyrics = "[00:01.00]테스트";
      t.art = editor.find("cool-player-welcome").art;
      Library.Track clip = Chapters.parse(t, "00:01 구간").get(0);
      lib.append(clip);
      lib.playlists.put("테스트", new ArrayList<>(Arrays.asList(id, clip.id)));
      FixtureProvider.entry = "B.mp3";
      check(scan(lib).moved == 1, "move");
      check(
          t.id.equals(id) && t.favorite && t.lyrics.contains("테스트") && t.uri.equals(clip.uri),
          "preserve metadata and clips");
      FixtureProvider.modified++;
      check(scan(lib).updated == 1, "changed file");
      FixtureProvider.entry = null;
      check(scan(lib).lost == 1 && t.missing && clip.missing, "missing");
      FixtureProvider.entry = "B.mp3";
      check(scan(lib).updated == 1 && !t.missing && !clip.missing, "reappear");
      Library.Track bad = t.copy();
      bad.duration = 500;
      check(FolderSync.link(lib, t, bad) == null, "relink guard");
      TrackDetails.change(clip, "수정", 1000, 2500, t.duration);
      check(clip.duration == 1500 && clip.title.equals("수정"), "edit");
      try {
        TrackDetails.change(clip, "x", 0, 5, t.duration);
        throw new AssertionError();
      } catch (IllegalArgumentException expected) {
        count++;
      }
      ByteArrayOutputStream m = new ByteArrayOutputStream();
      PlaylistIO.write(c, lib, "테스트", m);
      PlaylistIO list = PlaylistIO.parse(c, lib, new ByteArrayInputStream(m.toByteArray()));
      check(list.ids.equals(lib.playlists.get("테스트")) && list.title.equals("테스트"), "M3U8");
      PlaylistIO plain =
          PlaylistIO.parse(
              c,
              lib,
              new ByteArrayInputStream(
                  "\ufeff#EXTM3U\nAlbum/B.mp3\nmissing.mp3\n".getBytes("UTF-8")));
      check(plain.ids.size() == 1 && plain.skipped == 1, "M3U fallback");
      Library repeated = lib.copy();
      repeated.playlists.put("repeat", new ArrayList<>(Arrays.asList(clip.id, id, clip.id)));
      check(
          repeated.playlist("repeat").get(2).id.equals(clip.id)
              && repeated.playlist("repeat").size() == 3,
          "playlist occurrences");
      repeated.tracks.removeIf(item -> item.id.equals(clip.id));
      repeated.reindex();
      repeated.repairReferences();
      check(
          repeated.playlist("repeat").size() == 1 && repeated.playlists.get("repeat").size() == 1,
          "no dangling references");
      check(
          AutoLibraryCallback.songs(lib, "coolplayer:auto:root:list:테스트").get(0).id.equals(id)
              && AutoLibraryCallback.browse(lib, "coolplayer:auto:root:list:테스트", 0, 9).stream()
                  .anyMatch(item -> item.mediaId.endsWith(id) && item.mediaMetadata.isPlayable),
          "Auto playlist order");
      LibraryArchive archive = Listening.io.submit(() -> LibraryArchive.capture(c, lib)).get();
      archive
          .settings
          .put("normalize", true)
          .put("tone.default", new ToneProcessor.Profile().save())
          .put("offset:" + id, -200L);
      archive.positions.put(id, 8500L);
      archive.roots.add(root);
      ByteArrayOutputStream zip = new ByteArrayOutputStream();
      archive.write(zip);
      LibraryArchive read = LibraryArchive.read(c, new ByteArrayInputStream(zip.toByteArray()));
      check(
          read.library.playlists.equals(lib.playlists) && read.library.find(id).favorite,
          "archive playlists");
      check(
          read.library.find(id).lyrics.equals(t.lyrics)
              && new File(read.library.find(id).art).isFile(),
          "archive lyrics + cover");
      check(
          read.library.find(clip.id).duration == 1500
              && read.history.length() == archive.history.length(),
          "archive clips + history");
      check(
          read.settings.getBoolean("normalize")
              && read.settings.getLong("offset:" + id) == -200
              && read.settings.has("tone.default")
              && read.positions.getLong(id) == 8500
              && read.roots.contains(root),
          "settings EQ roots");
      Context isolated =
          new ContextWrapper(c) {
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
              return c.getSharedPreferences("qa17-" + name, mode);
            }
          };
      try (android.database.sqlite.SQLiteDatabase scratch =
          android.database.sqlite.SQLiteDatabase.create(null)) {
        scratch.execSQL(
            "CREATE TABLE daily(song TEXT,day INTEGER,slot INTEGER,driving INTEGER,plays"
                + " INTEGER,complete INTEGER,skips INTEGER,ms INTEGER,last INTEGER,PRIMARY"
                + " KEY(song,day,slot,driving))");
        read.installExtras(isolated, scratch);
        check(
            isolated.getSharedPreferences("settings", 0).getLong("offset:" + id, 0) == -200
                && isolated.getSharedPreferences("settings", 0).getBoolean("normalize", false),
            "restored settings");
        check(
            FolderSync.trees(isolated).contains(root)
                && isolated.getSharedPreferences("positions", 0).getLong(id, 0) == 8500,
            "restored folders and resume");
        check(
            android.database.DatabaseUtils.longForQuery(scratch, "SELECT count(*) FROM daily", null)
                == archive.history.length(),
            "restored listening DB");
      }
      for (String file : new String[] {"sync", "settings", "positions"})
        c.deleteSharedPreferences("qa17-" + file);
      File dbDir = new File(c.getCacheDir(), "qa17-" + UUID.randomUUID());
      dbDir.mkdirs();
      java.nio.file.Files.write(
          new File(dbDir, "library.json").toPath(),
          new org.json.JSONObject()
              .put("tracks", new org.json.JSONArray())
              .put("playlists", new org.json.JSONObject())
              .toString()
              .getBytes("UTF-8"));
      LibraryStore sandbox = new LibraryStore(c, dbDir);
      Library dest = sandbox.editing();
      dest.load(read.library);
      sandbox.save(dest, null, null);
      LibraryStore.writer.submit(() -> {}).get();
      sandbox.close();
      LibraryStore reopened = new LibraryStore(c, dbDir);
      Library loaded = reopened.editing();
      check(
          loaded.find(id).lyrics.equals(t.lyrics)
              && loaded.find(clip.id).clip()
              && loaded.playlists.equals(lib.playlists),
          "restore SQLite round trip");
      reopened.close();
      for (File file : dbDir.listFiles()) file.delete();
      dbDir.delete();
      read.discard();
      try {
        LibraryArchive.read(
            c, new ByteArrayInputStream(Arrays.copyOf(zip.toByteArray(), zip.size() / 2)));
        throw new AssertionError("truncated archive");
      } catch (Exception expected) {
        count++;
      }
      try {
        LibraryArchive.source(c, "file:///private/non-music");
        throw new AssertionError("unsafe file");
      } catch (IOException expected) {
        count++;
      }
      Library.Track copy = t.copy();
      copy.id = UUID.randomUUID().toString();
      copy.uri = "content://different/test";
      lib.append(copy);
      lib.playlists.get("테스트").add(copy.id);
      t.favorite = false;
      FileActions.combine(lib, t, Arrays.asList(t, copy));
      check(
          t.favorite && lib.find(copy.id) == null && lib.playlists.get("테스트").size() == 2,
          "duplicate merge");
      check(
          TrackDetails.diagnosis(2006).contains("권한")
              && TrackDetails.diagnosis(4001).contains("코덱"),
          "diagnoses");
      Library.Track movie = t.copy();
      movie.video = true;
      c.getSharedPreferences("positions", 0).edit().putLong(id, 11000L).apply();
      check(PlaybackContinuity.position(c, movie) == 11000, "resume");
      c.getSharedPreferences("positions", 0).edit().remove(id).apply();
      check(PlaybackContinuity.position(c, movie) == 0, "restart");
      MainActivity a =
          (MainActivity)
              startActivitySync(
                  new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      waitFor(
          () -> a.library != null && a.player != null && PlaybackService.active() != null,
          "activity");
      check(TrackDetails.describe(a, t).contains("Hz"), "file information");
      String key = "test-" + UUID.randomUUID();
      runOnMainSync(
          () -> {
            a.library.playlists.put(key, new ArrayList<>());
            a.library.save();
            store.undo(a);
          });
      check(!editor.playlists.containsKey(key), "undo");
      runOnMainSync(
          () -> {
            a.player.pause();
            a.now = false;
            a.tab = "설정";
            a.render();
            a.organizer.archive();
            a.organizer.folders();
            for (SheetDialog s : new ArrayList<>(SheetDialog.open)) s.dismiss();
          });
      Listening history = PlaybackService.active().tools.history;
      runOnMainSync(
          () -> {
            history.unsaved = 1234;
            history.counted = true;
            history.reset(PlaybackService.active().player);
          });
      check(!history.counted && history.unsaved == 0, "history reset");
      SharedPreferences job = ExportService.state(c);
      if (!job.contains("source")) {
        Library.Track demo = editor.find("cool-player-welcome");
        job.edit()
            .clear()
            .putString("source", demo.id)
            .putString("uri", demo.uri)
            .putString("mode", "AAC")
            .putLong("from", 0)
            .putLong("to", 2000)
            .commit();
        runOnMainSync(() -> ExportService.start(a, null));
        waitFor(() -> !ExportService.busy, "export service");
        File output = ExportService.staged(c);
        check(output != null && output.length() > 100, "staging " + job.getString("error", ""));
        runOnMainSync(() -> a.media.result(null));
        check(output.exists() && job.contains("file"), "save cancel keeps encoded file");
        runOnMainSync(() -> ExportService.start(a, Uri.parse(t.uri)));
        waitFor(() -> !ExportService.busy, "retry");
        check(output.exists() && job.contains("error"), "failure keeps encoded file");
        output.delete();
        job.edit().clear().commit();
      }
      runOnMainSync(a::finish);
      report.putString(
          "stream", "PASS " + count + " checks: library tools, archive, DSP and export retry\n");
      finish(-1, report);
    } catch (Throwable e) {
      report.putString(
          "stream", "FAIL after " + count + " " + android.util.Log.getStackTraceString(e));
      finish(0, report);
    }
  }
}
