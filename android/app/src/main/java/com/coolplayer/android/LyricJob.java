package com.coolplayer.android;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.net.*;
import android.os.*;
import com.coolplayer.android.Library.Track;
import com.coolplayer.android.Lyrics.Result;
import java.io.*;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** A process-independent, resumable queue. Only the library's editor may commit changes. */
public final class LyricJob extends JobService {
  static final int ID = 16320, FILL = 0, UPGRADE = 1, CHECK = 2, UNDO = 3;
  static final ExecutorService work = Executors.newSingleThreadExecutor();
  static volatile WeakReference<MainActivity> screen = new WeakReference<>(null);

  static SharedPreferences prefs(Context c) {
    return c.getSharedPreferences("lyricJobs", 0);
  }

  static class Journal extends SQLiteOpenHelper {
    Journal(Context c) {
      super(c, "lyricJobs.db", null, 1);
    }

    public void onCreate(SQLiteDatabase db) {
      db.execSQL(
          "CREATE TABLE work(id TEXT PRIMARY KEY,run TEXT,op INTEGER,sig TEXT,status TEXT,note"
              + " TEXT,attempt INTEGER DEFAULT 0)");
    }

    public void onUpgrade(SQLiteDatabase d, int from, int to) {
      throw new IllegalStateException();
    }
  }

  static String status(Context c) {
    return prefs(c).getString("status", "아직 처리한 작업이 없습니다");
  }

  static int pending(SQLiteDatabase db) {
    return (int)
        android.database.DatabaseUtils.longForQuery(
            db, "SELECT count(*) FROM work WHERE status='waiting'", null);
  }

  static boolean wifi(Context c) {
    ConnectivityManager net = c.getSystemService(ConnectivityManager.class);
    NetworkCapabilities cap = net.getNetworkCapabilities(net.getActiveNetwork());
    return cap != null && cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
  }

  static void schedule(Context c) {
    SharedPreferences p = prefs(c);
    JobInfo.Builder b =
        new JobInfo.Builder(ID, new ComponentName(c, LyricJob.class))
            .setPersisted(true)
            .setMinimumLatency(0)
            .setBackoffCriteria(30000, JobInfo.BACKOFF_POLICY_LINEAR);
    if (p.getBoolean("wifi", false)) {
      if (Build.VERSION.SDK_INT >= 28)
        b.setRequiredNetwork(
            new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build());
      else b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
    }
    p.edit()
        .putBoolean("paused", false)
        .putBoolean("showProgress", true)
        .remove("done").remove("total")
        .putString("status", p.getBoolean("wifi", false) && !wifi(c) ? "Wi-Fi 대기 중" : "작업 대기 중")
        .apply();
    try {
      if (c.getSystemService(JobScheduler.class).schedule(b.build()) == JobScheduler.RESULT_SUCCESS) return;
    } catch (RuntimeException ignored) {
      // Keep pending rows so the user can retry from the progress sheet.
    }
    p.edit().putBoolean("paused", true).putString("status", "예약 실패 · 이어서 실행을 눌러 주세요").apply();
  }

  static void pause(Context c) {
    prefs(c).edit().putBoolean("paused", true).putString("status", "일시 정지 · 완료한 곡은 유지됩니다").apply();
    c.getSystemService(JobScheduler.class).cancel(ID);
    c.getSystemService(NotificationManager.class).cancel(ID);
  }

  static void cancel(Context context) {
    Context c = context.getApplicationContext();
    pause(c);
    work.execute(
        () -> {
          try (Journal h = new Journal(c)) {
            h.getWritableDatabase()
                .execSQL(
                    "UPDATE work SET status='cancelled',note='사용자가 취소' WHERE status='waiting'");
            prefs(c).edit().remove("done").remove("total").putBoolean("showProgress", false)
                .putString("status", "가사 검색을 중단했습니다. 완료한 곡은 유지됩니다.").apply();
          } catch (Exception e) {
            prefs(c).edit().putString("status", "취소 실패 · 일시 정지됨").apply();
          }
        });
  }

  static final AtomicInteger preparing = new AtomicInteger();

