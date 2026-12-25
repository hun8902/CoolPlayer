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
  static final int ID = 16320, FILL = 0, UPGRADE = 1, LEGACY_CHECK = 2, UNDO = 3, CHECK = 4;
  static final ExecutorService work = Executors.newSingleThreadExecutor();
  static volatile WeakReference<MainActivity> screen = new WeakReference<>(null);

  static SharedPreferences prefs(Context c) {
    return c.getSharedPreferences("lyricJobs", 0);
  }

  static class Journal extends SQLiteOpenHelper {
    Journal(Context c) {
      super(c, "lyricJobs.db", null, 5);
    }

    public void onCreate(SQLiteDatabase db) {
      db.execSQL(
          "CREATE TABLE work(id TEXT PRIMARY KEY,run TEXT,op INTEGER,sig TEXT,status TEXT,note"
              + " TEXT,attempt INTEGER DEFAULT 0,retryAt INTEGER NOT NULL DEFAULT 0,limited INTEGER NOT NULL DEFAULT 0,at INTEGER NOT NULL DEFAULT 0)");
    }

    public void onUpgrade(SQLiteDatabase d, int from, int to) {
      if (from < 2) {
        d.execSQL("ALTER TABLE work ADD COLUMN retryAt INTEGER NOT NULL DEFAULT 0");
        d.execSQL("ALTER TABLE work ADD COLUMN limited INTEGER NOT NULL DEFAULT 0");
      }
      // Pre-3.2.10 retries have no reliable expiry. Require a fresh choice for replacement
      // or timing searches. Missing-lyrics work is validated against the catalog below.
      if (from < 3 && to >= 3) {
        d.execSQL("UPDATE work SET status='skipped',note='이전 검색 종료 · 기존 가사 유지',retryAt=0"
            + " WHERE status='waiting' AND op IN (?,?)", new Object[]{UPGRADE, CHECK});
      }
      if (from < 4 && to >= 4) d.execSQL("ALTER TABLE work ADD COLUMN at INTEGER NOT NULL DEFAULT 0");
      // Songs were held back for a service that never answers apps, and misses did not know
      // the international titles yet. Both may be asked again.
      if (from < 5 && to >= 5) {
        d.execSQL("UPDATE work SET retryAt=0,limited=0,note='대기' WHERE status='waiting' AND limited>0");
        d.execSQL("UPDATE work SET at=0 WHERE status='none'");
      }
    }
  }

  /** How long a song that no service knows is left alone, unless the user asks for it again. */
  static final long QUIET = TimeUnit.DAYS.toMillis(30);

  /** What earlier searches already settled: "review" has a find waiting, "none" had no match. */
  static Map<String, String> settled(Context c, List<Track> tracks, int op) {
    if (op != FILL && op != UPGRADE || !c.getDatabasePath("lyricJobs.db").exists()) return Collections.emptyMap();
    try (Journal h = new Journal(c)) {
      return settled(h.getReadableDatabase(), tracks, op, System.currentTimeMillis());
    } catch (RuntimeException e) {
      return Collections.emptyMap();
    }
  }

  static Map<String, String> settled(SQLiteDatabase db, List<Track> tracks, int op, long now) {
    Map<String, String[]> rows = new HashMap<>();
    try (Cursor row = db.rawQuery("SELECT id,sig,status,op,at FROM work WHERE status IN ('review','none')", null)) {
      while (row.moveToNext())
        if (row.getString(2).equals("review") || row.getInt(3) == op && now - row.getLong(4) < QUIET)
          rows.put(row.getString(0), new String[] {row.getString(1), row.getString(2)});
    }
    Map<String, String> out = new HashMap<>();
    if (rows.isEmpty()) return out;
    for (Track t : tracks) {
      String[] row = rows.get(t.id);
      // An edited title, artist or file is a new question.
      if (row != null && Objects.equals(row[0], LyricData.signature(t))) out.put(t.id, row[1]);
    }
    return out;
  }

  static String status(Context c) {
    return prefs(c).getString("status", "아직 처리한 작업이 없습니다");
  }

  static int pending(SQLiteDatabase db) {
    return (int)
        android.database.DatabaseUtils.longForQuery(
            db, "SELECT count(*) FROM work WHERE status='waiting'", null);
  }

  // All queue repairs share the worker with enqueue, cancel and process. No provider calls.
  static final AtomicLong revision = new AtomicLong();

  public static final class Updated extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
      if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) return;
      PendingResult result = goAsync();
      reconcile(context, result);
    }
  }

  static void reconcile(Context context, BroadcastReceiver.PendingResult result) {
    Context c = context.getApplicationContext();
    work.execute(() -> {
      try {
        removeOldNotification(c);
        JobScheduler scheduler = c.getSystemService(JobScheduler.class);
        int left = 0;
        if (c.getDatabasePath("lyricJobs.db").exists()) {
          try (Journal journal = new Journal(c)) {
            SQLiteDatabase db = journal.getWritableDatabase();
            prune(c, db);
            left = pending(db);
          }
        }
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor edit = p.edit().putBoolean("showProgress", false)
            .remove("checking").remove("batchSize");
        if (left == 0) {
          if (scheduler.getPendingJob(ID) != null) scheduler.cancel(ID);
          if (transientStatus(status(c)))
            edit.remove("done").remove("total").putString("status", IDLE);
        } else if (!p.getBoolean("paused", false) && scheduler.getPendingJob(ID) == null) {
          // A lost reservation should be resumable, never silently restarted on launch.
          edit.putBoolean("paused", true).putString("status", "검색이 중단되었습니다. 이어서 실행을 눌러 주세요");
        }
        boolean held = p.contains(RETIRED + ":code");
        edit.remove(RETIRED).remove(RETIRED + ":code").remove(RETIRED + ":strikes").apply();
        // The reservation is still timed for that service's pause. Its songs are free to go now.
        if (held && left > 0 && !p.getBoolean("paused", false)) submit(c, 0);
      } catch (Exception e) {
        // Never cancel a reservation or discard rows if storage cannot be read.
        android.util.Log.w("LyricJob", "Could not reconcile lyric queue", e);
      } finally {
        revision.incrementAndGet();
        if (result != null) result.finish();
      }
    });
  }

  // Earlier versions held songs back under this name.
  private static final String RETIRED = "cooldown:" + Lyrics.BUGS;

  /** Bugs is left alone for some hours after it turned the app away. Nothing ever waits for it. */
  private static String pauseKey(String host) {
    return (host.equals(Lyrics.BUGS) ? "rest:" : "cooldown:") + host;
  }

  static final String IDLE = "대기 중인 가사 검색이 없습니다";

  private static final String[] SHAPES = {
    "남은 곡 %d", "확인 중 %1$d / %2$d", "저장 %d", "검토 %d", "재시도 대기 %d", "완료 %d곡", "못 찾음 %d", "제외 %d",
    "%d곡", "%d줄", "%s 이후 다시 검색합니다", "%s 이후 재시도", "%s 이후 검색 가능", "%s 요청 제한", "%s 일시 장애",
    "%1$s 응답 %2$d"
  };

  /** Statuses and notes are stored and compared as written; this is how they read on screen. */
  static String shown(Context c, String stored) {
    // Earlier versions wrote the names of the services into their notes.
    stored = stored.replaceAll("(LRCLIB|벅스|MusicBrainz|iTunes) (요청 제한|일시 장애|응답|연결 오류)", Lyrics.SERVICE + " $2");
    if (stored.isEmpty() || AppLanguage.language(c).equals("ko")) return stored;
    if (stored.contains("\n")) return shownParts(c, stored, "\n");
    String whole = AppLanguage.text(c, stored);
    if (!whole.equals(stored)) return whole;
    if (stored.contains(" · ")) return shownParts(c, stored, " · ");
    for (String shape : SHAPES) {
      String pattern = "\\Q" + shape.replaceAll("%(\\d\\$)?d", "\\\\E(\\\\d+)\\\\Q")
          .replaceAll("%(\\d\\$)?s", "\\\\E(.+?)\\\\Q") + "\\E";
      java.util.regex.Matcher m = java.util.regex.Pattern.compile(pattern).matcher(stored);
      if (!m.matches()) continue;
      Object[] values = new Object[m.groupCount()];
      for (int i = 0; i < values.length; i++) {
        String part = m.group(i + 1);
        values[i] = part.matches("\\d{1,9}") ? (Object) Integer.valueOf(part) : shown(c, part);
      }
      return String.format(Locale.getDefault(), AppLanguage.text(c, shape), values);
    }
    // A review note joins its reason and the kind of lyrics with a space.
    for (String kind : new String[] {"싱크 가사", "싱크 없음", "싱크 오류", "일부 줄에 시간 없음", "연주곡"})
      if (stored.endsWith(" " + kind))
        return (shown(c, stored.substring(0, stored.length() - kind.length() - 1)) + " " + AppLanguage.text(c, kind)).trim();
    return stored;
  }

  private static String shownParts(Context c, String stored, String between) {
    String[] parts = stored.split(between, -1);
    for (int i = 0; i < parts.length; i++) parts[i] = shown(c, parts[i]);
    return String.join(between, parts);
  }

  static boolean transientStatus(String label) {
    return label.startsWith("확인 중") || label.startsWith("검색 준비") || label.startsWith("Wi-Fi 대기")
        || label.startsWith("일시 정지") || label.contains("이후 다시 검색") || label.startsWith("검색 중")
        || label.startsWith("가사 검색 중") || label.startsWith("검색이 중단");
  }

  static String displayStatus(Context c, int waiting, long next, boolean scheduled) {
    SharedPreferences p = prefs(c);
    String last = status(c);
    if (waiting < 0) return "검색 기록을 열 수 없습니다";
    if (waiting == 0) return transientStatus(last) ? IDLE : last;
    if (p.getBoolean("paused", false)) return last.startsWith("예약 실패") || last.startsWith("저장공간")
        || last.startsWith("검색이 중단") || last.startsWith("취소 실패") ? last : "일시 정지 · 남은 곡 " + waiting;
    if (running && p.getBoolean("showProgress", false)) return last;
    if (!scheduled) return "검색이 중단되었습니다. 이어서 실행을 눌러 주세요";
    if (p.getBoolean("wifi", false) && !wifi(c)) return "Wi-Fi 대기 중 · 남은 곡 " + waiting;
    if (next > System.currentTimeMillis()) return waiting + "곡 · " + retryTime(next) + " 이후 다시 검색합니다";
    return "검색 대기 중 · 남은 곡 " + waiting;
  }

  static boolean wifi(Context c) {
    ConnectivityManager net = c.getSystemService(ConnectivityManager.class);
    NetworkCapabilities cap = net.getNetworkCapabilities(net.getActiveNetwork());
    return cap != null && cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
  }

  static void schedule(Context c) {
    SharedPreferences p = prefs(c);
    p.edit()
        .putBoolean("paused", false)
        .putBoolean("showProgress", false)
        .remove("done").remove("total")
        .putString("status", p.getBoolean("wifi", false) && !wifi(c) ? "Wi-Fi 대기 중" : "검색 준비 중")
        .apply();
    submit(c, 0);
  }

  static void submit(Context c, long delay) {
    SharedPreferences p = prefs(c);
    if (p.getBoolean("paused", false)) return;
    JobInfo.Builder b =
        new JobInfo.Builder(ID, new ComponentName(c, LyricJob.class))
            .setPersisted(true)
            .setMinimumLatency(delay)
            .setBackoffCriteria(30000, JobInfo.BACKOFF_POLICY_LINEAR);
    if (p.getBoolean("wifi", false)) {
      if (Build.VERSION.SDK_INT >= 28)
        b.setRequiredNetwork(
            new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build());
      else b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
    }
    if (delay > 0 && !p.getBoolean("wifi", false)) b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
    try {
      if (c.getSystemService(JobScheduler.class).schedule(b.build()) == JobScheduler.RESULT_SUCCESS) return;
    } catch (RuntimeException ignored) {
      // Keep pending rows so the user can retry from the progress sheet.
    }
    p.edit().putBoolean("paused", true).putString("status", "예약 실패 · 이어서 실행을 눌러 주세요").apply();
  }

  static void pause(Context c) {
    prefs(c).edit().putBoolean("showProgress", false).putBoolean("paused", true).putString("status", "일시 정지 · 완료한 곡은 유지됩니다").apply();
    c.getSystemService(JobScheduler.class).cancel(ID);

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
    enqueue(context, tracks, op, false);
  }

  static void enqueue(Context context, List<Track> tracks, int op, boolean automatic) {
    enqueue(context, tracks, op, automatic, false);
  }

  static void enqueue(Context context, List<Track> tracks, int op, boolean automatic, boolean again) {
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
            Map<String, String> settled = again || op != FILL && op != UPGRADE
                ? Collections.emptyMap() : settled(db, snapshots, op, System.currentTimeMillis());
            db.beginTransaction();
            try {
              for (Track t : snapshots) {
                if (!eligible(t, op) || settled.containsKey(t.id)) continue;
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
              if (!automatic || !prefs(c).getBoolean("paused", false) || prior == 0) schedule(c);
            } else if (prior == 0) prefs(c).edit().putString("status", settled.isEmpty() ? "검색할 곡이 없습니다"
                : "이미 검색한 곡이라 다시 요청하지 않았습니다").apply();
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
                "UPDATE work SET status='waiting',attempt=0,retryAt=0,limited=0,note='재시도' WHERE status IN ('failed','none')");
            prune(c, db);
            if (pending(db) > 0) schedule(c);
            else prefs(c).edit().putString("status", "다시 검색할 곡이 없습니다").apply();
          } catch (Exception e) {
            prefs(c).edit().putString("status", "재시도 목록을 읽지 못했습니다").apply();
          } finally {
            preparing.decrementAndGet();
          }
        });
  }

  static final class Item {
    String id, run, sig;
    int op, attempt, limited;
    long retryAt;

    Item(Cursor row) {
      id = row.getString(0);
      run = row.getString(1);
      sig = row.getString(2);
      op = row.getInt(3);
      attempt = row.getInt(4);
      retryAt = row.getLong(5);
      limited = row.getInt(6);
    }
  }

  // Each row is tried at most once per pass. Provider cooldowns are not song failures.
  static List<Item> waiting(SQLiteDatabase db) {
    return waiting(db, Long.MAX_VALUE);
  }

  static List<Item> waiting(SQLiteDatabase db, long now) {
    List<Item> rows = new ArrayList<>();
    try (Cursor row = db.rawQuery(
        "SELECT id,run,sig,op,attempt,retryAt,limited FROM work WHERE status='waiting' AND retryAt<=? ORDER BY attempt,rowid",
        new String[] {Long.toString(now)})) {
      while (row.moveToNext()) rows.add(new Item(row));
    }
    return rows;
  }

  // Include delayed rows: stale work must not survive until Wi-Fi or the next retry.
  static void prune(Context c, SQLiteDatabase db) throws IOException {
    List<Item> rows = waiting(db);
    if (rows.isEmpty()) return;
    LibraryStore store = LibraryStore.get(c);
    store.editing();
    if (store.failure != null) throw new IOException("Catalog unavailable");
    Library catalog = store.catalog();
    db.beginTransaction();
    try {
      for (Item row : rows) {
        Track track = catalog.find(row.id);
        if (row.run == null || track == null || !Objects.equals(row.sig, LyricData.signature(track))
            || !eligible(track, row.op)) {
          db.execSQL("UPDATE work SET status='skipped',note=?,retryAt=0 WHERE id IS ? AND run IS ? AND status='waiting'",
              new Object[]{track != null && !LyricData.missing(track) ? "기존 가사 유지" : "곡 변경 또는 검색 제외",
                  row.id, row.run});
        }
      }
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
  }

  static long nextRun(SQLiteDatabase db) {
    return android.database.DatabaseUtils.longForQuery(db,
        "SELECT COALESCE(MIN(retryAt),0) FROM work WHERE status='waiting'", null);
  }

  static String retryTime(long at) {
    return new java.text.SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(new Date(at));
  }

  static final int PATIENCE = 6;

  // A rate limit is not a failed match, and it says nothing about the song. Wait longer each time.
  static boolean defer(SQLiteDatabase db, Item item, Lyrics.HttpFailure limit) {
    if (item.limited >= PATIENCE) {
      mark(db, item, "failed", limit.getMessage() + " · 나중에 다시 검색해 주세요");
      return false;
    }
    long at = Math.max(limit.until,
        System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(1L << Math.min(4, item.limited)));
    db.execSQL("UPDATE work SET note=?,retryAt=?,limited=limited+1 WHERE id IS ? AND run IS ? AND status='waiting'",
        new Object[] {limit.getMessage() + " · " + retryTime(at) + " 이후 재시도", at, item.id, item.run});
    return true;
  }

  /** While the service rests, nothing is asked and no song is charged for it. */
  static long resting(Context c) {
    Lyrics.HttpFailure pause = cooldown(c, "lrclib.net");
    if (pause == null) return 0;
    // As long as another one answers, songs go on.
    Lyrics.HttpFailure other = cooldown(c, Lyrics.NETEASE);
    return other == null ? 0 : Math.min(pause.until, other.until);
  }

  static void hold(SQLiteDatabase db, long until) {
    db.execSQL("UPDATE work SET retryAt=? WHERE status='waiting' AND op<>? AND retryAt<?",
        new Object[] {until, UNDO, until});
  }

  static Lyrics.HttpFailure cooldown(Context c, String host) {
    SharedPreferences p = prefs(c);
    String key = pauseKey(host);
    long until = p.getLong(key, 0);
    if (until <= System.currentTimeMillis()) return null;
    return new Lyrics.HttpFailure(p.getInt(key + ":code", 429), host, until);
  }

  static String providerStatus(Context c) {
    Lyrics.HttpFailure pause = cooldown(c, "lrclib.net");
    return pause == null ? "" : pause.availableAfter();
  }

  static String fetch(Context c, String url, LyricsAuto.Fetcher network) throws Exception {
    return fetch(c, url, network, LyricCache.FOUND);
  }

  static String fetch(Context c, String url, LyricsAuto.Fetcher network, long maxAge) throws Exception {
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    SharedPreferences p = prefs(c);
    String host = new java.net.URL(url).getHost();
    String known = LyricCache.get(c, url, maxAge);
    if (known != null) {
      if (known.isEmpty()) throw new Lyrics.HttpFailure(404, host, 0);
      return known;
    }
    String key = pauseKey(host);
    Lyrics.HttpFailure restricted = cooldown(c, host);
    if (restricted != null) throw restricted;
    try {
      String answer = network.get(url);
      LyricCache.put(c, url, answer);
      return answer;
    } catch (Lyrics.HttpFailure e) {
      if (e.status == 404) LyricCache.put(c, url, "");
      if (!e.cooling()) throw e;
      long now = System.currentTimeMillis();
      // Being turned away again soon after a pause means the pause was too short.
      int strikes = now - p.getLong(key, 0) < TimeUnit.HOURS.toMillis(1) ? p.getInt(key + ":strikes", 0) + 1 : 1;
      long wait = host.equals(Lyrics.BUGS) ? TimeUnit.HOURS.toMillis(3) : strikes == 1 ? 0 : TimeUnit.MINUTES.toMillis(Math.min(60, 1L << 2 * (strikes - 1)));
      Lyrics.HttpFailure pause = new Lyrics.HttpFailure(e.status, host, Math.max(e.until, now + wait), e.candidate);
      p.edit().putLong(key, pause.until).putInt(key + ":code", e.status).putInt(key + ":strikes", strikes).apply();
      throw pause;
    }
  }

  static void mark(SQLiteDatabase db, Item i, String status, String note) {
    long at = "waiting".equals(status)
        ? System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(i.attempt == 0 ? 2 : 10) : 0;
    db.execSQL(
        "UPDATE work SET status=?,note=?,attempt=attempt+1,retryAt=?,at=? WHERE id IS ? AND run IS ?",
        new Object[] {status, note, at, System.currentTimeMillis(), i.id, i.run});
  }

  static void auto(Context c, List<Track> songs) {
    if (!prefs(c).getBoolean("auto", false)) return;
    List<Track> missing = new ArrayList<>();
    for (Track t : songs) if (LyricData.missing(t) && !LyricData.protectedSong(t)) missing.add(t);
    if (!missing.isEmpty()) enqueue(c, missing, FILL, true);
  }

  static void removeOldNotification(Context c) {
    NotificationManager nm = c.getSystemService(NotificationManager.class);
    if (nm != null && nm.getNotificationChannel("lyrics32") != null) {
      nm.cancel(ID);
      nm.deleteNotificationChannel("lyrics32");
    }
  }

  static void progress(Context c, String text, int n, int total) {
    prefs(c).edit().putString("status", text).putInt("done", n).putInt("total", total).apply();
  }

  // Version 1 queued the whole library for comparison by default. Pending comparisons from
  // that version may still review missing lyrics, but must not re-query songs with lyrics.
  static boolean eligible(Track t, int op) {
    if (t == null || LyricData.protectedSong(t)) return false;
    if (op == FILL || op == LEGACY_CHECK) return LyricData.missing(t);
    if (op == UPGRADE) return !LyricData.missing(t) && !LyricData.inspect(t.lyrics, t.duration).valid();
    return op == CHECK || op == UNDO;
  }

  // Only in-process work can show a live banner. Stored progress survives for the history page.
  static volatile boolean running;
  volatile AtomicBoolean current;

  @Override
  public boolean onStartJob(JobParameters p) {
    AtomicBoolean stop = current = new AtomicBoolean();
    work.execute(
        () -> {
          boolean retry = false;
          long next = 0;
          try (Journal h = new Journal(this)) {
            if (!stop.get() && !prefs(this).getBoolean("paused", false)) {
              SQLiteDatabase db = h.getWritableDatabase();
              prune(this, db);
              retry = process(getApplicationContext(), db, stop);
              if (retry) next = nextRun(db);
            }
          } catch (Exception e) {
            prefs(this).edit().putBoolean("paused", true).apply();
            progress(this, "저장공간을 확인하고 이어서 실행을 누르세요", 0, 0);
          } finally {
            running = false;
            revision.incrementAndGet();
            prefs(this).edit().putBoolean("showProgress", false).apply();
            if (!stop.get()) {
              boolean delayed = retry && next > 0;
              jobFinished(p, retry && !delayed);
              if (delayed) submit(this, Math.max(0, next - System.currentTimeMillis()));
            }
          }
        });
    return true;
  }

  @Override
  public boolean onStopJob(JobParameters p) {
    if (current != null) current.set(true);
    running = false;
    revision.incrementAndGet();
    prefs(this).edit().putBoolean("showProgress", false).apply();
    return !prefs(this).getBoolean("paused", false);
  }

  static void waitingNotice(Context c, SQLiteDatabase db, int left, int done, int total) {
    running = false;
    prefs(c).edit().putBoolean("showProgress", false).apply();
    String status = displayStatus(c, left, nextRun(db), true);
    if (!status.equals(status(c))) progress(c, status, done, total);
  }

  static boolean process(Context c, SQLiteDatabase db, AtomicBoolean stop) throws Exception {
    if (stop.get() || prefs(c).getBoolean("paused", false)) return true;
    List<Item> due = waiting(db, System.currentTimeMillis());
    if (due.isEmpty()) {
      int left = pending(db);
      if (left > 0) waitingNotice(c, db, left, 0, left);
      else if (transientStatus(status(c))) progress(c, IDLE, 0, 0);
      return left > 0;
    }
    LibraryStore store = LibraryStore.get(c);
    store.editing();
    if (store.failure != null) throw new IOException();
    LyricsAuto.Index index = new LyricsAuto.Index(store.catalog());
    int total = pending(db), done = 0, saved = 0, reviews = 0, failures = 0;
    int checked = 0, deferred = total - due.size();
    Map<String, String> missed = new HashMap<>();
    for (Item item : due) {
      if (stop.get() || prefs(c).getBoolean("paused", false)) return true;
      if (prefs(c).getBoolean("wifi", false) && !wifi(c)) {
        progress(c, "Wi-Fi 대기 중 · 남은 곡 " + pending(db), done, total);
        return true;
      }
      Track t = store.catalog().find(item.id);
      if (t == null || !Objects.equals(item.sig, LyricData.signature(t)) || LyricData.protectedSong(t)) {
        mark(db, item, "skipped", "곡이 바뀌었거나 검색에서 제외된 곡입니다");
        done++;
        continue;
      }
      if (!eligible(t, item.op)) {
        mark(db, item, "skipped", "기존 가사 유지");
        done++;
        continue;
      }
      if (item.op != UNDO && resting(c) > 0) {
        hold(db, resting(c));
        waitingNotice(c, db, pending(db), done, total);
        return true;
      }
      String recording = item.op + LyricsAuto.recording(t);
      if (item.op != UNDO && item.op != CHECK && missed.containsKey(recording)) {
        mark(db, item, "none", missed.get(recording));
        failures++;
        done++;
        continue;
      }
      running = true;
      checked++;
      prefs(c).edit().putBoolean("showProgress", true).putInt("checking", checked)
          .putInt("batchSize", due.size()).apply();
      progress(c, "확인 중 " + checked + " / " + due.size() + " · 저장 " + saved + " · 검토 " + reviews
          + (deferred == 0 ? "" : " · 재시도 대기 " + deferred), done, total);
      Track copy = t.copy();
      long offset = LyricFiles.offset(c, t);
      try {
        boolean ok;
        if (item.op == UNDO) ok = LyricFiles.undoBatch(c, copy, item.run, stop::get);
        else {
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
              || item.op == CHECK || item.op == LEGACY_CHECK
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
        if (ok) {
          saved++;
          if (item.op != UNDO) index.add(store.catalog().find(item.id));
        }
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
          progress(c, "Wi-Fi 대기 중 · 남은 곡 " + pending(db), done, total);
          return true;
        }
        Throwable cause = e.getCause() instanceof Lyrics.HttpFailure ? e.getCause() : e;
        if (cause instanceof Lyrics.HttpFailure && ((Lyrics.HttpFailure) cause).cooling()) {
          if (defer(db, item, (Lyrics.HttpFailure) cause)) deferred++;
          else { failures++; done++; }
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
        boolean unknown = !transientError && e.getClass() == IOException.class && e.getCause() == null
            && reason.equals(e.getMessage());
        if (unknown) missed.put(recording, reason);
        mark(db, item, unknown ? "none" : "failed", reason);
      }
      done++;
    }
    if (stop.get() || prefs(c).getBoolean("paused", false)) return true;
    int left = pending(db);
    if (left > 0) {
      waitingNotice(c, db, left, done, total);
      return true;
    }
    running = false;
    prefs(c).edit().putBoolean("showProgress", false).apply();
    progress(
          c,
          "완료 "
              + done
              + "곡 · 저장 "
              + saved
              + " · 검토 "
              + reviews
              + " · 못 찾음 "
              + failures
              + " · 제외 "
              + (done - saved - reviews - failures),
          done,
          done);
    return false;
  }
}
