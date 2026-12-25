package com.coolplayer.android;

import com.coolplayer.android.Library.Track;
import com.coolplayer.android.Lyrics.Result;
import com.coolplayer.android.LyricsAuto.Fetcher;
import java.io.*;
import java.util.*;
import org.json.*;

/** A resolver instance belongs to one search. A fallback must not outrank timed lyrics. */
final class LyricResolver {
  final Track song;
  final Fetcher fetch;
  final Set<String> tried = new HashSet<>();
  final Set<String> queries = new LinkedHashSet<>();
  Result plain, review;
  Exception error;
  Lyrics.HttpFailure limited;
  final Set<String> unavailable = new HashSet<>();
  int count, rejected;

  LyricResolver(Track t, Fetcher f) {
    song = t;
    fetch = f;
  }

  static String resolve(Track t, Fetcher f) throws Exception {
    t.match = null;
    LyricResolver r = new LyricResolver(t, f);
    Result best = r.find();
    t.match = best;
    return best.text;
  }

  static Result from(JSONObject j) {
    return Result.of(
        "LRCLIB",
        j.optString("id"),
        j.optString("trackName"),
        j.optString("artistName"),
        j.optString("albumName"),
        j.optDouble("duration", 0),
        LyricsAuto.raw(j));
  }

  boolean consider(Result r) {
    if (r == null
        || r.text.trim().isEmpty()
        || r.text.equals("null")
        || LyricData.rejected(song, r.key())
        || LyricData.rejected(song, LyricData.key(r.text))) return false;
    LyricData.Quality q = LyricData.inspect(r.text, song.duration);
    if (!LyricsAuto.usable(r.text, song)
        || r.text.trim().length() < 40
        || q.type.equals(LyricData.BAD)
        || q.type.equals(LyricData.PART)) {
      r.review = true;
      r.reason = q.reason.isEmpty() ? "언어·길이 또는 시간 확인 필요" : q.reason;
    }
    if (r.review) {
      if (review == null) review = r;
      return false;
    }
    if (q.valid()) return true;
    if (plain == null) plain = r;
    return false;
  }

  /** One request answers most songs. Searching by words is only for what this misses. */
  Result exact(String title, String artist) throws Exception {
    if (unavailable.contains("lrclib.net") || song.duration <= 0) return null;
    try {
      String raw = fetch.get("https://lrclib.net/api/get?track_name=" + Lyrics.enc(title) + "&artist_name="
          + Lyrics.enc(artist) + "&duration=" + Math.round(song.duration / 1000d));
      if (!raw.trim().startsWith("{")) return null;
      JSONObject j = new JSONObject(raw);
      String id = j.optString("id");
      if (!id.matches("[0-9]+") || LyricData.rejected(song, "LRCLIB:" + id)
          || !plausible(j) || !LyricsAuto.matches(j, song)) return null;
      count++;
      tried.add(id);
      Result r = from(j);
      return consider(r) ? r : null;
    } catch (Exception e) {
      failure(e);
      return null;
    }
  }

  static boolean timed(JSONObject j) {
    return j.optBoolean("hasSyncedLyrics", !j.optString("syncedLyrics", "").isEmpty());
  }

  boolean plausible(JSONObject j) {
    return LyricsAuto.artistMatches(song, j.optString("artistName"))
        && !j.optBoolean("instrumental")
        && !LyricData.differentVersion(song, j.optString("trackName"), j.optString("albumName"))
        && song.duration > 0
        && Math.abs(j.optDouble("duration", -10) - song.duration / 1000d) <= 2.5;
  }

  Result details(String id, boolean allowNear) throws Exception {
    if (!id.matches("[0-9]+") || !tried.add(id) || LyricData.rejected(song, "LRCLIB:" + id))
      return null;
    JSONObject full = new JSONObject(fetch.get("https://lrclib.net/api/get/" + id));
    if (!id.equals(full.optString("id")) || !plausible(full)) return null;
    Result r = from(full);
    if (!LyricsAuto.matches(full, song)) {
      if (!allowNear) return null;
      r.review = true;
      r.reason = "제목 추정 · 가수 및 길이 일치";
    }
    return consider(r) ? r : null;
  }