  static void enqueue(Context context, List<Track> tracks, int op) {
    Context c = context.getApplicationContext();
    List<Track> snapshots = new ArrayList<>();
    for (Track t : tracks) if (t != null) snapshots.add(t.copy());
    preparing.incrementAndGet();
    work.execute(
        () -> {
          try (Journal h = new Journal(c)) {
            SQLiteDatabase db = h.getWritableDatabase();
            String run = op == UNDO ? prefs(c).getString("last", "") : UUID.randomUUID().toString();
            int prior = pending(db);
            db.beginTransaction();
            try {
              for (Track t : snapshots) {
                if (op == FILL && !LyricData.missing(t)) continue;
                db.execSQL(
                    "INSERT OR REPLACE INTO work(id,run,op,sig,status,note) SELECT"
                        + " ?,?,?,?,'waiting','대기' WHERE NOT EXISTS(SELECT 1 FROM work WHERE id=?"
                        + " AND status='waiting')",
                    new Object[] {t.id, run, op, LyricData.signature(t), t.id});
              }
              db.setTransactionSuccessful();
            } finally {
              db.endTransaction();
            }
            if (pending(db) > prior) {
              if (op != UNDO) prefs(c).edit().putString("last", run).apply();
              schedule(c);
            } else if (prior == 0) prefs(c).edit().putString("status", "대상 곡이 없습니다").apply();
          } catch (Exception e) {
            prefs(c).edit().putString("status", "작업 목록 저장 실패").apply();
          } finally {
            preparing.decrementAndGet();
          }
        });
  }

  static void retry(Context context) {
    preparing.incrementAndGet();
    Context c = context.getApplicationContext();
    work.execute(
        () -> {
          try (Journal h = new Journal(c)) {
            SQLiteDatabase db = h.getWritableDatabase();
            db.execSQL(
                "UPDATE work SET status='waiting',attempt=0,note='재시도' WHERE status='failed'");
            if (pending(db) > 0) schedule(c);
            else prefs(c).edit().putString("status", "실패한 곡이 없습니다").apply();
          } catch (Exception e) {
            prefs(c).edit().putString("status", "재시도 목록을 읽지 못했습니다").apply();
          } finally {
            preparing.decrementAndGet();
          }
        });
  }

  static final class Item {
    String id, run, sig;
    int op, attempt;

    Item(Cursor row) {
      id = row.getString(0);
      run = row.getString(1);
      sig = row.getString(2);
      op = row.getInt(3);
      attempt = row.getInt(4);
    }
  }

  // Each row is tried at most once per pass. Provider cooldowns are not song failures.
  static List<Item> waiting(SQLiteDatabase db) {
    List<Item> rows = new ArrayList<>();
    try (Cursor row = db.rawQuery(
        "SELECT id,run,sig,op,attempt FROM work WHERE status='waiting' ORDER BY attempt,rowid", null)) {
      while (row.moveToNext()) rows.add(new Item(row));
    }
    return rows;
  }

  static void defer(SQLiteDatabase db, Item item, Lyrics.HttpFailure limited) {
    db.execSQL("UPDATE work SET note=? WHERE id=? AND run=? AND status='waiting'",
        new Object[] {limited.waiting(), item.id, item.run});
  }

  static Lyrics.HttpFailure cooldown(Context c, String host) {
    SharedPreferences p = prefs(c);
    String key = "cooldown:" + host;
    long until = p.getLong(key, 0);
    if (until <= System.currentTimeMillis()) return null;
    return new Lyrics.HttpFailure(p.getInt(key + ":code", 429), host, until);
  }

  static String providerStatus(Context c) {
    Lyrics.HttpFailure bugs = cooldown(c, "music.bugs.co.kr"), lrc = cooldown(c, "lrclib.net");
    if (bugs != null && lrc != null) return bugs.availableAfter() + "\n" + lrc.availableAfter();
    if (bugs != null) return bugs.availableAfter() + "\nLRCLIB 검색 가능";
    if (lrc != null) return lrc.availableAfter() + "\n벅스 검색 가능";
    return "";
  }

  static String fetch(Context c, String url, LyricsAuto.Fetcher network) throws Exception {
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    SharedPreferences p = prefs(c);
    String host = new java.net.URL(url).getHost();
    String key = "cooldown:" + host;
    Lyrics.HttpFailure restricted = cooldown(c, host);
    if (restricted != null) throw restricted;
    try {
      return network.get(url);
    } catch (Lyrics.HttpFailure e) {
      if (e.cooling())
        p.edit().putLong(key, e.until).putInt(key + ":code", e.status).apply();
      throw e;
    }
  }

