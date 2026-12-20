package com.coolplayer.android;

import android.text.Html;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;
import java.util.concurrent.TimeUnit;
import org.json.*;

final class Lyrics {
  static class Line {
    long time;
    String text;

    Line(long t, String s) {
      time = t;
      text = s;
    }
  }

  static class Result {
    String id = "", title = "", artist = "", album = "", source = "", text = "", reason = "";
    double seconds;
    boolean review;

    String key() {
      return source + ":" + id;
    }

    String detail() {
      return source
          + (seconds > 0 ? " · " + Library.time((long) (seconds * 1000)) : "")
          + (text.isEmpty()
              ? ""
              : " · " + LyricData.inspect(text, (long) (seconds * 1000)).label());
    }

    static Result of(
        String source,
        String id,
        String title,
        String artist,
        String album,
        double seconds,
        String raw) {
      Result r = new Result();
      r.source = source;
      r.id = id;
      r.title = title;
      r.artist = artist;
      r.album = album;
      r.seconds = seconds;
      r.text = raw;
      return r;
    }

    public String toString() {
      return title + "\n" + artist + " · " + source + (album.trim().isEmpty() ? "" : " · " + album);
    }
  }

  static class Page {
    ArrayList<Result> results = new ArrayList<>();
    boolean more;
    String notice = "";
    final Set<String> providers = new LinkedHashSet<>();
    final Set<String> warnings = new LinkedHashSet<>();

    void warn(String provider, Exception e) {
      warnings.add(e instanceof HttpFailure && ((HttpFailure) e).cooling()
          ? ((HttpFailure) e).availableAfter() : provider + " 연결 오류");
      notice = String.join(" · ", warnings);
    }

    String summary() {
      String checked = providers.isEmpty() ? "" : String.join(", ", providers) + " 검색";
      return notice.isEmpty() ? checked : checked.isEmpty() ? notice : checked + "\n" + notice;
    }
  }

  static ArrayList<Line> parse(String raw) {
    return parse(raw, false);
  }

  static ArrayList<Line> parse(String raw, boolean includeUntimed) {
    ArrayList<Line> lines = new ArrayList<>();
    Pattern p = LyricData.STAMP;
    long offset = 0;
    Matcher off =
        Pattern.compile("\\[offset:([+-]?\\d+)\\]", Pattern.CASE_INSENSITIVE).matcher(raw);
    if (off.find())
      try {
        offset = Long.parseLong(off.group(1));
      } catch (Exception ignored) {
      }
    for (String row : raw.split("\\r?\\n")) {
      Matcher m = p.matcher(row);
      ArrayList<Long> times = new ArrayList<>();
      int end = 0;
      while (m.find()) {
        String f = m.group(3);
        long fraction = f == null ? 0 : Long.parseLong((f + "00").substring(0, 3));
        long millis =
            Long.parseLong(m.group(1)) * 60000 + Long.parseLong(m.group(2)) * 1000 + fraction;
        if (offset > Long.MAX_VALUE - millis) continue;
        times.add(Math.max(0, millis + offset));
        if (lines.size() + times.size() > 5000) return new ArrayList<>();
        end = m.end();
      }
      String words = row.substring(end).trim();
      if (includeUntimed
          && times.isEmpty()
          && !words.isEmpty()
          && !LyricData.META.matcher(words).matches()) {
        if (lines.isEmpty()) lines.add(new Line(0, words));
        else lines.get(lines.size() - 1).text += "\n" + words;
      }
      for (long time : times) lines.add(new Line(time, words));
    }
    lines.sort(Comparator.comparingLong(l -> l.time));
    if (includeUntimed)
      for (int i = lines.size() - 1; i > 0; i--) {
        if (lines.get(i).time == lines.get(i - 1).time) {
          lines.get(i - 1).text += "\n" + lines.remove(i).text;
        }
      }
    return lines;
  }

  static int active(List<Line> lines, long at) {
    int lo = 0, hi = lines.size();
    while (lo < hi) {
      int mid = (lo + hi) >>> 1;
      if (lines.get(mid).time <= at) lo = mid + 1;
      else hi = mid;
    }
    return lo - 1;
  }