  void failure(Exception e) throws Exception {
    if (e instanceof InterruptedException || Thread.currentThread().isInterrupted())
      throw new InterruptedIOException();
    if (e instanceof Lyrics.HttpFailure) {
      Lyrics.HttpFailure http = (Lyrics.HttpFailure) e;
      if (http.cooling()) {
        unavailable.add(http.host);
        if (limited == null || limited.until < http.until) limited = http;
        return;
      }
      if (http.status == 404) return;
    }
    error = e;
  }

  Result search(String title, String artist, boolean approximate) throws Exception {
    if (unavailable.contains("lrclib.net")) return null;
    if (queries.size() >= 8 || tried.size() >= 5 || !queries.add(title + "\n" + artist))
      return null;
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    ArrayList<JSONObject> ranked = new ArrayList<>();
    try {
      JSONArray data = LyricsAuto.search(title, artist, fetch);
      count += data.length();
      for (int i = 0; i < data.length(); i++) {
        JSONObject j = data.getJSONObject(i);
        if (!plausible(j)) {
          rejected++;
          continue;
        }
        boolean match = LyricsAuto.matches(j, song);
        if (match
            || LyricData.near(song.title, j.optString("trackName"))
            || (approximate
                && LyricData.norm(song.album).length() > 1
                && LyricData.norm(song.album).equals(LyricData.norm(j.optString("albumName")))))
          ranked.add(j);
        else rejected++;
      }
    } catch (Exception e) {
      failure(e);
      return null;
    }
    ranked.sort(
        Comparator.<JSONObject>comparingInt(j -> LyricsAuto.matches(j, song) ? 0 : 1)
            .thenComparingInt(j -> timed(j) ? 0 : 1)
            .thenComparingInt(
                j ->
                    LyricData.norm(song.album).equals(LyricData.norm(j.optString("albumName")))
                        ? 0
                        : 1)
            .thenComparingDouble(j -> Math.abs(j.optDouble("duration") - song.duration / 1000d)));
    for (JSONObject j : ranked) {
      if (tried.size() >= 5 || unavailable.contains("lrclib.net")) break;
      try {
        Result r = details(j.optString("id"), true);
        if (r != null) return r;
      } catch (Exception e) {
        failure(e);
      }
    }
    return null;
  }

  Result bugs(String id, double seconds, boolean trusted) throws Exception {
    if (unavailable.contains("music.bugs.co.kr")) return null;
    if (!id.matches("\\d+") || LyricData.rejected(song, "Bugs:" + id)) return null;
    try {
      Result r =
          Result.of(
              "Bugs",
              id,
              song.title,
              song.artist,
              song.album,
              seconds,
              LyricsAuto.bugsLyrics(id, fetch));
      if (!trusted) {
        r.review = true;
        r.reason = "저장한 벅스 연결 확인";
      }
      return consider(r) ? r : null;
    } catch (Exception e) {
      failure(e);
      return null;
    }
  }

  /** Messages with a count stay Korean where they are thrown; this words them for the screen. */
  static String shown(java.util.function.UnaryOperator<String> words, String message) {
    String[] counted = {"가사 서비스 연결 실패 · 후보 %d개", "비슷한 곡 %d개 가운데 같은 곡이 없습니다"};
    for (String form : counted) {
      java.util.regex.Matcher m = java.util.regex.Pattern
          .compile(java.util.regex.Pattern.quote(form).replace("%d", "\\E(\\d+)\\Q")).matcher(message);
      if (m.matches()) return String.format(words.apply(form), Integer.parseInt(m.group(1)));
    }
    return message;
  }