  static void mark(SQLiteDatabase db, Item i, String status, String note) {
    db.execSQL(
        "UPDATE work SET status=?,note=?,attempt=attempt+1 WHERE id=? AND run=?",
        new Object[] {status, note, i.id, i.run});
  }

  static void auto(Context c, List<Track> songs) {
    if (!prefs(c).getBoolean("auto", false)) return;
    List<Track> missing = new ArrayList<>();
    for (Track t : songs) if (LyricData.missing(t) && !LyricData.protectedSong(t)) missing.add(t);
    if (!missing.isEmpty()) enqueue(c, missing, FILL);
  }

  static void notice(Context c, String text, int n, int total) {
    prefs(c).edit().putString("status", text).putInt("done", n).putInt("total", total).apply();
    NotificationManager nm = c.getSystemService(NotificationManager.class);
    if (!nm.areNotificationsEnabled()) return;
    try {
      nm.createNotificationChannel(
          new NotificationChannel("lyrics32", "가사 가져오기", NotificationManager.IMPORTANCE_LOW));
      Notification.Builder b =
          new Notification.Builder(c, "lyrics32")
              .setSmallIcon(android.R.drawable.stat_sys_download_done)
              .setContentTitle("Cool Player · 가사 관리")
              .setContentText(text)
              .setOnlyAlertOnce(true)
              .setAutoCancel(true)
              .setContentIntent(
                  PendingIntent.getActivity(
                      c,
                      ID,
                      new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                      PendingIntent.FLAG_IMMUTABLE));
      if (n < total) b.setProgress(total, n, false);
      nm.notify(ID, b.build());
    } catch (RuntimeException ignored) {
    }
  }

  AtomicBoolean current;

  @Override
  public boolean onStartJob(JobParameters p) {
    AtomicBoolean stop = current = new AtomicBoolean();
    work.execute(
        () -> {
          boolean retry = false;
          try (Journal h = new Journal(this)) {
            if (!stop.get() && !prefs(this).getBoolean("paused", false))
              retry = process(getApplicationContext(), h.getWritableDatabase(), stop);
          } catch (Exception e) {
            prefs(this).edit().putBoolean("paused", true).apply();
            notice(this, "저장공간을 확인하고 이어서 실행을 누르세요", 0, 0);
          } finally {
            if (!stop.get()) jobFinished(p, retry);
          }
        });
    return true;
  }

  @Override
  public boolean onStopJob(JobParameters p) {
    if (current != null) current.set(true);
    return !prefs(this).getBoolean("paused", false);
  }

