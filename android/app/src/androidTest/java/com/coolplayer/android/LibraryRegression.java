package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.os.Bundle;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.*;

public final class LibraryRegression extends Instrumentation {
  int count;
  boolean upgraded;

  void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
    count++;
  }

  @Override
  public void onCreate(Bundle args) {
    super.onCreate(args);
    upgraded = "true".equals(args.getString("upgraded"));
    start();
  }

  void flush() throws Exception {
    LibraryStore.writer.submit(() -> {}).get(30, TimeUnit.SECONDS);
  }

  @Override
  public void onStart() {
    Bundle result = new Bundle();
    try {
      Context c = getTargetContext();
      Library real = LibraryStore.get(c).editing();
      Library exampleCatalog = Library.empty(c);
      Library.Track exampleCatalogTrack = real.find("cool-player-welcome").copy();
      exampleCatalogTrack.uri = "content://media/external_primary/audio/media/131";
      exampleCatalogTrack.mediaDocument = "primary:Music/Test/Album/example.mp3";
      exampleCatalog.append(Library.Track.from(exampleCatalogTrack.json()));
      String saf = android.provider.DocumentsContract.buildDocumentUri(
          "com.android.externalstorage.documents", exampleCatalogTrack.mediaDocument).toString();
      check(exampleCatalog.byDocument(saf) != null && exampleCatalog.byDocument(exampleCatalogTrack.uri) != null, "device / SAF alias");
      check(LibraryCleanup.groups(exampleCatalog.tracks).get("primary:Music/Test").size() == 1,
          "parent folder includes album");
      exampleCatalog.playlists.put("demo", new ArrayList<>(Arrays.asList(exampleCatalogTrack.id, exampleCatalogTrack.id)));
      check(LibraryCleanup.detach(exampleCatalog, Collections.singletonMap(exampleCatalogTrack.id, "changed")).isEmpty(),
          "skip a relinked item");
      check(LibraryCleanup.detach(exampleCatalog, Collections.singletonMap(exampleCatalogTrack.id, exampleCatalogTrack.uri)).size() == 1
          && exampleCatalog.playlists.get("demo").isEmpty() && exampleCatalog.byDocument(saf) == null, "remove repeated references");
      if (upgraded) {
        check(real.find("cool-player-welcome").favorite, "favorite");
        check(
            real.find("cool-player-experience-morning-blue").lyrics.contains("테스트 저장 가사"),
            "edited lyric");
        check(
            real.playlists
                .get("업데이트 검증")
                .equals(
                    Arrays.asList("cool-player-experience-morning-blue", "cool-player-welcome")),
            "playlist order");
      }
      check(
          PlayerWidget.artwork(c, ArtworkProvider.uri("cool-player-welcome").toString()) != null,
          "widget bitmap");
      check(PlayerWidget.artwork(c, "/track/cool-player-welcome") != null, "previous widget URI");
      check(
          Lyrics.parse("[9999999999999999999999:03.00]bad\n[00:01.00]good").size() == 1,
          "invalid minutes ignored");
      check(Lyrics.parse("[00:90.00]bad").isEmpty(), "invalid seconds");
      check(Lyrics.parse("[offset:-1500]\n[00:01.00]x").get(0).time == 0, "clamp");
      ArrayList<Lyrics.Line> parsed =
          Lyrics.parse("[offset:-100]\n[00:01.50][00:03.125]a\n[00:02.00]b");
      check(
          parsed.get(2).time == 3025
              && Lyrics.active(parsed, 1399) == -1
              && Lyrics.active(parsed, 1900) == 1,
          "sync");
      String doc =
          "content://com.android.externalstorage.documents/document/primary%3AMusic%2Fx.mp3";
      String tree = doc.replace("/document/", "/tree/primary%3AMusic/document/");
      check(MusicFiles.key(doc).equals(MusicFiles.key(tree)), "tree document identity");
      check(
          !MusicFiles.key(doc).equals(MusicFiles.key(doc.replace("x.mp3", "y.mp3"))),
          "independent names");
      check(
          !MusicFiles.lyricName("wrong.pdf") && MusicFiles.lyricName("song.LRC"),
          "lyric extensions");
      try {
        MusicFiles.validText("binary\u0000file");
        throw new AssertionError("binary");
      } catch (IOException expected) {
        count++;
      }
      Library.Track a = real.tracks.get(0).copy(), b = real.tracks.get(1).copy();
      a.uri = doc;
      b.uri = doc.replace("mp3", "flac");
      a.lyricUri = tree.replace("mp3", "lrc");
      b.lyricUri = doc.replace("mp3", "lrc");
      MusicFiles.Plan plan = new MusicFiles.Plan(Arrays.asList(a, b), Collections.singleton(a.id));
      check(plan.keep.contains(MusicFiles.key(a.lyricUri)), "shared lyric protected");
      check(
          PlaybackService.resumePosition(false, "A", "B", 15320) == 0,
          "missing track resets position");
      check(PlaybackService.resumePosition(true, "B", "B", 15320) == 15320, "resume same track");
      check(PlaybackService.resumePosition(true, "A", "B", 15320) == 0, "stale position");
      check(
          PlaybackService.remaining(20000, 5000) == 15000
              && PlaybackService.remaining(5000, 20000) == 0,
          "timer deadline");
      File folder = new File(c.getFilesDir(), "experience");
      folder.mkdirs();
      File sample = File.createTempFile("deletion-test-", ".mp3", folder);
      File outside = File.createTempFile("deletion-test-", ".mp3", c.getCacheDir());
      Library.Track good = a.copy(), bad = b.copy();
      good.uri = android.net.Uri.fromFile(sample).toString();
      bad.uri = android.net.Uri.fromFile(outside).toString();
      MusicFiles.Plan deletion =
          new MusicFiles.Plan(
              Arrays.asList(good, bad), new HashSet<>(Arrays.asList(good.id, bad.id)));
      MusicFiles.Outcome outcome = MusicFiles.delete(c, deletion, false);
      check(
          outcome.removed.size() == 1
              && outcome.failed == 1
              && !sample.exists()
              && outside.exists(),
          "partial delete only removes successful file");
      outside.delete();
      File dir = Files.createTempDirectory(c.getCacheDir().toPath(), "library-regression").toFile();
      File json = new File(dir, "library.json");
      JSONObject source =
          new JSONObject()
              .put("tracks", new JSONArray().put(a.json()).put(b.json()))
              .put("playlists", new JSONObject().put("P", new JSONArray().put(b.id).put(a.id)));
      byte[] legacy = source.toString().getBytes(StandardCharsets.UTF_8);
      Files.write(json.toPath(), legacy);
      LibraryStore store = new LibraryStore(c, dir);
      check(store.failure == null && store.catalog().tracks.size() == 2, "migration");
      check(Arrays.equals(legacy, Files.readAllBytes(json.toPath())), "legacy unchanged");
      Library edit = store.editing();
      Library.Track first = edit.find(a.id);
      first.favorite = true;
      StringBuilder text = new StringBuilder();
      for (int n = 0; n < 70000; n++) text.append("가🎶");
      first.lyrics = text.toString();
      store.save(edit, first, null);
      edit.playlists.put("Empty", new ArrayList<>());
      store.save(edit, null, null);
      first.artist = "수정";
      store.save(edit, first, null);
      flush();
      check(store.failure == null, "writer");
      edit.tracks.remove(1);
      edit.reindex();
      edit.playlists.get("P").remove(b.id);
      store.save(edit, null, null);
      flush();
      check(store.catalog().find(b.id) == null, "delete updates index");
      edit.append(b);
      edit.playlists.get("P").add(0, b.id);
      store.save(edit, null, null);
      flush();
      store.close();
      store = new LibraryStore(c, dir);
      check(!store.catalog().hydrated, "metadata only for browser");
      check(store.editing().find(a.id).lyrics.equals(text.toString()), "unicode chunks");
      check(
          store.catalog().find(a.id).artist.equals("수정") && store.catalog().find(a.id).favorite,
          "edits");
      check(store.catalog().playlists.containsKey("Empty"), "empty playlist");
      store.close();
      Files.write(store.primary.toPath(), new byte[] {9, 8, 7});
      store = new LibraryStore(c, dir);
      check(store.failure != null, "corrupt primary refused");
      store.save(Library.empty(c), null, null);
      flush();
      check(store.primary.length() == 3, "failed load cannot overwrite");
      check(
          store.retry(true) && store.editing().find(a.id).lyrics.equals(text.toString()),
          "backup recovery");
      check(store.catalog().playlists.get("P").get(0).equals(b.id), "order after restore");
      store.close();
      File broken =
          Files.createTempDirectory(c.getCacheDir().toPath(), "invalid-regression").toFile();
      File incomplete = new File(broken, "library.json");
      Files.write(incomplete.toPath(), "{\"tracks\":[".getBytes(StandardCharsets.UTF_8));
      LibraryStore invalid = new LibraryStore(c, broken);
      check(invalid.failure != null && !invalid.primary.exists(), "malformed JSON refused");
      Library big = Library.empty(c);
      String timings = "";
      for (int n : new int[] {1000, 5000, 10000}) {
        for (int i = big.tracks.size(); i < n; i++) {
          Library.Track t = a.copy();
          t.id = "id" + i;
          t.uri = doc + i;
          big.append(t);
        }
        long begin = System.nanoTime();
        int hits = 0;
        for (int i = 0; i < n; i++) if (big.find("id" + i) != null) hits++;
        check(hits == n, "indexed lookups");
        timings += " " + n + "=" + ((System.nanoTime() - begin) / 1000000.0) + "ms";
      }
      result.putString(
          "stream",
          "PASS "
              + count
              + " checks; migration, lyrics, backup, documents, widget; indexed lookups"
              + timings
              + "\n");
      finish(-1, result);
    } catch (Throwable e) {
      result.putString(
          "stream", "FAIL after " + count + ": " + android.util.Log.getStackTraceString(e));
      finish(0, result);
    }
  }
}
