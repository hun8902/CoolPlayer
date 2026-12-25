package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.Context;
import android.database.sqlite.*;
import android.os.Bundle;
import com.coolplayer.android.Library.Track;
import com.coolplayer.android.Lyrics.Result;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.*;

public final class LyricManagerRegression extends Instrumentation {
  int n;

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    start();
  }

  void check(boolean ok, String what) {
    if (!ok) throw new AssertionError(what);
    n++;
  }

  Track song(String title, String artist, long duration) {
    Track t = new Track();
    t.id = UUID.randomUUID().toString();
    t.title = title;
    t.artist = artist;
    t.album = "Album";
    t.uri = "file:///unavailable";
    t.duration = duration;
    return t;
  }

  /** What a search already answered is not asked again until the song changes or time passes. */
  void settledAnswers(Context c, SQLiteDatabase db, String sql, Track song) {
    db.execSQL("DELETE FROM work");
    List<Track> one = Collections.singletonList(song);
    long now = System.currentTimeMillis();
    db.execSQL(sql, new Object[] {song.id, "a", LyricJob.FILL, LyricData.signature(song)});
    LyricJob.mark(db, LyricJob.waiting(db).get(0), "none", "맞는 가사가 없습니다");
    check("none".equals(LyricJob.settled(db, one, LyricJob.FILL, now).get(song.id)), "no match remembered");
    check(LyricJob.settled(db, one, LyricJob.UPGRADE, now).isEmpty(), "a different question is still open");
    check(LyricJob.settled(db, one, LyricJob.FILL, now + LyricJob.QUIET + 60000).isEmpty(), "asked again after a month");
    Track renamed = song.copy();
    renamed.title = "Corrected title";
    check(LyricJob.settled(db, Collections.singletonList(renamed), LyricJob.FILL, now).isEmpty(), "edited tags reopen the search");
    db.execSQL(sql, new Object[] {song.id, "a", LyricJob.FILL, LyricData.signature(song)});
    LyricJob.mark(db, LyricJob.waiting(db).get(0), "review", "검토");
    check("review".equals(LyricJob.settled(db, one, LyricJob.FILL, now + 10 * LyricJob.QUIET).get(song.id)),
        "a find waiting for a decision is never searched again");
    db.execSQL(sql, new Object[] {song.id, "a", LyricJob.FILL, LyricData.signature(song)});
    LyricJob.mark(db, LyricJob.waiting(db).get(0), "failed", "연결 실패");
    check(LyricJob.settled(db, one, LyricJob.FILL, now).isEmpty(), "a broken connection is not an answer");
    db.execSQL("DELETE FROM work");
  }

  void resting(Context c, SQLiteDatabase db, String sql, Track song) throws Exception {
    android.content.SharedPreferences p = LyricJob.prefs(c);
    long until = System.currentTimeMillis() + 300000;
    boolean wifi = p.getBoolean("wifi", false);
    p.edit().putBoolean("wifi", false).putBoolean("paused", false).putLong("cooldown:lrclib.net", until)
        .putLong("cooldown:music.bugs.co.kr", until + 60000).apply();
    try {
      db.execSQL(sql, new Object[] {song.id, "rest", LyricJob.FILL, LyricData.signature(song)});
      check(LyricJob.process(c, db, new java.util.concurrent.atomic.AtomicBoolean(false)), "batch waits");
      LyricJob.Item row = LyricJob.waiting(db).get(0);
      check(row.limited == 0 && row.attempt == 0 && row.retryAt == until, "waiting costs the song nothing");
    } finally {
      p.edit().putBoolean("wifi", wifi).remove("cooldown:lrclib.net").remove("cooldown:music.bugs.co.kr").apply();
      db.execSQL("DELETE FROM work");
    }
  }

  void fewerRequests(Context c) throws Exception {
    JSONObject match = new JSONObject().put("trackName", "Quiet Harbor").put("artistName", "Singer").put("id", "77")
        .put("duration", 160).put("syncedLyrics", JP);
    List<String> asked = new ArrayList<>();
    LyricsAuto.Fetcher service = url -> {
      asked.add(url);
      if (url.contains("/api/get?")) return match.toString();
      throw new AssertionError("needless request " + url);
    };
    Track song = song("Quiet Harbor", "Singer", 160000);
    check(JP.equals(LyricResolver.resolve(song, service)) && asked.size() == 1, "one request finds a well tagged song");
    asked.clear();
    LyricsAuto.Fetcher silent = url -> {
      asked.add(url);
      if (url.contains("/api/get?")) throw new Lyrics.HttpFailure(404, "lrclib.net", 0);
      return url.contains("lrclib") ? "[]" : "";
    };
    try {
      LyricResolver.resolve(song("A Longer Unknown Title", "Singer", 160000), silent);
      throw new AssertionError("must not invent lyrics");
    } catch (java.io.IOException none) {
      check(none.getClass() == java.io.IOException.class && none.getCause() == null
          && none.getMessage().startsWith("맞는 가사"), "no match is a final answer");
    }
    check(asked.size() <= 10, "a miss stays within ten requests: " + asked.size());

    // The same recording on a compilation is answered by the copy that already has lyrics.
    Library shelf = Library.empty(c);
    Track single = song("Quiet Harbor", "Singer", 160000), best = song("Quiet Harbor", "Singer", 160400);
    best.album = "Best Of";
    single.lyrics = JP;
    single.lyricSource = "LRCLIB:77";
    shelf.append(single);
    shelf.append(best);
    LyricsAuto.Fetcher offline = url -> { throw new AssertionError("unexpected network " + url); };
    check(JP.equals(LyricsAuto.find(c, best, false, offline, new LyricsAuto.Index(shelf)))
        && best.match != null && best.match.key().equals("LRCLIB:77"), "same song on two albums is fetched once");
    Track live = song("Quiet Harbor (Live)", "Singer", 160000), longer = song("Quiet Harbor", "Singer", 163000);
    check(LyricsAuto.twin(live, new LyricsAuto.Index(shelf)) == null
        && LyricsAuto.twin(longer, new LyricsAuto.Index(shelf)) == null, "other versions are not copied");
    check(LyricsAuto.recording(single).equals(LyricsAuto.recording(best))
        && !LyricsAuto.recording(single).equals(LyricsAuto.recording(live)), "misses are shared per recording");
    best.lyrics = "시간 표시가 없는 기존 가사입니다.";
    best.match = null;
    check(JP.equals(LyricsAuto.find(c, best, true, offline, new LyricsAuto.Index(shelf))), "timing is borrowed too");

    String url = "https://cache.invalid/" + UUID.randomUUID();
    int[] hits = {0};
    for (int k = 0; k < 3; k++)
      check(LyricJob.fetch(c, url, u -> { hits[0]++; return "answer"; }).equals("answer"), "answer " + k);
    check(hits[0] == 1, "an answer is kept");
    check(LyricJob.fetch(c, url, u -> { hits[0]++; return "newer"; }, 0).equals("newer") && hits[0] == 2, "a fresh look is possible");
    String gone = url + "/gone";
    for (int k = 0; k < 2; k++)
      try {
        LyricJob.fetch(c, gone, u -> { hits[0]++; throw new Lyrics.HttpFailure(404, "cache.invalid", 0); });
        throw new AssertionError("404 must be reported");
      } catch (Lyrics.HttpFailure e) { check(e.status == 404, "not found stays not found"); }
    check(hits[0] == 3, "not found is asked once");
    try {
      long[] waits = new long[3];
      for (int k = 0; k < 3; k++) {
        LyricJob.prefs(c).edit().putLong("cooldown:busy.invalid", k == 0 ? 0 : System.currentTimeMillis() - 1).apply();
        try {
          LyricJob.fetch(c, "https://busy.invalid/" + k, u -> {
            throw new Lyrics.HttpFailure(429, "busy.invalid", System.currentTimeMillis() + 60000);
          });
        } catch (Lyrics.HttpFailure e) { waits[k] = e.until - System.currentTimeMillis(); }
      }
      check(waits[0] < 61000 && waits[1] > 230000 && waits[2] > 950000, "pauses grow when the service keeps refusing");
    } finally {
      LyricJob.prefs(c).edit().remove("cooldown:busy.invalid").remove("cooldown:busy.invalid:code")
          .remove("cooldown:busy.invalid:strikes").apply();
    }
  }

  static final String JP = "[00:01.00]これはテスト用に作成したサンプルです。\n[00:05.00]二番目のテスト用サンプルです。";
  static final String KO = "[00:01.00]첫 번째 단위 검사를 위한 가상의 문장입니다\n[00:05.00]두 번째 단위 검사를 위한 문장입니다.";

  void tests() throws Exception {
    Track ben = song("있을 때 잘할걸", "벤", 234440);
    ben.lyrics = "시간 표시가 없는 기존 가사입니다.";
    StringBuilder timed = new StringBuilder();
    for (int j = 0; j < 37; j++) timed.append(1 + 5 * j).append("|검사용 가사 줄 ").append(j).append("＃");
    String response = new org.json.JSONObject().put("lyrics", timed.toString()).toString();
    String upgraded = LyricResolver.resolve(ben, url -> {
      if (!url.endsWith("/player/lyrics/T/2775600")) throw new java.io.IOException("unexpected source");
      return response;
    });
    check("Bugs".equals(ben.match.source) && LyricData.inspect(upgraded, ben.duration).timed == 37,
        "timed Ben catalog result");
    check(LyricData.PLAIN.equals(LyricData.inspect(ben.lyrics, ben.duration).type), "preview preserves prior text");
    Track fallback = ben.copy();
    fallback.lyricSource = "LRCLIB:123";
    long until = System.currentTimeMillis() + 60000;
    Lyrics.HttpFailure limited = new Lyrics.HttpFailure(429, "lrclib.net", until);
    int[] hits = {0};
    String alternative = LyricResolver.resolve(fallback, url -> {
      if (url.contains("lrclib.net")) { hits[0]++; throw limited; }
      return response;
    });
    check(alternative.equals(upgraded) && hits[0] == 1, "429 falls back to timed Bugs without hammering LRCLIB");
    try {
      LyricResolver.resolve(song("Test", "Artist", 160000), url -> {
        if (url.contains("lrclib.net")) return "[]";
        throw new Lyrics.HttpFailure(503, "music.bugs.co.kr", until);
      });
      throw new AssertionError("missing 503");
    } catch (Lyrics.HttpFailure offline) {
      check(offline.status == 503 && offline.waiting().contains("벅스 일시 장애"), "Bugs 503 is retained");
    }
    Lyrics.HttpFailure blockedBugs = new Lyrics.HttpFailure(429, "music.bugs.co.kr", until);
    org.json.JSONObject match = new org.json.JSONObject().put("trackName", ben.title)
        .put("artistName", ben.artist).put("id", "123").put("duration", 234.44)
        .put("syncedLyrics", upgraded);
    int[] calls = {0, 0};
    LyricsAuto.Fetcher bugsLimited = url -> {
      if (url.contains("bugs.co.kr")) { calls[0]++; throw blockedBugs; }
      calls[1]++;
      if (url.contains("/api/get/")) return match.toString();
      return new org.json.JSONArray().put(match).toString();
    };
    Track alternate = ben.copy();
    alternate.lyricSource = "";
    check(upgraded.equals(LyricResolver.resolve(alternate, bugsLimited))
        && alternate.match.source.equals("LRCLIB") && calls[0] == 1 && calls[1] >= 2,
        "Bugs 429 still searches LRCLIB and resolves timed text");
    Lyrics.Page manual = Lyrics.search(ben.title, ben.artist, 0, bugsLimited);
    check(manual.results.size() == 1 && manual.summary().contains("LRCLIB")
        && manual.summary().contains("벅스 요청 제한"), "manual partial success");
    match.remove("syncedLyrics");
    match.put("plainLyrics", "시간이 없는 가상 테스트 문장입니다. 다른 출처에서 제공한 일반 가사를 검토합니다. 기존 가사는 보존합니다.");
    try {
      LyricResolver.resolve(alternate, bugsLimited);
      throw new AssertionError("must defer automatic replacement");
    } catch (Lyrics.HttpFailure wait) {
      check(wait.candidate != null && wait.candidate.source.equals("LRCLIB")
          && blockedBugs.candidate == null && alternate.lyrics.equals(ben.lyrics),
          "plain candidate offered separately without overwriting");
    }
    Track show = song("밤을 달리다", "요아소비", 249000);
    show.album = "夜に駆ける - From THE FIRST TAKE";
    check(LyricData.query(show).title.equals(show.album), "version from album");
    check(!LyricsAuto.sameTitle(show.album, "夜に駆ける", "YOASOBI"), "edition guard");
    check(LyricsAuto.sameTitle("세븐틴", "セブンティーン", "YOASOBI"), "transcription");
    check(LyricsAuto.sameTitle("마지막 장면 (feat. 이성경)", "LAST SCENE", "싸이 (PSY)"), "featured title");
    check(!LyricsAuto.sameTitle("첫 곡 (OST)", "다른 곡 (OST)", "Artist"), "common suffix");
    check(
        LyricsAuto.usable(JP, song("ENEMY", "TWICE (트와이스)", 162000)),
        "Japanese lyrics for bilingual name");
    check(LyricsAuto.usable(JP, song("레몬", "요네즈 켄시", 240000)), "translated title script");
    check(
        LyricsAuto.usable(
            "This is a test for the English version of a song with Japanese artist metadata.",
            song("Test (English version)", "YOASOBI", 120000)),
        "English edition");
    check(LyricsAuto.sameTitle("Drowning", "Drowning (Drowning)", "WOODZ"), "duplicate title");
    Track file = LyricData.query(song("01. Artist - Blue-Green", "알 수 없는 아티스트", 122000));
    check(file.title.equals("Blue-Green") && file.artist.equals("Artist"), "filename parts");
    check(LyricData.near("RIS OUT", "IRIS OUT") && !LyricData.near("봄", "밤"), "edit distance");
    check(LyricData.inspect("hello", 3000).type.equals(LyricData.PLAIN), "plain");
    check(LyricData.inspect("[99:59.00]", 150000).type.equals(LyricData.BAD), "out of bounds");
    check(
        LyricData.inspect("[00:05]one\n[00:03]two", 9000).type.equals(LyricData.BAD),
        "out of order");
    check(LyricData.inspect("[00:05]one\n[00:05]two", 9000).type.equals(LyricData.BAD), "repeated");
    check(LyricData.inspect("[00:05]one\nsecond", 9000).type.equals(LyricData.PART), "partial");
    check(
        Lyrics.parse("[00:05]one\nsecond", true).get(0).text.contains("\nsecond"),
        "keep translation");
    check(LyricData.inspect(JP, 180000).valid(), "synced");
    Result r = Result.of("LRCLIB", "4123", "Title", "Singer", "Album", 160, JP);
    check(
        Lyrics.included(r, "Title", "")
            && !Lyrics.included(r, "Singer", "")
            && !Lyrics.included(r, "Album", ""),
        "title only");
    check(!Lyrics.included(r, "", "Title") && Lyrics.included(r, "", "Singer"), "artist only");
    Track t = song("Title", "Singer", 160000);
    LyricFiles.assign(t, r, true, "", "");
    LyricData.flag(t, "lock", true);
    Track restored = Track.from(t.json());
    check(
        t.same(restored)
            && LyricData.protectedSong(restored)
            && restored.lyricSource.equals("LRCLIB:4123"),
        "manual protection + persistent binding");
    LyricData.reject(t, LyricData.key(JP));
    check(!LyricsAuto.usable(JP, t), "rejection");
    Track old = song("Old", "Singer", 160000);
    old.lyrics = KO;
    Track next = old.copy();
    next.lyrics = "edited";
    check(!LyricData.same(old, next), "concurrent edit");
    Track test = song("Sample", "Singer", 160000);
    test.alias = "Other";
    check(LyricsAuto.artistMatches(test, "Other"), "artist alias");
    String string = "fLaC ISRC=USABC2300123";
    check(
        RecordingLookup.recording(string.getBytes(StandardCharsets.UTF_8), string.length())
            .equals("USABC2300123"),
        "ISRC");
    LyricTiming timing = new LyricTiming(180000);
    timing.index = 3600;
    Arrays.fill(timing.power, 45);
    String lrc = timing.align("one\ntwo\nthree");
    check(Lyrics.parse(lrc).size() == 3 && LyricData.inspect(lrc, 180000).valid(), "draft timing");
    Track typo = song("RIS OUT", "米津玄師", 152000);
    String found =
        LyricsAuto.remote(
            typo,
            url -> {
              JSONObject j =
                  new JSONObject()
                      .put("artistName", "米津玄師")
                      .put("id", 123)
                      .put("duration", 152)
                      .put("trackName", "IRIS OUT")
                      .put("syncedLyrics", JP);
              if (url.contains("/api/get/")) return j.toString();
              if (url.contains("/search?"))
                return url.contains("IRIS") ? new JSONArray().put(j).toString() : "[]";
              return "";
            });
    check(typo.match.review && found.equals(JP), "typo never silently applies");
    String ranked =
        LyricsAuto.remote(
            test,
            url -> {
              JSONObject j =
                  new JSONObject()
                      .put("artistName", "Singer")
                      .put("id", 123)
                      .put("duration", 160)
                      .put("trackName", "Sample")
                      .put(
                          "plainLyrics",
                          "This is sample plain text, which should not suppress a timed source.");
              if (url.contains("/api/get/")) return j.toString();
              if (url.contains("/api/v2/search?")) return new JSONArray().put(j).toString();
              if (url.contains("search/track"))
                return "<tr trackId=\"555\"><span track_title=\"Sample\""
                    + " artist_disp_nm=\"Singer\"></span></tr>";
              if (url.contains("/track/555")) return "재생 시간</th><td>2:40</td>";
              if (url.contains("/lyrics/T/555"))
                return new JSONObject().put("lyrics", KO).toString();
              return "";
            });
    check(ranked.equals(KO) && test.match.source.equals("Bugs"), "second provider upgrades plain");
    Context c = getTargetContext();
    fewerRequests(c);
    Library lib = LibraryStore.get(c).editing();
    java.io.File sidecar = java.io.File.createTempFile("lyrics", ".lrc", c.getCacheDir());
    java.nio.file.Files.write(sidecar.toPath(), JP.getBytes(StandardCharsets.UTF_8));
    Track fresh = song("Journal", "Test", 180000);
    fresh.lyricUri = android.net.Uri.fromFile(sidecar).toString();
    fresh.uri = "file:///" + fresh.id;
    runOnMainSync(
        () -> {
          lib.append(fresh);
          lib.save();
        });
    LibraryStore.writer.submit(() -> {}).get(30, TimeUnit.SECONDS);
    Track before = fresh.copy();
    Track after = before.copy();
    LyricFiles.assign(after, r, false, "qa", "");
    check(LyricFiles.commit(c, before, after, 0, 0, () -> false), "journal apply");
    check(!LyricFiles.commit(c, before, after, 0, 0, () -> false), "outdated write blocked");
    check(
        LyricFiles.undoBatch(c, after, "qa", () -> false) && fresh.lyrics.isEmpty(),
        "batch rollback");
    LyricFiles.stage(c, before, r);
    check(LyricFiles.candidate(c, before).text.equals(JP), "review saved");
    check(LyricJob.eligible(before, LyricJob.FILL) && !LyricJob.eligible(after, LyricJob.FILL),
        "default batch excludes existing lyrics");
    check(!LyricJob.eligible(after, LyricJob.LEGACY_CHECK) && LyricJob.eligible(after, LyricJob.CHECK),
        "only explicit comparison can query existing lyrics");
    Track plainText = before.copy();
    plainText.lyrics = "가사만 있는 곡";
    check(!LyricJob.eligible(plainText, LyricJob.FILL) && LyricJob.eligible(plainText, LyricJob.UPGRADE),
        "untimed lyrics require explicit sync search");
    LyricData.flag(plainText, "lock", true);
    check(!LyricJob.eligible(plainText, LyricJob.UPGRADE) && !LyricJob.eligible(plainText, LyricJob.CHECK),
        "locked lyrics skipped even in comparison");
    android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
    nm.createNotificationChannel(new android.app.NotificationChannel("lyrics32", "old", android.app.NotificationManager.IMPORTANCE_LOW));
    LyricJob.removeOldNotification(c);
    LyricJob.progress(c, "진행 중", 1, 3);
    check(nm.getNotificationChannel("lyrics32") == null
        && Arrays.stream(nm.getActiveNotifications()).noneMatch(n -> n.getId() == LyricJob.ID)
        && LyricJob.status(c).equals("진행 중"), "legacy notification removed, progress stays in the app");
    LyricTools.Audit audit = new LyricTools.Audit();
    audit.scan(Arrays.asList(old, next, before, restored));
    check(
        audit.missing.size() == 1 && audit.upgrade.size() == 1 && audit.groups.containsKey("잠금"),
        "audit groups");
    try (SQLiteDatabase db = SQLiteDatabase.create(null);
        LyricJob.Journal schema = new LyricJob.Journal(c)) {
      db.execSQL("CREATE TABLE work(id TEXT PRIMARY KEY,run TEXT,op INTEGER,sig TEXT,status TEXT,note TEXT,attempt INTEGER DEFAULT 0)");
      db.execSQL("INSERT INTO work(id,run,op,sig,status,note) VALUES('old','old',0,'sig','waiting','existing')");
      schema.onUpgrade(db, 1, 2);
      check(LyricJob.pending(db) == 1 && LyricJob.waiting(db).get(0).retryAt == 0, "old pending records migrate");
      db.execSQL("UPDATE work SET retryAt=9999999999999 WHERE id='old'");
      db.execSQL("INSERT INTO work(id,op,status) VALUES('timing',1,'waiting'),('compare',4,'waiting'),"
          + "('history',2,'saved'),('candidate',2,'review'),('failure',0,'failed'),('restore',3,'waiting')");
      schema.onUpgrade(db, 2, 3);
      check(LyricJob.pending(db) == 2
          && android.database.DatabaseUtils.longForQuery(db, "SELECT count(*) FROM work WHERE status='skipped'", null) == 2,
          "legacy replacement searches retired, missing and restore preserved");
      check(android.database.DatabaseUtils.longForQuery(db,
          "SELECT count(*) FROM work WHERE status IN ('saved','review','failed')", null) == 3,
          "journal history intact");
      schema.onUpgrade(db, 3, 4);
      check(android.database.DatabaseUtils.longForQuery(db, "SELECT count(*) FROM work WHERE at=0", null) >= 3,
          "older history gains a finish time without losing rows");
      LyricJob.prune(c, db);
      check(LyricJob.pending(db) == 0, "unavailable songs pruned even before their retry time");
      db.execSQL("DELETE FROM work");
      String sql =
          "INSERT OR REPLACE INTO work(id,run,op,sig,status,note) VALUES"
              + " (?,?,?,?,'waiting','test')";
      db.execSQL(
          sql, new Object[] {before.id, "batch", LyricJob.FILL, LyricData.signature(before)});
      java.util.concurrent.atomic.AtomicBoolean stop =
          new java.util.concurrent.atomic.AtomicBoolean(true);
      LyricJob.defer(db, LyricJob.waiting(db).get(0), limited);
      LyricJob.prune(c, db);
      check(LyricJob.waiting(db).get(0).attempt == 0, "cooldown preserves attempt budget");
      android.content.SharedPreferences preferences = LyricJob.prefs(c);
      boolean wasWifi = preferences.getBoolean("wifi", false);
      preferences.edit().putBoolean("wifi", false).putBoolean("paused", false)
          .putBoolean("showProgress", true).putString("status", "확인 중 2 / 22").apply();
      check(LyricJob.displayStatus(c, 0, 0, false).equals(LyricJob.IDLE), "no phantom progress in idle history");
      check(LyricJob.displayStatus(c, 1, 0, true).startsWith("검색 대기 중"), "scheduled is not running");
      check(LyricJob.displayStatus(c, 1, 0, false).contains("이어서"), "orphan can resume");
      check(LyricJob.displayStatus(c, 1, LyricJob.nextRun(db), true).contains("이후"), "retry shows deadline");
      LyricJob.running = true;
      check(LyricJob.displayStatus(c, 1, 0, true).equals("확인 중 2 / 22"), "live search reports progress");
      preferences.edit().putBoolean("paused", true).apply();
      check(LyricJob.displayStatus(c, 1, 0, true).startsWith("일시 정지"), "pause overrides stale activity");
      LyricJob.running = false;
      preferences.edit().putBoolean("paused", false).putBoolean("wifi", wasWifi).putBoolean("showProgress", false).apply();
      try {
        LyricJob.fetch(c, "https://test.invalid/", url -> { throw limited; });
      } catch (Lyrics.HttpFailure expected) { check(expected.status == 429, "cooldown recorded"); }
      try {
        LyricJob.fetch(c, "https://test.invalid/", url -> { throw new AssertionError("unexpected network"); });
      } catch (Lyrics.HttpFailure expected) {
        check(expected.until == until, "persisted cooldown blocks next request");
      } finally {
        LyricJob.prefs(c).edit().remove("cooldown:test.invalid").remove("cooldown:test.invalid:code").remove("cooldown:test.invalid:strikes").apply();
      }
      long at = LyricJob.nextRun(db);
      check(at >= until && at > System.currentTimeMillis() + 840000, "retry respects cooldown and minimum wait");
      check(LyricJob.waiting(db, at - 1).isEmpty() && LyricJob.waiting(db, at).size() == 1,
          "deferred rows stay out of immediate work");
      db.execSQL(sql, new Object[] {"new", "other", LyricJob.FILL, "sig"});
      check(LyricJob.waiting(db, System.currentTimeMillis()).size() == 1
          && LyricJob.waiting(db, System.currentTimeMillis()).get(0).id.equals("new"), "new work does not wake deferred songs");
      db.execSQL("DELETE FROM work WHERE id='new'");
      check(LyricJob.process(c, db, new java.util.concurrent.atomic.AtomicBoolean(false))
          && !LyricJob.running && LyricJob.pending(db) == 1 && fresh.lyrics.isEmpty(),
          "early scheduler wake must not check the song or show a banner");
      long previous = 0;
      for (int k = 1; k < LyricJob.PATIENCE; k++) {
        check(LyricJob.defer(db, LyricJob.waiting(db).get(0), limited), "a limit is not a failed match " + k);
        long wait = LyricJob.nextRun(db) - System.currentTimeMillis();
        check(wait >= previous - 1000, "each pause is at least as long");
        previous = wait;
      }
      check(!LyricJob.defer(db, LyricJob.waiting(db).get(0), limited) && LyricJob.pending(db) == 0,
          "endless cooldown leaves song for explicit retry");
      settledAnswers(c, db, sql, before);
      resting(c, db, sql, before);
      db.execSQL(sql, new Object[] {before.id, "batch", LyricJob.FILL, LyricData.signature(before)});
      LyricJob.process(c, db, stop);
      check(LyricJob.pending(db) == 1 && fresh.lyrics.isEmpty(), "interrupted queue preserved");
      stop.set(false);
      LyricJob.process(c, db, stop);
      check(
          LyricJob.pending(db) == 0 && fresh.lyrics.equals(JP) && fresh.lyricBatch.equals("batch"),
          "resume with local timed file");
      db.execSQL(sql, new Object[] {fresh.id, "old", LyricJob.LEGACY_CHECK, LyricData.signature(fresh)});
      LyricJob.process(c, db, stop);
      check(LyricJob.pending(db) == 0 && fresh.lyrics.equals(JP)
          && android.database.DatabaseUtils.longForQuery(db, "SELECT count(*) FROM work WHERE status='skipped'", null) == 1,
          "old whole-library queue skips existing lyrics without network");
      db.execSQL(sql, new Object[] {fresh.id, "old", LyricJob.LEGACY_CHECK, LyricData.signature(fresh)});
      db.execSQL("UPDATE work SET retryAt=9999999999999 WHERE status='waiting'");
      LyricJob.prune(c, db);
      check(LyricJob.pending(db) == 0 && fresh.lyrics.equals(JP), "existing lyrics remove even delayed work");
      db.execSQL(sql, new Object[] {fresh.id, "new", LyricJob.CHECK, LyricData.signature(fresh)});
      LyricJob.prune(c, db);
      check(LyricJob.pending(db) == 1, "new manual comparison remains available");
      db.execSQL(sql, new Object[] {before.id, "late", LyricJob.FILL, LyricData.signature(before)});
      LyricJob.process(c, db, stop);
      check(fresh.lyricBatch.equals("batch") && LyricJob.pending(db) == 0, "stale batch skipped");
      check(LyricJob.prefs(c).getInt("done", -1) == 1 && LyricJob.prefs(c).getInt("total", -1) == 1,
          "progress counts survive after completion");
      db.execSQL(sql, new Object[] {fresh.id, "batch", LyricJob.UNDO, LyricData.signature(fresh)});
      LyricJob.prune(c, db);
      check(LyricJob.pending(db) == 1, "valid undo survives reconciliation");
      LyricJob.process(c, db, stop);
      check(fresh.lyrics.isEmpty() && fresh.lyricUri.equals(before.lyricUri), "batch restore link");
    } finally {
      sidecar.delete();
    }
    runOnMainSync(
        () -> {
          lib.tracks.remove(fresh);
          lib.save();
        });
    LibraryStore.writer.submit(() -> {}).get(30, TimeUnit.SECONDS);
  }

  @Override
  public void onStart() {
    Bundle report = new Bundle();
    try {
      tests();
      report.putString("stream", "PASS " + n + " lyrics manager checks\n");
      finish(-1, report);
    } catch (Throwable e) {
      report.putString("stream", "FAIL " + n + " " + android.util.Log.getStackTraceString(e));
      finish(0, report);
    }
  }
}
