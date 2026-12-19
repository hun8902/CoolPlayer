package com.coolplayer.android;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.DocumentsContract.Document;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** SQLite and decoding stay off the playback looper. Album energy is weighted by duration. */
final class AnalysisStore {
  static final ExecutorService work = Executors.newSingleThreadExecutor();
  static final Map<String, Value> tracks = new ConcurrentHashMap<>(),
      albums = new ConcurrentHashMap<>();
  static SQLiteDatabase db;

  static final class Value {
    final float loud, peak;
    final int bpm;
    final String stamp;

    Value(float l, float p, int b, String s) {
      loud = l;
      peak = p;
      bpm = b;
      stamp = s;
    }
  }

  static String key(Library.Track t) {
    return t.artist.length() + ":" + t.artist + t.album;
  }

  static Value get(Library.Track t) {
    return t == null ? null : tracks.get(t.id);
  }

  static int bpm(Library.Track t) {
    Value v = get(t);
    return v == null ? 0 : v.bpm;
  }

  static Value album(Library.Track t, Value fallback) {
    return albums.getOrDefault(key(t), fallback);
  }

  static String stamp(Context c, Library.Track t) {
    Uri u = Uri.parse(t.uri);
    String prefix = t.uri + "|" + t.startMs + "|" + t.endMs + "|" + t.duration + "|";
    if ("file".equals(u.getScheme())) {
      File f = new File(u.getPath());
      return prefix + f.length() + ":" + f.lastModified();
    }
    try (Cursor row =
        c.getContentResolver()
            .query(
                u,
                new String[] {Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED},
                null,
                null,
                null)) {
      if (row != null && row.moveToFirst() && !row.isNull(1) && row.getLong(1) > 0)
        return prefix + row.getLong(0) + ":" + row.getLong(1);
    } catch (RuntimeException ignored) {
    }
    try {
      return prefix + FolderSync.hash(c, u, new AtomicBoolean());
    } catch (Exception unavailable) {
      return "";
    }
  }

  static synchronized void open(Context c) {
    if (db != null) return;
    SQLiteDatabase d = c.openOrCreateDatabase("analysis.db", 0, null);
    d.execSQL(
        "CREATE TABLE IF NOT EXISTS measures(id TEXT PRIMARY KEY,album TEXT,l REAL,p REAL,b"
            + " INTEGER,stamp TEXT,energy REAL,ms INTEGER)");
    d.execSQL("CREATE INDEX IF NOT EXISTS by_album ON measures(album)");
    SharedPreferences old = c.getSharedPreferences("analysis", 0);
    if (!old.getAll().isEmpty()) {
      Library lib = Library.catalog(c);
      if (LibraryStore.get(c).failure != null) {
        d.close();
        throw new IllegalStateException();
      }
      d.beginTransaction();
      try {
        for (Library.Track t : lib.page(0, lib.tracks.size()))
          if (old.contains("l" + t.id))
            write(
                d,
                t,
                new Value(
                    old.getFloat("l" + t.id, -120),
                    old.getFloat("p" + t.id, 0),
                    old.getInt("b" + t.id, 0),
                    ""));
        d.setTransactionSuccessful();
      } finally {
        d.endTransaction();
      }
      old.edit().clear().apply();
    }
    try (Cursor row = d.rawQuery("SELECT id,l,p,b,stamp FROM measures", null)) {
      while (row.moveToNext())
        tracks.put(
            row.getString(0),
            new Value(row.getFloat(1), row.getFloat(2), row.getInt(3), row.getString(4)));
    }
    db = d;
    refresh(null);
  }

  static void write(SQLiteDatabase d, Library.Track t, Value v) {
    long ms = Math.max(1, t.duration);
    d.execSQL(
        "INSERT OR REPLACE INTO measures VALUES(?,?,?,?,?,?,?,?)",
        new Object[] {
          t.id, key(t), v.loud, v.peak, v.bpm, v.stamp, ms * Math.pow(10, v.loud / 10.), ms
        });
  }

  static void refresh(String group) {
    if (group == null) albums.clear();
    else albums.remove(group);
    try (Cursor r =
        db.rawQuery(
            "SELECT album,sum(energy)/sum(ms),max(p) FROM measures WHERE l>=-70 "
                + (group == null ? "" : "AND album=? ")
                + "GROUP BY album",
            group == null ? null : new String[] {group})) {
      while (r.moveToNext())
        albums.put(
            r.getString(0),
            new Value((float) (10 * Math.log10(r.getDouble(1))), r.getFloat(2), 0, ""));
    }
  }

  static synchronized void put(Context c, Library.Track t, Signal s) {
    open(c);
    Value v = new Value(s.loudness, s.peakDb, s.bpm, stamp(c, t));
    write(db, t, v);
    tracks.put(t.id, v);
    refresh(key(t));
  }

  static synchronized void invalidate(Context c, Collection<String> ids) {
    open(c);
    if (ids.isEmpty()) return;
    db.beginTransaction();
    try {
      for (String id : ids) db.delete("measures", "id=?", new String[] {id});
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
    for (String id : ids) tracks.remove(id);
    refresh(null);
  }

  static void analyze(Context c, Library.Track t, AtomicBoolean stop) throws Exception {
    open(c);
    if (stop.get()) return;
    String before = stamp(c, t);
    Value v = get(t);
    if (v != null && !before.isEmpty() && before.equals(v.stamp)) return;
    if (v != null) invalidate(c, Collections.singleton(t.id));
    Signal.analyze(c, t, stop, p -> {});
    if (!before.isEmpty() && !before.equals(get(t).stamp)) {
      invalidate(c, Collections.singleton(t.id));
      throw new java.io.IOException("분석 중 파일 변경");
    }
  }

  static void notifyPlayer() {
    new android.os.Handler(android.os.Looper.getMainLooper())
        .post(
            () -> {
              PlaybackService s = PlaybackService.active();
              if (s != null && s.tools != null) s.tools.refreshSoon();
            });
  }
}
