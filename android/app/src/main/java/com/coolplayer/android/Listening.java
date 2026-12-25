package com.coolplayer.android;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.os.SystemClock;
import androidx.media3.common.*;
import java.util.*;
import java.util.concurrent.*;

/** Durations use elapsed real playback time. Seeks and buffering never inflate history. */
final class Listening {
  static final ExecutorService io = Executors.newSingleThreadExecutor();
  static final String[] MIXES = {
    "오늘의 믹스",
    "요즘 빠진 곡",
    "오랜만에 듣는 곡",
    "끝까지 자주 들은 곡",
    "출근길 믹스",
    "드라이브 믹스",
    "지금 곡과 비슷한 음악",
    "아직 듣지 않은 곡"
  };

  private static class Store extends SQLiteOpenHelper {
    Store(Context c) {
      super(c, "listening.db", null, 1);
    }

    public void onCreate(SQLiteDatabase db) {
      db.execSQL(
          "CREATE TABLE daily(song TEXT,day INTEGER,slot INTEGER,driving INTEGER,plays"
              + " INTEGER,complete INTEGER,skips INTEGER,ms INTEGER,last INTEGER,PRIMARY"
              + " KEY(song,day,slot,driving))");
    }

    public void onUpgrade(SQLiteDatabase db, int old, int version) {}
  }

  private static Store db;

  static SQLiteDatabase database(Context c) {
    if (db == null) db = new Store(c.getApplicationContext());
    return db.getWritableDatabase();
  }

  static void write(
      Context c, String id, int plays, int ends, int skips, long ms, long now, boolean drive) {
    Calendar date = Calendar.getInstance();
    date.setTimeInMillis(now);
    int day = date.get(Calendar.YEAR) * 1000 + date.get(Calendar.DAY_OF_YEAR),
        slot = date.get(Calendar.HOUR_OF_DAY) / 3;
    Object[] key = {id, day, slot, drive ? 1 : 0};
    SQLiteDatabase d = database(c);
    d.beginTransaction();
    try {
      d.execSQL("INSERT OR IGNORE INTO daily VALUES(?,?,?,?,0,0,0,0,0)", key);
      d.execSQL(
          "UPDATE daily SET plays=plays+?,complete=complete+?,skips=skips+?,ms=ms+?,last=? WHERE"
              + " song=? AND day=? AND slot=? AND driving=?",
          new Object[] {plays, ends, skips, ms, now, id, day, slot, drive ? 1 : 0});
      d.setTransactionSuccessful();
    } finally {
      d.endTransaction();
    }
  }

  static final class Row {
    int plays, complete, skips, recent, drive, morning, slot, bpm;
    long ms, last;

    double score() {
      return Math.log1p(plays)
          + 2. * complete / Math.max(1, plays)
          - 4. * skips / Math.max(1, plays);
    }
  }

  static final class Report {
    final Map<String, Row> rows = new HashMap<>();
    final long[] hours = new long[8];
    long total, today;
    int plays, complete, skips;

    Row get(String id) {
      return rows.computeIfAbsent(id, k -> new Row());
    }

    ArrayList<Library.Track> mix(
        List<Library.Track> songs, int type, Library.Track current, long now) {
      Random rng = new Random(now / 86400000 + type * 101L);
      HashMap<String, Double> scores = new HashMap<>();
      ArrayList<Library.Track> result = new ArrayList<>();
      for (Library.Track t : songs) {
        Row r = get(t.id);
        double score = r.score() + rng.nextDouble();
        if (type != 7 && type != 8 && r.skips >= 3 && r.skips * 3 > r.plays * 2) continue;
        switch (type) {
          case 0:
            score += 3 * rng.nextDouble() + Math.log1p(r.slot) + (t.favorite ? 1 : 0);
            break;
          case 1:
            if (r.recent == 0) continue;
            score += r.recent * 3;
            break;
          case 2:
            if (r.last == 0 || now - r.last < 14L * 86400000) continue;
            score += (now - r.last) / 86400000.;
            break;
          case 3:
            if (r.complete == 0) continue;
            score += r.complete * 3;
            break;
          case 4:
            score += Math.log1p(r.morning) * 3 + (r.bpm >= 90 && r.bpm <= 130 ? 1 : 0);
            break;
          case 5:
            score += Math.log1p(r.drive) * 3 + (r.bpm >= 105 ? 2 : 0) + (t.favorite ? 1 : 0);
            break;
          case 6:
            if (current == null || t.id.equals(current.id)) continue;
            int bpm = get(current.id).bpm;
            double similar = 0;
            if (!t.artist.isEmpty()
                && !t.artist.equals("알 수 없는 아티스트")
                && current.artist.equalsIgnoreCase(t.artist)) similar += 6;
            if (!t.genre.isEmpty() && current.genre.equalsIgnoreCase(t.genre)) similar += 4;
            if (!t.album.isEmpty() && !t.album.equals("앨범 없음") && current.album.equals(t.album))
              similar += 3;
            if (bpm > 0 && r.bpm > 0) similar += Math.max(0, 3 - Math.abs(r.bpm - bpm) / 6.);
            if (similar == 0) continue;
            score += similar * 4;
            break;
          case 7:
            if (r.plays > 0) continue;
            break;
          case 8:
            if (r.ms == 0) continue;
            score = r.ms;
            break;
          default:
            break;
        }
        scores.put(t.id, score);
        result.add(t);
      }
      result.sort((a, b) -> Double.compare(scores.get(b.id), scores.get(a.id)));
      if (result.size() > 50) result.subList(50, result.size()).clear();
      return result;
    }
  }