  static boolean process(Context c, SQLiteDatabase db, AtomicBoolean stop) throws Exception {
    LibraryStore store = LibraryStore.get(c);
    store.editing();
    if (store.failure != null) throw new IOException();
    LyricsAuto.Index index = new LyricsAuto.Index(store.catalog());
    int total = pending(db), done = 0, saved = 0, reviews = 0, failures = 0;
    Lyrics.HttpFailure limited = null;
    int checked = 0, deferred = 0;
    for (Item item : waiting(db)) {
      if (stop.get() || prefs(c).getBoolean("paused", false)) return true;
      if (prefs(c).getBoolean("wifi", false) && !wifi(c)) {
        notice(c, "Wi-Fi 대기 중 · 남은 곡 " + pending(db), done, total);
        return true;
      }
      notice(c, "확인 중 " + (++checked) + " / " + total + " · 저장 " + saved + " · 검토 " + reviews
          + (deferred == 0 ? "" : " · 재시도 대기 " + deferred), done, total);
      Track t = store.catalog().find(item.id);
      if (t == null || !item.sig.equals(LyricData.signature(t)) || LyricData.protectedSong(t)) {
        mark(db, item, "skipped", "곡이 바뀌었거나 검색에서 제외된 곡입니다");
        done++;
        continue;
      }
      Track copy = t.copy();
      long offset = LyricFiles.offset(c, t);
      try {
        boolean ok;
        if (item.op == UNDO) ok = LyricFiles.undoBatch(c, copy, item.run, stop::get);
        else {
          if (item.op == FILL && !LyricData.missing(t)) {
            mark(db, item, "skipped", "가사가 이미 있습니다");
            done++;
            continue;
          }
          String raw =
              LyricsAuto.find(
                  c,
                  copy,
                  item.op != FILL,
                  url -> {
                    if (stop.get() || prefs(c).getBoolean("paused", false))
                      throw new InterruptedIOException();
                    if (prefs(c).getBoolean("wifi", false) && !wifi(c))
                      throw new IOException("Wi-Fi 대기");
                    return fetch(c, url, Lyrics::request);
                  },
                  index);
          if (stop.get()) return true;
          Result r = LyricFiles.result(copy, raw);
          LyricData.Quality q = LyricData.inspect(raw, t.duration);
          if (item.op == UPGRADE && !q.valid()) throw new IOException("싱크 가사를 찾지 못해 기존 가사를 유지했습니다");
          if (t.lyrics.equals(raw)) {
            mark(db, item, "skipped", "기존 가사와 동일");
            done++;
            continue;
          }
          boolean upgrade =
              item.op == UPGRADE
                  && !t.lyricSource.isEmpty()
                  && !LyricData.flagged(t, "manual")
                  && t.lyricUri.isEmpty()
                  && offset == 0
                  && LyricData.body(raw).equals(LyricData.body(t.lyrics))
                  && q.valid();
          if (r.review
              || item.op == CHECK
              || (!t.lyrics.trim().isEmpty() && !upgrade)
              || LyricData.flagged(t, "wrong")
              || LyricData.BAD.equals(q.type)
              || LyricData.PART.equals(q.type)) {
            LyricFiles.stage(c, t, r);
            mark(db, item, "review", "검토 · " + r.reason + " " + q.label());
            reviews++;
            done++;
            continue;
          }
          Track after = t.copy();
          LyricFiles.assign(after, r, false, item.run, r.id.isEmpty() ? t.lyricUri : "");
          ok = LyricFiles.commit(c, t, after, offset, offset, stop::get);
        }
        if (stop.get() && !ok) return true;
        if (ok) saved++;
        mark(
            db,
            item,
            ok ? "saved" : "skipped",
            ok
                ? (item.op == UNDO
                    ? "복원 완료"
                    : "저장 · " + LyricData.display(LyricData.state(store.catalog().find(item.id))))
                : "곡 정보가 바뀌어 저장하지 않았습니다");
      } catch (Exception e) {
        if (stop.get()) return true;
        if (store.failure != null) throw new IOException();
        if (prefs(c).getBoolean("paused", false)) return true;
        if (prefs(c).getBoolean("wifi", false) && !wifi(c)) {
          notice(c, "Wi-Fi 대기 중 · 남은 곡 " + pending(db), done, total);
          return true;
        }
        Throwable cause = e.getCause() instanceof Lyrics.HttpFailure ? e.getCause() : e;
        if (cause instanceof Lyrics.HttpFailure && ((Lyrics.HttpFailure) cause).cooling()) {
          limited = (Lyrics.HttpFailure) cause;
          defer(db, item, limited);
          deferred++;
          continue;
        }
        boolean transientError = cause instanceof Lyrics.HttpFailure
            ? ((Lyrics.HttpFailure) cause).status >= 500 || ((Lyrics.HttpFailure) cause).status == 408
            : e.getCause() instanceof IOException || e instanceof InterruptedIOException;
        String reason = e.getMessage();
        if (reason == null || !reason.matches("(?s)^[가-힣].*")) reason = "가사 서비스 오류";
        if (transientError && item.attempt < 2) {
          mark(db, item, "waiting", "재시도 · " + reason);
          continue;
        }
        failures++;
        mark(db, item, "failed", reason);
      }
      done++;
    }
    if (stop.get() || prefs(c).getBoolean("paused", false)) return true;
    int left = pending(db);
    if (left > 0) {
      String status = limited == null ? "연결되면 다시 검색합니다"
          : "남은 곡은 잠시 후 다시 검색합니다";
      notice(c, status + " · 남은 곡 " + left, done, total);
      return true;
    }
    notice(
          c,
          "완료 "
              + done
              + "곡 · 저장 "
              + saved
              + " · 검토 "
              + reviews
              + " · 실패 "
              + failures
              + " · 제외 "
              + (done - saved - reviews - failures),
          done,
          done);
    return false;
  }
}
