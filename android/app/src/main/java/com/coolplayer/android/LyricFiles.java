package com.coolplayer.android;

import android.content.*;
import android.os.*;
import android.util.AtomicFile;
import com.coolplayer.android.Library.Track;
import com.coolplayer.android.Lyrics.Result;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.json.*;

/** Private per-track journal. It never rewrites audio, tags, or sidecars. */
final class LyricFiles {
  static final Handler main = new Handler(Looper.getMainLooper());
  static final ExecutorService io = Executors.newSingleThreadExecutor();

  static SharedPreferences settings(Context c) {
    return c.getSharedPreferences("settings", 0);
  }

  static long offset(Context c, Track t) {
    return settings(c).getLong("offset:" + t.id, 0);
  }

  static File folder(Context c, String id) {
    return new File(
        new File(c.getFilesDir(), "lyric-journal"),
        UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8)).toString());
  }

  static void write(File file, JSONObject obj) throws IOException {
    AtomicFile f = new AtomicFile(file);
    FileOutputStream out = f.startWrite();
    try {
      out.write(obj.toString().getBytes(StandardCharsets.UTF_8));
      f.finishWrite(out);
    } catch (Exception e) {
      f.failWrite(out);
      throw new IOException(e);
    }
  }

  static JSONObject read(File file) throws Exception {
    return new JSONObject(new String(new AtomicFile(file).readFully(), StandardCharsets.UTF_8));
  }

  static File[] history(Context c, Track t) {
    File[] files = folder(c, t.id).listFiles((dir, name) -> name.endsWith(".previous"));
    if (files == null) return new File[0];
    Arrays.sort(files, Comparator.comparing(File::getName).reversed());
    return files;
  }

  static void stage(Context c, Track before, Result r) throws Exception {
    write(
        new File(folder(c, before.id), "review.json"),
        new JSONObject()
            .put("before", LyricData.signature(before))
            .put("id", r.id)
            .put("source", r.source)
            .put("artist", r.artist)
            .put("title", r.title)
            .put("album", r.album)
            .put("seconds", r.seconds)
            .put("text", r.text)
            .put("reason", r.reason));
  }

  static Result candidate(Context c, Track t) throws Exception {
    JSONObject j = read(new File(folder(c, t.id), "review.json"));
    if (!LyricData.signature(t).equals(j.getString("before")))
      throw new IOException("곡 정보가 달라졌습니다");
    Result r =
        Result.of(
            j.getString("source"),
            j.getString("id"),
            j.getString("title"),
            j.getString("artist"),
            j.getString("album"),
            j.getDouble("seconds"),
            j.getString("text"));
    r.reason = j.optString("reason");
    return r;
  }

  static void assign(Track t, Result r, boolean manual, String batch, String link) {
    t.lyrics = r.text;
    t.lyricSource = r.id.isEmpty() ? r.source : r.key();
    t.lyricBatch = batch;
    t.lyricUri = link;
    t.syncLyrics = "";
    if (!r.id.isEmpty() && manual) {
      t.lyricSearchTitle = r.title;
      t.lyricArtist = r.artist;
    }
    if (manual) {
      t.lyricRejected =
          t.lyricRejected
              .replace("|" + r.key() + "|", "")
              .replace("|" + LyricData.key(r.text) + "|", "");
      LyricData.flag(t, "manual", true);
    }
    LyricData.flag(t, "wrong", false);
    t.invalidate();
  }

  static Result result(Track t, String raw) {
    if (t.match != null) return t.match;
    return Result.of(
        t.id.equals("cool-player-experience-morning-blue") ? "체험곡" : "로컬 가사",
        "",
        t.title,
        t.artist,
        t.album,
        t.duration / 1000d,
        raw);
  }

  static void replace(Track dest, Track from) {
    dest.lyrics = from.lyrics;
    dest.lyricUri = from.lyricUri;
    dest.syncLyrics = from.syncLyrics;
    LyricData.copyInfo(from, dest);
  }

  static void refresh(Context c, Track t) {
    MainActivity a = LyricJob.screen.get();
    if (a != null && !a.destroyed && a.library != null) {
      if (a.now && a.current() == t) a.loadLyrics(t);
      else a.pages.lyrics.changed();
    }
  }

  // Called off the UI thread. Snapshot changes must still match the live editor at commit time.
  static boolean commit(
      Context c,
      Track before,
      Track after,
      long oldOffset,
      long newOffset,
      BooleanSupplier cancelled)
      throws Exception {
    if (cancelled.getAsBoolean()) return false;
    LibraryStore store = LibraryStore.get(c);
    Library lib = store.editing();
    if (store.failure != null) throw new IOException("보관함 저장 불가");
    File file =
        new File(
            folder(c, before.id),
            System.currentTimeMillis() + "-" + UUID.randomUUID() + ".previous");
    write(
        file,
        new JSONObject()
            .put("old", before.json())
            .put("after", LyricData.signature(after))
            .put("offset", oldOffset)
            .put("newOffset", newOffset)
            .put("batch", after.lyricBatch));
    CompletableFuture<Boolean> saved = new CompletableFuture<>();
    main.post(
        () -> {
          Track live = lib.find(before.id);
          if (cancelled.getAsBoolean()
              || store.failure != null
              || !LyricData.same(live, before)
              || offset(c, live) != oldOffset) {
            saved.complete(false);
            return;
          }
          replace(live, after);
          lib.save(
              live,
              ok -> {
                if (!ok && LyricData.same(live, after)) replace(live, before);
                if (ok && newOffset != oldOffset && offset(c, live) == oldOffset)
                  settings(c).edit().putLong("offset:" + live.id, newOffset).apply();
                if (ok) refresh(c, live);
                saved.complete(ok);
              });
        });
    boolean ok = saved.get();
    if (!ok) file.delete();
    if (store.failure != null) throw new IOException("가사 저장 실패");
    return ok;
  }

  static void userSave(MainActivity a, Track before, Track after, long offset) {
    long oldOffset = offset(a, before);
    io.execute(
        () -> {
          try {
            boolean success =
                commit(a.getApplicationContext(), before, after, oldOffset, offset, () -> false);
            if (success) a.lyricTools.resolveReview(before.id);
            a.toast(success ? "가사를 저장했습니다" : "검색 중 곡이나 가사가 변경되어 저장하지 않았습니다");
          } catch (Exception e) {
            a.toast("저장 실패 · 기존 가사를 확인해 주세요");
          }
        });
  }

  static boolean undoBatch(Context c, Track t, String run, BooleanSupplier cancelled)
      throws Exception {
    if (run.isEmpty() || !t.lyricBatch.equals(run) || LyricData.locked(t)) return false;
    for (File f : history(c, t)) {
      JSONObject j = read(f);
      if (!run.equals(j.optString("batch"))
          || !j.getString("after").equals(LyricData.signature(t))
          || offset(c, t) != j.getLong("newOffset")) continue;
      Track after = t.copy();
      replace(after, Track.from(j.getJSONObject("old")));
      return commit(c, t, after, j.getLong("newOffset"), j.getLong("offset"), cancelled);
    }
    return false;
  }
}
