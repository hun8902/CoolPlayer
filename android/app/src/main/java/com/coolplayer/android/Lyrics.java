package com.coolplayer.android;

import android.text.Html;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;
import java.util.concurrent.TimeUnit;
import java.util.function.*;
import org.json.*;

final class Lyrics {
  static class Line {
    long time;
    String text;
    /** When each word starts and where it stands in the text; null for ordinary lyrics. */
    long[] wordTimes;
    int[] wordPlaces;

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
      List<String> parts = new ArrayList<>();
      if (!online(source)) parts.add(source);
      if (seconds > 0) parts.add(Library.time((long) (seconds * 1000)));
      if (!text.isEmpty()) parts.add(LyricData.inspect(text, (long) (seconds * 1000)).label());
      return String.join(" · ", parts);
    }

    private static boolean online(String source) {
      return source.matches("(LRCLIB|NetEase|Bugs)(:.*)?");
    }

    static String where(String source) {
      return online(source) ? "온라인 검색" : source;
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
      return title + "\n" + artist + (album.trim().isEmpty() ? "" : " · " + album);
    }
  }

  static class Page {
    ArrayList<Result> results = new ArrayList<>();
    boolean more;
    String notice = "";
    private final Map<String, Function<UnaryOperator<String>, String>> warnings = new LinkedHashMap<>();

    void clear() {
      warnings.clear();
      notice = "";
    }

    void warn(Exception e) {
      Function<UnaryOperator<String>, String> line = e instanceof HttpFailure && ((HttpFailure) e).cooling()
          ? ((HttpFailure) e)::availableAfter
          : words -> String.format(words.apply("%s 연결 오류"), words.apply(SERVICE));
      warnings.put(line.apply(UnaryOperator.identity()), line);
      notice = String.join(" · ", warnings.keySet());
    }

    String summary() {
      return summary(UnaryOperator.identity());
    }

    /** The same summary in the language of the screen. */
    String summary(UnaryOperator<String> words) {
      List<String> lines = new ArrayList<>();
      for (Function<UnaryOperator<String>, String> line : warnings.values()) lines.add(line.apply(words));
      return String.join(" · ", lines);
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
        // A stamp after the first word belongs to the next word, not to the line.
        if (!times.isEmpty() && !row.substring(end, m.start()).trim().isEmpty()) break;
        String f = m.group(3);
        long fraction = f == null ? 0 : Long.parseLong((f + "00").substring(0, 3));
        long millis =
            Long.parseLong(m.group(1)) * 60000 + Long.parseLong(m.group(2)) * 1000 + fraction;
        if (offset > Long.MAX_VALUE - millis) continue;
        times.add(Math.max(0, millis + offset));
        if (lines.size() + times.size() > 5000) return new ArrayList<>();
        end = m.end();
      }
      Line marks = words(row.substring(end), offset);
      String words = marks.text;
      if (includeUntimed
          && times.isEmpty()
          && !words.isEmpty()
          && !LyricData.META.matcher(words).matches()) {
        if (lines.isEmpty()) lines.add(new Line(0, words));
        else lines.get(lines.size() - 1).text += "\n" + words;
      }
      for (long time : times) {
        Line line = new Line(time, words);
        if (times.size() == 1) {
          line.wordTimes = marks.wordTimes;
          line.wordPlaces = marks.wordPlaces;
        }
        lines.add(line);
      }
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

  /** Takes the times of single words out of a line and remembers where they stood. */
  private static Line words(String row, long offset) {
    Line out = new Line(0, row.trim());
    Matcher m = LyricData.WORD.matcher(row);
    if (!m.find()) return out;
    StringBuilder text = new StringBuilder();
    List<Long> times = new ArrayList<>();
    List<Integer> places = new ArrayList<>();
    int end = 0;
    do {
      join(text, row.substring(end, m.start()));
      end = m.end();
      String f = m.group(3);
      times.add(Math.max(0, Long.parseLong(m.group(1)) * 60000 + Long.parseLong(m.group(2)) * 1000
          + (f == null ? 0 : Long.parseLong((f + "00").substring(0, 3))) + offset));
      places.add(text.length());
    } while (m.find());
    join(text, row.substring(end));
    out.text = text.toString().replaceFirst("\\s+$", "");
    out.wordTimes = new long[times.size()];
    out.wordPlaces = new int[times.size()];
    for (int i = 0; i < times.size(); i++) {
      out.wordTimes[i] = times.get(i);
      out.wordPlaces[i] = Math.min(places.get(i), out.text.length());
    }
    return out;
  }

  /** Times often have spaces on both sides; one is enough once they are gone. */
  private static void join(StringBuilder text, String more) {
    if (text.length() == 0 || Character.isWhitespace(text.charAt(text.length() - 1))) more = more.replaceFirst("^\\s+", "");
    text.append(more);
  }

  /** How much of a line has been sung, in characters. */
  static int sung(Line line, long at) {
    if (line.wordTimes == null) return line.text.length();
    int place = 0;
    for (int i = 0; i < line.wordTimes.length; i++) if (line.wordTimes[i] <= at)
      place = i + 1 < line.wordPlaces.length ? line.wordPlaces[i + 1] : line.text.length();
    return place;
  }

  /** When the next word starts, or -1. */
  static long nextWord(Line line, long at) {
    if (line.wordTimes != null) for (long t : line.wordTimes) if (t > at) return t;
    return -1;
  }

  static String stamp(char open, long ms, char close) {
    return String.format(Locale.ROOT, "%c%02d:%02d.%02d%c", open, ms / 60000, ms / 1000 % 60, ms % 1000 / 10, close);
  }

  /** LRCLIB's own format, when it knows the single words. @return lyrics with word times, or nothing */
  static String fromLyricsfile(String yaml) {
    StringBuilder out = new StringBuilder();
    int lineIndent = -1;
    String line = null, word = null;
    long lineAt = -1, wordAt = -1;
    StringBuilder words = new StringBuilder();
    boolean any = false, inLines = false;
    for (String row : (yaml + "\n- end:").split("\\r?\\n")) {
      String body = row.trim();
      int indent = row.length() - row.replaceFirst("^\\s+", "").length();
      if (body.equals("lines:")) { inLines = true; continue; }
      if (!inLines || body.isEmpty()) continue;
      boolean item = body.startsWith("- ");
      if (item) {
        if (word != null && wordAt >= 0) { words.append(stamp('<', wordAt, '>')).append(word); any = true; }
        word = null;
        wordAt = -1;
        if (lineIndent < 0 || indent <= lineIndent) {
          if (line != null && lineAt >= 0) out.append(stamp('[', lineAt, ']')).append(words.length() > 0 ? words : line).append('\n');
          lineIndent = indent;
          line = "";
          lineAt = -1;
          words.setLength(0);
          if (!body.contains("text:") && !body.contains("start_ms:")) break;
        } else word = "";
        body = body.substring(2).trim();
      }
      int colon = body.indexOf(':');
      if (colon < 0) continue;
      String name = body.substring(0, colon), value = unquote(body.substring(colon + 1).trim());
      if (name.equals("text")) { if (word == null) line = value; else word = value; }
      if (name.equals("start_ms")) try {
        long ms = Long.parseLong(value);
        if (word == null) lineAt = ms; else wordAt = ms;
      } catch (NumberFormatException bad) {
        return "";
      }
    }
    return any ? out.toString() : "";
  }

  private static String unquote(String v) {
    if (v.length() < 2) return v;
    if (v.startsWith("'") && v.endsWith("'")) return v.substring(1, v.length() - 1).replace("''", "'");
    if (!v.startsWith("\"") || !v.endsWith("\"")) return v;
    try {
      return new org.json.JSONArray("[" + v + "]").getString(0);
    } catch (org.json.JSONException e) {
      return v.substring(1, v.length() - 1);
    }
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
      super(what(status, host, UnaryOperator.identity()));
      this.status = status;
      this.host = host;
      this.until = until;
      this.candidate = candidate;
    }

    boolean cooling() { return status == 429 || status == 503; }

    private static String what(int status, String host, UnaryOperator<String> words) {
      String provider = words.apply(SERVICE);
      return status == 429 || status == 503
          ? String.format(words.apply(status == 429 ? "%s 요청 제한" : "%s 일시 장애"), provider)
          : String.format(words.apply("%1$s 응답 %2$s"), provider, status);
    }

    String shown(UnaryOperator<String> words) {
      return what(status, host, words);
    }

    String availableAfter() {
      return availableAfter(UnaryOperator.identity());
    }

    String availableAfter(UnaryOperator<String> words) {
      String time = new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(until));
      return String.format(words.apply("%1$s · %2$s 이후 검색 가능"), shown(words), time);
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

  static final String STORE = "itunes.apple.com", BUGS = "music.bugs.co.kr", NETEASE = "music.163.com";
  /** Where lyrics come from is no concern of the listener. The privacy page names the services. */
  static final String SERVICE = "가사 서비스";

  /** The store allows about twenty questions a minute, MusicBrainz one a second. */
  static long pace(String host) {
    return host.equals(STORE) ? 3100 : host.equals("musicbrainz.org") || host.equals(BUGS) ? 1200 : 600;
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
      // The store answers "forbidden" when it is asked too often.
      if (code == 403 && host.equals(STORE)) code = 429;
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
        String body = new String(Library.readBytes(in, 4_000_000), StandardCharsets.UTF_8);
        // This one says no inside an answer that looks fine.
        if (host.equals(NETEASE) && !body.contains("\"code\":200")) {
          HttpFailure failure = new HttpFailure(429, host, System.currentTimeMillis() + 60_000);
          blockedUntil.put(host, failure);
          throw failure;
        }
        return body;
      }
    } finally {
      nextRequest.put(
          host, System.currentTimeMillis() + pace(host));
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

  /**
   * The one search box: a title, an artist, both in any order, or any other words.
   *
   * @param song what the lyrics are for; results that fit it come first
   */
  static Page find(String typed, Library.Track song, int page, LyricsAuto.Fetcher fetch) {
    String words = typed.trim().replaceAll("\\s+", " "), all = LyricData.norm(words);
    if (words.isEmpty()) return new Page();
    String title = song.title.trim(), artist = song.artist.equals("알 수 없는 아티스트") ? "" : song.artist.trim();
    String t = LyricData.norm(title), a = LyricData.norm(artist), low = words.toLowerCase(Locale.ROOT);
    Page out;
    if (all.equals(t + a) || all.equals(a + t)) out = search(title, artist, page, fetch);
    else if (all.equals(a)) out = search("", artist, page, fetch);
    else if (all.equals(t)) out = search(title, "", page, fetch);
    else if (!artist.isEmpty() && low.endsWith(" " + artist.toLowerCase(Locale.ROOT)))
      out = search(words.substring(0, words.length() - artist.length()).trim(), artist, page, fetch);
    else if (!artist.isEmpty() && low.startsWith(artist.toLowerCase(Locale.ROOT) + " "))
      out = search(words.substring(artist.length()).trim(), artist, page, fetch);
    else out = loose(words, page, fetch);
    out.results.sort(Comparator.comparingInt((Result r) ->
        (LyricsAuto.sameTitle(title, r.title, r.artist) ? 0 : 4)
            + (artist.isEmpty() || LyricsAuto.sameArtist(artist, r.artist) ? 0 : 2)
            + (r.seconds <= 0 || song.duration <= 0 || Math.abs(r.seconds - song.duration / 1000d) <= 3 ? 0 : 1)));
    return out;
  }

  private static Page loose(String words, int page, LyricsAuto.Fetcher fetch) {
    String[] parts = words.split(" ");
    // A name known in another script tells which part is the artist.
    for (int cut = 1; cut < parts.length; cut++) {
      String left = String.join(" ", Arrays.copyOfRange(parts, 0, cut));
      String right = String.join(" ", Arrays.copyOfRange(parts, cut, parts.length));
      if (LyricsAuto.artists(right).size() > 1) return search(left, right, page, fetch);
      if (LyricsAuto.artists(left).size() > 1) return search(right, left, page, fetch);
    }
    if (parts.length == 1 && LyricsAuto.artists(words).size() > 1) return search("", words, page, fetch);
    Page out = new Page();
    if (page == 0) {
      HashSet<String> ids = new HashSet<>();
      for (String term : new String[] {"q=", "track_name=", "artist_name="}) {
        if (parts.length > 1 && !term.equals("q=") || Thread.currentThread().isInterrupted()) break;
        try {
          JSONArray array = new JSONArray(fetch.get("https://lrclib.net/api/search?" + term + enc(words)));
          for (int i = 0; i < array.length(); i++) {
            Result r = LyricResolver.from(array.getJSONObject(i));
            if (!r.text.trim().isEmpty() && ids.add(r.id)) out.results.add(r);
          }
        } catch (Exception e) {
          out.warn(e);
          if (e instanceof HttpFailure && ((HttpFailure) e).cooling()) break;
        }
      }
    }
    try {
      JSONArray songs = LyricsAuto.netease(words, "", page, fetch);
      for (int i = 0; i < songs.length(); i++) {
        JSONObject j = songs.getJSONObject(i);
        out.more |= j.optBoolean("more");
        Result r = Result.of("NetEase", j.optString("id"), j.optString("trackName"), j.optString("artistName"),
            j.optString("albumName"), j.optDouble("duration", 0), "");
        String shown = LyricData.norm(r.title + r.artist + r.album);
        // It answers with anything that sounds alike.
        if (Arrays.stream(parts).allMatch(part -> shown.contains(LyricData.norm(part)))) out.results.add(r);
      }
    } catch (Exception e) {
      out.warn(e);
    }
    if (page == 0 && out.results.isEmpty()) {
      if (parts.length > 1)
        return search(String.join(" ", Arrays.copyOf(parts, parts.length - 1)), parts[parts.length - 1], 0, fetch);
      bugs(out, words, fetch);
    }
    if (!out.results.isEmpty()) out.clear();
    return out;
  }

  static Page search(String title, String artist, int page, LyricsAuto.Fetcher fetch) {
    Page out = new Page();
    String query = (title + " " + artist).trim();
    if (query.isEmpty()) return out;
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
          for (int i = 0; i < array.length(); i++) {
            Result r = LyricResolver.from(array.getJSONObject(i));
            if (!r.text.trim().isEmpty() && ids.add(r.id)) out.results.add(r);
          }
        } catch (Exception e) {
          out.warn(e);
          if (e instanceof HttpFailure && ((HttpFailure) e).cooling()) break;
        }
      }
    }
    netease(out, title, artist, page, fetch);
    out.results.removeIf(r -> !included(r, title, artist));
    if (page == 0 && out.results.isEmpty() && !title.isEmpty() && !artist.isEmpty()) {
      try {
        String[] name = released(title, artist, 0, fetch);
        if (name != null) {
          JSONArray array = new JSONArray(fetch.get(
              "https://lrclib.net/api/search?track_name=" + enc(name[0]) + "&artist_name=" + enc(name[1])));
          for (int i = 0; i < array.length(); i++) {
            Result r = LyricResolver.from(array.getJSONObject(i));
            if (!r.text.trim().isEmpty()) out.results.add(r);
          }
          netease(out, name[0], name[1], 0, fetch);
          out.more = false;
        }
      } catch (Exception ignored) {
        // A better title was only a hope.
      }
    }
    if (page == 0 && out.results.isEmpty()) bugs(out, query, fetch);
    if (!out.results.isEmpty()) out.clear();
    out.results.sort(
        Comparator.comparingInt(
                (Result r) ->
                    LyricData.norm(r.title).equals(LyricData.norm(title))
                        ? 0
                        : LyricsAuto.sameTitle(title, r.title, r.artist) ? 1 : 2)
            .thenComparingInt(r -> !parse(r.text).isEmpty() ? 0 : 1));
    return out;
  }

  private static void netease(Page out, String title, String artist, int page, LyricsAuto.Fetcher fetch) {
    try {
      JSONArray songs = LyricsAuto.netease(title, artist, page, fetch);
      for (int i = 0; i < songs.length(); i++) {
        JSONObject j = songs.getJSONObject(i);
        out.more |= j.optBoolean("more");
        Result r = Result.of("NetEase", j.optString("id"), j.optString("trackName"), j.optString("artistName"),
            j.optString("albumName"), j.optDouble("duration", 0), "");
        // It answers with anything that sounds alike.
        if ((title.isEmpty() || included(r, title, "") || LyricsAuto.sameTitle(title, r.title, artist))
            && (artist.isEmpty() || included(r, "", artist))) out.results.add(r);
      }
    } catch (Exception e) {
      out.warn(e);
    }
  }

  private static void bugs(Page out, String query, LyricsAuto.Fetcher fetch) {
    try {
      Matcher rows = Pattern.compile("<tr\\b[^>]*trackId=\"([0-9]+)\"[^>]*>(.*?)</tr>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
          .matcher(fetch.get("https://" + BUGS + "/search/track?q=" + enc(query) + "&target=ARTIST_TRACK_ALBUM&page=1"));
      while (rows.find()) {
        String body = rows.group(2);
        Result r = Result.of("Bugs", rows.group(1), match("track_title=\"([^\"]*)\"", body),
            match("artist_disp_nm=\"([^\"]*)\"", body), match("class=\"album\"[^>]*title=\"([^\"]*)\"", body), 0, "");
        if (!r.title.trim().isEmpty()) out.results.add(r);
      }
    } catch (Exception refused) {
      // It often turns apps away. The others have already answered.
    }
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
    if (r.source.equals("NetEase")) return LyricsAuto.neteaseLyrics(r.id, fetch);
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

  static String bareTitle(String title) {
    String bare = title.replaceAll("[（(\\[][^）)\\]]*[）)\\]]", "").trim();
    return bare.isEmpty() || !LyricsAuto.versions(title).isEmpty() ? title.trim() : bare;
  }

  /** @return the title and singer a store uses abroad, or null if that is nothing new */
  static String[] released(String title, String artist, long duration, LyricsAuto.Fetcher fetch) throws Exception {
    List<String> singers = LyricsAuto.artists(artist);
    if (singers.isEmpty() || !(title + artist).matches("(?s).*[가-힣ぁ-ヿ一-鿿].*")) return null;
    String term = enc(bareTitle(title) + " " + singers.get(0));
    for (String country : new String[] {"US", "JP"}) {
      JSONArray songs;
      try {
        songs = new JSONObject(fetch.get("https://" + STORE + "/search?media=music&entity=song&limit=5&country="
            + country + "&lang=en_us&term=" + term)).optJSONArray("results");
      } catch (org.json.JSONException e) {
        continue;
      }
      // Further down the list come other songs of the same singer.
      for (int i = 0; songs != null && i < Math.min(2, songs.length()); i++) {
        JSONObject song = songs.getJSONObject(i);
        String name = song.optString("trackName").trim(), singer = song.optString("artistName").trim();
        if (name.isEmpty() || singer.isEmpty() || name.matches("(?i).*\\bMR\\b.*")
            || !LyricsAuto.versions(name).equals(LyricsAuto.versions(title))
            || duration > 0 && Math.abs(song.optLong("trackTimeMillis") - duration) > 2500) continue;
        if (norm(name).equals(norm(title)) && LyricsAuto.sameArtist(singer, artist)) return null;
        // Some singers are spelled in kana there; the song's own spelling is the better guess.
        return new String[] {name, singer.matches(".*[ぁ-ヿ].*") ? singers.get(singers.size() - 1) : singer};
      }
    }
    return null;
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
    return LyricsAuto.automatic(context, track, refresh, url -> LyricJob.fetch(context, url, Lyrics::request, 3_600_000));
  }

  static String automatic(android.content.Context context, Library.Track track) throws Exception {
    return automatic(context, track, false);
  }
}