  static final class HttpFailure extends IOException {
    final int status;

    final String host;
    final long until;
    final Result candidate;

    HttpFailure(int status, String host, long until) {
      this(status, host, until, null);
    }

    HttpFailure(int status, String host, long until, Result candidate) {
      super(provider(host) + (status == 429 ? " 요청 제한" : status == 503 ? " 일시 장애" : " 응답 " + status));
      this.status = status;
      this.host = host;
      this.until = until;
      this.candidate = candidate;
    }

    boolean cooling() { return status == 429 || status == 503; }

    private static String provider(String host) {
      if (host.equals("lrclib.net")) return "LRCLIB";
      if (host.equals("music.bugs.co.kr")) return "벅스";
      if (host.equals("musicbrainz.org")) return "MusicBrainz";
      return "가사 서비스";
    }

    String availableAfter() {
      String time = new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(until));
      return getMessage() + " · " + time + " 이후 검색 가능";
    }

    String waiting() {
      return availableAfter() + " · 자동 재시도 대기";
    }
  }

  // A slow response from one provider must not block all of the other hosts.
  private static final Map<String, Object> gates = new java.util.concurrent.ConcurrentHashMap<>();
  private static final Map<String, Long> nextRequest = new java.util.concurrent.ConcurrentHashMap<>();
  private static final Map<String, HttpFailure> blockedUntil = new java.util.concurrent.ConcurrentHashMap<>();

  static String request(String address) throws Exception {
    String provider = new URL(address).getHost();
    synchronized (gates.computeIfAbsent(provider, key -> new Object())) {
      return requestLocked(address);
    }
  }

  private static String requestLocked(String address) throws Exception {
    URL url = new URL(address);
    String host = url.getHost();
    long now = System.currentTimeMillis();
    HttpFailure blocked = blockedUntil.get(host);
    if (blocked != null && blocked.until > now) throw blocked;
    long delay = nextRequest.getOrDefault(host, 0L) - now;
    if (delay > 0) Thread.sleep(delay);
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    HttpURLConnection c = (HttpURLConnection) url.openConnection();
    c.setConnectTimeout(8000);
    c.setReadTimeout(12000);
    c.setRequestProperty(
        "User-Agent",
        "CoolPlayer/" + BuildConfig.VERSION_NAME + " (https://hun8902.github.io/CoolPlayer/)");
    c.setRequestProperty("Accept", "application/json,text/html");
    try {
      int code = c.getResponseCode();
      if (code == 429 || code == 503) {
        long retry = code == 429 ? 60_000 : 5000;
        String header = c.getHeaderField("Retry-After");
        if (header != null)
          try {
            retry = Math.max(0, TimeUnit.SECONDS.toMillis(Long.parseLong(header.trim())));
          } catch (NumberFormatException ignored) {
            try {
              retry =
                  Math.max(
                      0,
                      new java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
                              .parse(header)
                              .getTime()
                          - System.currentTimeMillis());
            } catch (Exception ignoredDate) {
            }
          }
        long start = System.currentTimeMillis();
        long until = start + Math.min(Long.MAX_VALUE - start, Math.max(5000, retry));
        HttpFailure failure = new HttpFailure(code, host, until);
        blockedUntil.put(host, failure);
        throw failure;
      }
      if (code != 200) throw new HttpFailure(code, host, 0);
      try (InputStream in = c.getInputStream()) {
        return new String(Library.readBytes(in, 4_000_000), StandardCharsets.UTF_8);
      }
    } finally {
      nextRequest.put(
          host, System.currentTimeMillis() + (host.equals("musicbrainz.org") ? 1100 : 600));
      c.disconnect();
    }
  }

  static String enc(String text) {
    return android.net.Uri.encode(Normalizer.normalize(text.trim(), Normalizer.Form.NFC));
  }

  static String html(String text) {
    return Html.fromHtml(text, Html.FROM_HTML_MODE_LEGACY).toString().trim();
  }

  static String match(String pattern, String text) {
    Matcher m = Pattern.compile(pattern, Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(text);
    return m.find() ? html(m.group(1)) : "";
  }

  static Page search(String title, String artist, int page, LyricsAuto.Fetcher fetch) {
    Page out = new Page();
    String query = (title + " " + artist).trim();
    if (query.isEmpty()) return out;
    try {
      String raw =
          fetch.get(
              "https://music.bugs.co.kr/search/track?q="
                  + enc(query)
                  + "&target=ARTIST_TRACK_ALBUM&page="
                  + (page + 1));
      Matcher rows =
          Pattern.compile(
                  "<tr\\b[^>]*trackId=\"([0-9]+)\"[^>]*>(.*?)</tr>",
                  Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
              .matcher(raw);
      while (rows.find()) {
        String body = rows.group(2);
        Result r = new Result();
        r.source = "Bugs";
        r.id = rows.group(1);
        r.title = match("track_title=\"([^\"]*)\"", body);
        r.artist = match("artist_disp_nm=\"([^\"]*)\"", body);
        r.album = match("class=\"album\"[^>]*title=\"([^\"]*)\"", body);
        if (!r.title.trim().isEmpty()) out.results.add(r);
      }
      out.providers.add("벅스");
      Matcher pages = Pattern.compile("retriveTrackPage\\(([0-9]+)\\)").matcher(raw);
      while (pages.find()) if (Integer.parseInt(pages.group(1)) > page + 1) out.more = true;
    } catch (Exception e) {
      out.warn("벅스", e);
    }
    if (page == 0) {
      LinkedHashSet<String> titles = new LinkedHashSet<>(), names = new LinkedHashSet<>();
      titles.add(title);
      names.add(artist);
      if (!title.isEmpty()) {
        if (!artist.isEmpty()) titles.addAll(LyricsAuto.titles(title, artist));
        else
          for (String[] pair : LyricsCatalog.TITLES)
            if (LyricData.norm(title).equals(LyricData.norm(pair[1]))) titles.add(pair[2]);
      }
      if (!artist.isEmpty()) names.addAll(LyricsAuto.artists(artist));
      LinkedHashSet<String> queries = new LinkedHashSet<>();
      for (String t : titles)
        for (String a : names) {
          String term =
              (!t.isEmpty() ? "track_name=" + enc(t) : "")
                  + (!a.isEmpty() ? (t.isEmpty() ? "" : "&") + "artist_name=" + enc(a) : "");
          queries.add(term);
        }
      HashSet<String> ids = new HashSet<>();
      int attempts = 0;
      queries.add("q=" + enc(query));
      for (String term : queries) {
        if (++attempts > 7 || Thread.currentThread().isInterrupted()) break;
        try {
          JSONArray array = new JSONArray(fetch.get("https://lrclib.net/api/search?" + term));
          out.providers.add("LRCLIB");
          for (int i = 0; i < array.length(); i++) {
            Result r = LyricResolver.from(array.getJSONObject(i));
            if (!r.text.trim().isEmpty() && ids.add(r.id)) out.results.add(r);
          }
        } catch (Exception e) {
          out.warn("LRCLIB", e);
          if (e instanceof HttpFailure && ((HttpFailure) e).cooling()) break;
        }
      }
    }
    out.results.removeIf(r -> !included(r, title, artist));
    out.results.sort(
        Comparator.comparingInt(
                (Result r) ->
                    LyricData.norm(r.title).equals(LyricData.norm(title))
                        ? 0
                        : LyricsAuto.sameTitle(title, r.title, r.artist) ? 1 : 2)
            .thenComparingInt(r -> !parse(r.text).isEmpty() ? 0 : 1));
    return out;
  }

  static boolean included(Result r, String title, String artist) {
    if (artist.isEmpty())
      return !title.isEmpty()
          && (LyricData.norm(r.title).contains(LyricData.norm(title))
              || LyricsAuto.sameTitle(title, r.title, r.artist)
              || LyricData.near(title, r.title));
    if (title.isEmpty())
      return LyricsAuto.sameArtist(artist, r.artist)
          || Lyrics.norm(r.artist).contains(Lyrics.norm(artist));
    return true;
  }

  static String resolve(Result r, LyricsAuto.Fetcher fetch) throws Exception {
    if (!r.text.isEmpty()) return r.text;
    if (r.source.equals("Bugs")) {
      try {
        r.seconds = LyricsAuto.bugsDuration(r.id, fetch);
      } catch (HttpFailure e) {
        if (e.cooling()) throw e;
      } catch (Exception ignored) {
      }
      return LyricsAuto.bugsLyrics(r.id, fetch);
    }
    throw new IOException("이 곡에 제공되는 가사가 없습니다");
  }

  static String international(String query) {
    return Normalizer.normalize(query, Normalizer.Form.NFKC)
        .replaceAll("(?i)요아소비|ヨアソビ", "YOASOBI")
        .replaceAll("요네즈[\\s]*[켄캔]시|米津玄師", "Kenshi Yonezu")
        .replace("아이묭", "aimyon")
        .replace("아도", "Ado");
  }

  private static final Map<String, String> normalForms = new LinkedHashMap<>();

  static synchronized String norm(String s) {
    String cached = normalForms.get(s);
    if (cached != null) return cached;
    String normalized =
        Normalizer.normalize(international(s), Normalizer.Form.NFKC)
            .toLowerCase(Locale.ROOT)
            .replace("십센치", "10cm")
            .replace("아이유", "iu")
            .replaceAll("[^\\p{L}\\p{N}]", "");
    if (normalForms.size() >= 4096) normalForms.clear();
    normalForms.put(s, normalized);
    return normalized;
  }

  static String originalTitle(Library.Track t, LyricsAuto.Fetcher fetch) throws Exception {
    if (t.duration <= 0 || t.artist.equals("알 수 없는 아티스트") || t.artist.trim().isEmpty()) return "";
    try {
      String title = t.title.replace("\\", " ").replace("\"", " ").trim();
      String artist = international(t.artist).replace("\\", " ").replace("\"", " ").trim();
      String query =
          "artist:\""
              + artist
              + "\" AND (recording:\""
              + title
              + "\" OR alias:\""
              + title
              + "\") AND dur:["
              + Math.max(0, t.duration - 3000)
              + " TO "
              + (t.duration + 3000)
              + "]";
      if (t.lyricRecording.matches("(?i)[a-z]{2}[a-z0-9]{3}[0-9]{7}"))
        query = "isrc:" + t.lyricRecording;
      else if (t.lyricRecording.matches("[a-fA-F0-9-]{36}")) query = "rid:" + t.lyricRecording;
      JSONArray recordings =
          new JSONObject(
                  fetch.get(
                      "https://musicbrainz.org/ws/2/recording/?fmt=json&limit=10&query="
                          + enc(query)))
              .optJSONArray("recordings");
      if (recordings == null) return "";
      LinkedHashSet<String> candidates = new LinkedHashSet<>();
      for (int i = 0; i < recordings.length(); i++) {
        JSONObject item = recordings.getJSONObject(i);
        if (item.optInt("score", 0) < 95
            || Math.abs(item.optLong("length", -1) - t.duration) > 3000) continue;
        JSONArray credits = item.optJSONArray("artist-credit");
        boolean artistMatches = false;
        if (credits != null)
          for (int j = 0; j < credits.length(); j++) {
            JSONObject credit = credits.optJSONObject(j);
            if (credit == null) continue;
            JSONObject person = credit.optJSONObject("artist");
            if (LyricsAuto.sameArtist(credit.optString("name"), t.artist)
                || (person != null && LyricsAuto.sameArtist(person.optString("name"), t.artist)))
              artistMatches = true;
          }
        String candidate = item.optString("title", "").trim();
        if (artistMatches && !candidate.isEmpty()) candidates.add(candidate);
      }
      return candidates.size() == 1 ? candidates.iterator().next() : "";
    } catch (InterruptedException | InterruptedIOException | HttpFailure e) {
      throw e;
    } catch (Exception ignored) {
      return "";
    }
  }

  static String automatic(android.content.Context context, Library.Track track, boolean refresh)
      throws Exception {
    return LyricsAuto.automatic(context, track, refresh, url -> LyricJob.fetch(context, url, Lyrics::request));
  }

  static String automatic(android.content.Context context, Library.Track track) throws Exception {
    return automatic(context, track, false);
  }
}