  static Report read(Context c, List<Library.Track> songs, long now) {
    return read(c, songs, now, 0, Integer.MAX_VALUE);
  }

  static Report read(Context c, List<Library.Track> songs, long now, int from, int until) {
    Report report = new Report();
    Calendar date = Calendar.getInstance();
    date.setTimeInMillis(now);
    int today = date.get(Calendar.YEAR) * 1000 + date.get(Calendar.DAY_OF_YEAR),
        slot = date.get(Calendar.HOUR_OF_DAY) / 3;
    Map<String, String> aliases = aliases(songs);
    try (Cursor row =
        database(c)
            .rawQuery(
                "SELECT * FROM daily WHERE day BETWEEN ? AND ?",
                new String[] {"" + from, "" + until})) {
      while (row.moveToNext()) {
        Row r = report.get(aliases.getOrDefault(row.getString(0), row.getString(0)));
        int plays = row.getInt(4), h = row.getInt(2);
        long ms = row.getLong(7), last = row.getLong(8);
        report.total += ms;
        report.hours[h] += ms;
        if (row.getInt(1) == today) report.today += ms;
        report.plays += plays;
        report.complete += row.getInt(5);
        report.skips += row.getInt(6);
        r.ms += ms;
        r.plays += plays;
        r.complete += row.getInt(5);
        r.skips += row.getInt(6);
        r.last = Math.max(last, r.last);
        if (now - last < 14L * 86400000) r.recent += plays;
        if (h == 2 || h == 3) r.morning += plays;
        if (row.getInt(3) == 1) r.drive += plays;
        if (slot == h) r.slot += plays;
      }
    }
    for (Library.Track t : songs) report.get(t.id).bpm = AnalysisStore.bpm(t);
    return report;
  }

  /** Songs that were merged count for the one that is left. */
  private static Map<String, String> aliases(List<Library.Track> songs) {
    Map<String, String> aliases = new HashMap<>();
    for (Library.Track t : songs)
      for (String old : t.merged.split(",")) if (!old.isEmpty()) aliases.put(old, t.id);
    for (Library.Track t : songs) aliases.remove(t.id);
    return aliases;
  }

  static List<Stats.Entry> entries(Context c, List<Library.Track> songs) {
    Map<String, String> aliases = aliases(songs);
    List<Stats.Entry> out = new ArrayList<>();
    try (Cursor row = database(c).rawQuery("SELECT song,day,slot,plays,complete,skips,ms FROM daily", null)) {
      while (row.moveToNext())
        out.add(new Stats.Entry(aliases.getOrDefault(row.getString(0), row.getString(0)), row.getInt(1),
            row.getInt(2), row.getInt(3), row.getInt(4), row.getInt(5), row.getLong(6)));
    }
    return out;
  }

  void reset(Player p) {
    heard = unsaved = 0;
    counted = finished = false;
    started = p.isPlaying() && !id.isEmpty() ? SystemClock.elapsedRealtime() : -1;
  }

  static void clear(Context c) {
    database(c).delete("daily", null, null);
    Discovery.forget();
  }

  final Context c;
  String id = "";
  long started = -1, heard, unsaved;
  boolean counted, finished, drive;

  Listening(Context c) {
    this.c = c.getApplicationContext();
  }

  void sync(Player p, int transition, boolean driving) {
    if ("1".equals(c.getSharedPreferences("settings", 0).getString("studio.private", ""))) {
      started = -1;
      heard = unsaved = 0;
      id = "";
      counted = finished = false;
      return;
    }
    long now = SystemClock.elapsedRealtime();
    if (started >= 0) {
      long elapsed = Math.max(0, now - started);
      heard += elapsed;
      unsaved += elapsed;
    }
    started = -1;
    String next = p.getCurrentMediaItem() == null ? "" : p.getCurrentMediaItem().mediaId;
    boolean auto =
        transition == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
            || transition == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT;
    boolean switched = !id.equals(next) || auto;
    boolean end = auto || p.getPlaybackState() == Player.STATE_ENDED;
    if (!id.isEmpty() && !finished && heard > 0) {
      Library.Track t = Library.catalog(c).find(id);
      long duration = t == null ? 0 : t.duration;
      boolean complete =
          end
              && (duration <= 0
                  || heard
                      >= Math.min(
                          duration * .8,
                          duration / Math.max(1, p.getPlaybackParameters().speed) * .85));
      boolean skip =
          switched
              && !end
              && transition != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
              && heard < Math.min(30000, Math.max(5000, duration / 2));
      int add = counted ? 0 : 1;
      counted = true;
      long delta = unsaved;
      unsaved = 0;
      String key = id;
      boolean vehicle = drive;
      if (delta > 0 || complete || skip)
        io.execute(
            () -> {
              try {
                write(
                    c,
                    key,
                    add,
                    complete ? 1 : 0,
                    skip ? 1 : 0,
                    delta,
                    System.currentTimeMillis(),
                    vehicle);
              } catch (SQLiteException e) {
                android.util.Log.w("CoolPlayer", "Listening history unavailable", e);
              }
            });
      finished = end;
    }
    if (switched || finished && p.isPlaying()) {
      heard = unsaved = 0;
      counted = finished = false;
    }
    id = next;
    drive = driving;
    if (p.isPlaying() && !id.isEmpty()) started = now;
  }
}