  Result find() throws Exception {
    if (LyricData.instrumental(song)) throw new IOException("연주곡으로 분류됨");
    if (song.lyricSource.startsWith("LRCLIB:"))
      try {
        Result saved = details(song.lyricSource.substring(7), false);
        if (saved != null) return saved;
      } catch (Exception e) {
        failure(e);
      }
    for (String[] hint : LyricsCatalog.BUGS) {
      double d = Double.parseDouble(hint[3]);
      if (LyricsAuto.artistMatches(song, hint[0])
          && LyricsAuto.sameTitle(song.title, hint[1], song.artist)
          && Math.abs(song.duration / 1000d - d) <= 2.5) {
        Result r = bugs(hint[2], d, true);
        if (r != null) return r;
      }
    }
    if (!unavailable.contains("music.bugs.co.kr") && song.lyricSource.startsWith("Bugs:")) {
      String id = song.lyricSource.substring(5);
      if (id.matches("[0-9]+"))
        try {
          double d = LyricsAuto.bugsDuration(id, fetch);
          if (d > 0 && Math.abs(song.duration / 1000d - d) <= 2.5) {
            Result saved = bugs(id, d, true);
            if (saved != null) return saved;
          }
        } catch (Exception e) {
          failure(e);
        }
    }
    LinkedHashSet<String> artists = new LinkedHashSet<>(LyricsAuto.artists(song.artist));
    if (!song.alias.isEmpty()) artists.addAll(LyricsAuto.artists(song.alias));
    if (artists.isEmpty()) throw new IOException("가수 정보 없음 · 곡명으로만 검색해 주세요");
    LinkedHashSet<String> names = new LinkedHashSet<>(LyricsAuto.titles(song.title, song.artist));
    if (!song.alias.isEmpty()) names.addAll(LyricsAuto.titles(song.title, song.alias));
    if (!song.lyricSearchTitle.isEmpty()) names.add(song.lyricSearchTitle);
    if (!names.isEmpty()) {
      Result r = exact(names.iterator().next(), artists.iterator().next());
      if (r != null) return r;
    }
    for (String title : names)
      for (String artist : artists) {
        Result r = search(title, artist, false);
        if (r != null) return r;
      }
    if (plain == null && review == null) {
      // Unverified edits stay in the review list. Do not change tags or assume a recording.
      String a = artists.iterator().next();
      Result fallback = null;
      if (LyricData.norm(song.title).equals("risout") && LyricsAuto.sameArtist(a, "米津玄師"))
        fallback = search("IRIS OUT", a, true);
      if (fallback != null) return fallback;
      if (review == null && song.title.length() > 4) {
        String[] words = song.title.split("\\s+");
        String longest = "";
        for (String w : words) if (w.length() > longest.length()) longest = w;
        if (longest.length() >= 3 && !longest.equals(song.title))
          fallback = search(longest, a, true);
        if (fallback != null) return fallback;
        if (review == null && song.title.codePointCount(0, song.title.length()) >= 5)
          fallback =
              search(
                  song.title.substring(song.title.offsetByCodePoints(song.title.length(), -4)),
                  a,
                  true);
      }
      if (review == null && !song.album.isEmpty() && !song.album.equals("앨범 없음")) {
        if (fallback == null) fallback = search("", a, true);
      }
      if (fallback != null) return fallback;
    }
    if (!unavailable.contains("music.bugs.co.kr")) {
      try {
        String text = LyricsAuto.searchBugs(song, fetch);
        if (text != null && consider(song.match)) return song.match;
      } catch (Exception e) {
        failure(e);
      }
    }
    // A valid timed match wins immediately. Never settle for incomplete timing
    // solely because the other provider asked us to wait.
    if (limited != null) {
      // Keep partial results local to this query. Never attach a song to the shared host cooldown.
      Result candidate = plain != null ? plain : review;
      if (candidate != null)
        throw new Lyrics.HttpFailure(limited.status, limited.host, limited.until, candidate);
      throw limited;
    }
    if (plain != null) return plain;
    if (review != null) return review;
    if (error instanceof IOException)
      throw new IOException("가사 서비스 연결 실패 · 후보 " + count + "개", error);
    if (error != null) throw new IOException("가사 서비스 응답 오류", new IOException(error));
    throw new IOException(count == 0 ? "맞는 가사가 없습니다" : "비슷한 곡 " + count + "개 가운데 같은 곡이 없습니다");
  }
}
