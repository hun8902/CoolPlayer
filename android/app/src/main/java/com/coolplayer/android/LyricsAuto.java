package com.coolplayer.android;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import org.json.*;

/** Shared resolver for single-song and batch imports. No UI or music metadata changes. */
final class LyricsAuto {
  interface Fetcher { String get(String address) throws Exception; }
  private static final String[][] ARTISTS = {
    {"싸이", "PSY"}, {"버스커 버스커", "Busker Busker"}, {"헤이즈", "Heize"},
    {"펀치", "Punch"}, {"린", "LYn"}, {"방예담", "BANG YEDAM", "BANG YE DAM"},
    {"김태래", "KIM TAE RAE"}, {"손디아", "Sondia"}, {"부석순", "BSS", "BSS (SEVENTEEN)"},
    {"김수현", "Kim Soo Hyun"}, {"벤", "BEN"}, {"도리", "dori"}
  };
  private static final Pattern PARENS = Pattern.compile("[（(]([^）)]*)[）)]");
  private static final Pattern FEAT =
      Pattern.compile("(?i)^(feat\\.?|ft\\.?|featuring|with)\\s+.*");
  private static final Pattern VERSION =
      Pattern.compile(
          "(?i)\\b(inst(?:rumental)?\\.?|karaoke|live|remix|acoustic|english\\s+(?:ver(?:sion)?\\.?|version)|eng\\s+ver\\.?)\\b");

  private static final Map<String,List<String>> artistCache = new HashMap<>();
  private static final Map<String,List<String>> titleCache = new HashMap<>();
  static synchronized List<String> artists(String original) {
    if (artistCache.containsKey(original)) return artistCache.get(original);
    LinkedHashSet<String> names = new LinkedHashSet<>();
    String name = Lyrics.international(original).trim();
    Matcher m = PARENS.matcher(name);
    String base = m.replaceAll("").trim();
    names.add(base); m.reset();
    // Parenthetical alternate spellings are names, not extra featured artists.
    while (m.find())
      if (!FEAT.matcher(m.group(1)).matches()
          && !(Lyrics.norm(base).equals("bss") && Lyrics.norm(m.group(1)).equals("seventeen")))
        names.add(m.group(1).trim());
    names.add(name);
    for (String[] group : ARTISTS) {
      boolean found = false;
      for (String alias : group) for (String n : new ArrayList<>(names))
        if (Lyrics.norm(alias).equals(Lyrics.norm(n))) found = true;
      if (found) names.addAll(Arrays.asList(group));
    }
    names.remove(""); names.remove("알 수 없는 아티스트");
    if (artistCache.size() >= 512) artistCache.clear();
    List<String> result = Collections.unmodifiableList(new ArrayList<>(names));
    artistCache.put(original, result);
    return result;
  }
  static boolean sameArtist(String a, String b) {
    for (String x : artists(a)) for (String y : artists(b))
      if (Lyrics.norm(x).equals(Lyrics.norm(y))) return true;
    return false;
  }
  private static String versions(String title) {
    TreeSet<String> markers = new TreeSet<>();
    Matcher m = VERSION.matcher(title);
    while (m.find()) {
      String v = m.group().toLowerCase(Locale.ROOT);
      if (v.startsWith("inst")) v = "instrumental";
      if (v.startsWith("eng")) v = "english";
      markers.add(v.replace(".", ""));
    }
    return String.join("/", markers);
  }
  private static void titleParts(Set<String> out, String title) {
    if (title == null || title.trim().isEmpty()) return;
    out.add(title.trim());
    Matcher m = PARENS.matcher(title); boolean version = false;
    while (m.find()) if (VERSION.matcher(m.group(1)).find()) version = true;
    // Do not turn an instrumental/live/remix into a normal studio recording.
    if (version) return;
    String base = PARENS.matcher(title).replaceAll("").trim();
    if (!base.isEmpty()) out.add(base);
    m.reset();
    while (m.find()) {
      String inner = m.group(1).trim();
      if (!inner.isEmpty() && !FEAT.matcher(inner).matches()) out.add(inner);
    }
  }
  static synchronized List<String> titles(String title, String artist) {
    String key = artist + "\n" + title;
    if (titleCache.containsKey(key)) return titleCache.get(key);
    LinkedHashSet<String> out = new LinkedHashSet<>();
    // Verified original release titles first: avoid spending every query on a translation.
    for (String[] row : LyricsCatalog.TITLES)
      if (sameArtist(artist, row[0]) && (Lyrics.norm(title).equals(Lyrics.norm(row[1]))
          || Lyrics.norm(title).equals(Lyrics.norm(row[2])))) titleParts(out, row[2]);
    titleParts(out, title);
    if (titleCache.size() >= 1024) titleCache.clear();
    List<String> result = Collections.unmodifiableList(new ArrayList<>(out));
    titleCache.put(key, result);
    return result;
  }
  static boolean sameTitle(String expected, String actual, String artist) {
    if (!versions(expected).equals(versions(actual))) return false;
    for (String x : titles(expected, artist)) for (String y : titles(actual, artist))
      if (Lyrics.norm(x).equals(Lyrics.norm(y))) return true;
    return false;
  }
  static boolean usable(String raw, Library.Track track) {
    if (raw == null || raw.equals("null") || raw.trim().length() < 40) return false;
    if (sameArtist(track.artist, "YOASOBI"))
      return Pattern.compile("[\\u3040-\\u30ff]").matcher(raw).find();
    // A romanized/translated copy must not silently replace a Korean original.
    if ((track.title + track.artist).matches("(?s).*[가-힣].*")
        && !Pattern.compile("[가-힣]").matcher(raw).find()) return false;
    return true;
  }
  static String readSidecar(Context context, Library.Track track) {
    List<Uri> uris = new ArrayList<>();
    if (track.lyricUri != null && !track.lyricUri.isEmpty()) uris.add(Uri.parse(track.lyricUri));
    try {
      Uri audio = Uri.parse(track.uri);
      if (DocumentsContract.isTreeUri(audio)) {
        String id = DocumentsContract.getDocumentId(audio);
        String stem = id.replaceFirst("\\.[^./]+$", "");
        for (String ext : new String[]{".lrc", ".txt"})
          uris.add(DocumentsContract.buildDocumentUriUsingTree(audio, stem + ext));
      }
    } catch (Exception ignored) { }
    for (Uri uri : uris) try (InputStream in = context.getContentResolver().openInputStream(uri)) {
      if (in == null) continue;
        String raw =
            new String(Library.readBytes(in, 2_000_000), StandardCharsets.UTF_8)
                .replace("\uFEFF", "");
      if (usable(raw, track)) return raw;
    } catch (Exception ignored) { }
    return null;
  }
  static byte[] flacMd5(InputStream in) throws IOException {
    DataInputStream data = new DataInputStream(in);
    if (data.readInt() != 0x664c6143) return null; // fLaC
    int header = data.readInt();
    if ((header >>> 24 & 127) != 0 || (header & 0xffffff) != 34) return null;
    byte[] streamInfo = new byte[34]; data.readFully(streamInfo);
    byte[] hash = Arrays.copyOfRange(streamInfo, 18, 34);
    for (byte b : hash) if (b != 0) return hash;
    return null; // An unset hash is not evidence of identical audio.
  }
  static byte[] audioHash(Context c, Library.Track track) {
    if (!"FLAC".equalsIgnoreCase(track.format)) return null;
    try (InputStream in = c.getContentResolver().openInputStream(Uri.parse(track.uri))) {
      return in == null ? null : flacMd5(in);
    } catch (Exception ignored) { return null; }
  }
  static String automatic(Context context, Library.Track track) throws Exception {
    return automatic(context, track, false, Lyrics::request);
  }
  static String automatic(Context context, Library.Track track, boolean refresh, Fetcher fetch) throws Exception {
    return automatic(context, track, refresh, fetch, Library.catalog(context));
  }

  static String automatic(
      Context context, Library.Track track, boolean refresh, Fetcher fetch, Library catalog)
      throws Exception {
    if (!refresh) {
      if (!track.lyrics.trim().isEmpty()) return track.lyrics;
      String local = track.clip() ? null : readSidecar(context, track);
      if (local != null) return local;
    }
    // A renamed duplicate may have a wrong title. Only an identical nonzero audio
    // fingerprint plus the same duration allows reusing a peer's saved lyrics.
    byte[] hash = null; boolean triedHash = false;
    for (Library.Track peer : catalog.page(0, catalog.tracks.size())) {
      if (track.clip()
          || peer.clip()
          || peer.id.equals(track.id)
          || Math.abs(peer.duration - track.duration) > 100
          || !sameArtist(peer.artist, track.artist)
          || peer.lyrics.trim().isEmpty()
          || (refresh && sameTitle(track.title, peer.title, track.artist))) continue;
      if (!triedHash) { hash = audioHash(context, track); triedHash = true; }
      if (hash != null && Arrays.equals(hash, audioHash(context, peer)) && usable(peer.lyrics, peer)) return peer.lyrics;
    }
    try { return remote(track, fetch); }
    catch (IOException missing) {
      String original = track.clip() ? "" : Lyrics.originalTitle(track);
      if (!original.isEmpty() && !sameTitle(track.title, original, track.artist)) {
        Library.Track alternate = Library.Track.from(track.json());
        alternate.title = original;
        String raw = remote(alternate, fetch);
        track.lyricSearchTitle = original;
        return raw;
      }
      throw missing;
    }
  }
  static JSONArray search(String title, String artist, Fetcher fetch) throws Exception {
    String query = "track_name=" + Lyrics.enc(title) + "&artist_name=" + Lyrics.enc(artist);
    try { return new JSONArray(fetch.get("https://lrclib.net/api/v2/search?" + query)); }
    catch (Lyrics.HttpFailure e) {
      if (e.status != 404) throw e;
      return new JSONArray(fetch.get("https://lrclib.net/api/search?" + query));
    }
  }
  static String raw(JSONObject j) {
    String synced = j.optString("syncedLyrics", "");
    if (!synced.trim().isEmpty() && !synced.equals("null")) return synced;
    String plain = j.optString("plainLyrics", "");
    return plain.equals("null") ? "" : plain;
  }
  static boolean matches(JSONObject j, Library.Track track) {
    double duration = j.optDouble("duration", -1);
    return !j.optBoolean("instrumental") && sameArtist(track.artist, j.optString("artistName"))
        && sameTitle(track.title, j.optString("trackName"), track.artist)
        && Double.isFinite(duration) && duration > 0 && track.duration > 0
        && Math.abs(duration - track.duration / 1000.0) <= 2.5;
  }
  static String remote(Library.Track track, Fetcher fetch) throws Exception {
    // Duration-checked public IDs keep verified recordings available when Bugs search is down.
    for (String[] hint : LyricsCatalog.BUGS) {
      if (sameArtist(track.artist, hint[0]) && sameTitle(track.title, hint[1], track.artist)
          && track.duration > 0 && Math.abs(track.duration / 1000.0 - Double.parseDouble(hint[3])) <= 2.5) {
        try {
          String raw = bugsLyrics(hint[2], fetch);
          if (usable(raw, track)) return raw;
        } catch (Exception ignored) { }
      }
    }
    List<String> titles = titles(track.title, track.artist);
    List<String> artists = artists(track.artist);
    if (artists.isEmpty()) throw new IOException("가수 정보가 없어 곡을 확인할 수 없습니다. 수동 검색을 이용해 주세요.");
    LinkedHashMap<String, JSONObject> candidates = new LinkedHashMap<>();
    Exception network = null; boolean searched = false;
    int queries = 0;
    for (String title : titles) {
      for (String artist : artists) {
        if (++queries > 12) break;
        try {
          JSONArray found = search(title, artist, fetch); searched = true;
          for (int i = 0; i < found.length(); i++) {
            JSONObject j = found.getJSONObject(i);
            if (matches(j, track)) candidates.put(j.getString("id"), j);
          }
        } catch (Exception e) { network = e; }
        if (!candidates.isEmpty()) break;
      }
      if (!candidates.isEmpty() || queries >= 12) break;
    }
    List<JSONObject> ranked = new ArrayList<>(candidates.values());
    ranked.sort(
        (a, b) -> {
          int sync =
              Boolean.compare(
                  b.optBoolean("hasSyncedLyrics", !b.optString("syncedLyrics", "").isEmpty()),
                  a.optBoolean("hasSyncedLyrics", !a.optString("syncedLyrics", "").isEmpty()));
          if (sync != 0) return sync;
          boolean aa = Lyrics.norm(track.album).equals(Lyrics.norm(a.optString("albumName")));
          boolean ba = Lyrics.norm(track.album).equals(Lyrics.norm(b.optString("albumName")));
          if (aa != ba) return Boolean.compare(ba, aa);
          return Double.compare(
              Math.abs(a.optDouble("duration") - track.duration / 1000.0),
              Math.abs(b.optDouble("duration") - track.duration / 1000.0));
        });
    String plain = null;
    int resolved = 0;
    for (JSONObject candidate : ranked) {
      if (++resolved > 6) break;
      try {
        JSONObject full =
            new JSONObject(fetch.get("https://lrclib.net/api/get/" + candidate.getString("id")));
        if (!matches(full, track)) continue;
        String raw = raw(full);
        if (!usable(raw, track)) continue;
        if (!Lyrics.parse(raw).isEmpty()) return raw;
        if (plain == null) plain = raw;
      } catch (Exception e) { network = e; }
    }
    if (plain != null) return plain;
    // Keep provider failures distinct from a successful search with no matching recording.
    String bugs = searchBugs(track, fetch);
    if (bugs != null) return bugs;
    if (!searched && network != null)
      throw new IOException("가사 서비스 연결을 확인해 주세요: " + network.getMessage(), network);
    throw new IOException("제목·가수·재생시간이 일치하는 가사를 찾지 못했습니다. 수동 검색으로 확인해 주세요.");
  }
  static String bugsLyrics(String id, Fetcher fetch) throws Exception {
    for (String kind : new String[]{"T", "N"}) {
      String raw =
          new JSONObject(fetch.get("https://music.bugs.co.kr/player/lyrics/" + kind + "/" + id))
              .optString("lyrics", "");
      if (raw.trim().isEmpty() || raw.equals("null")) continue;
      if (kind.equals("T") && raw.contains("|")) {
        StringBuilder out = new StringBuilder();
        for (String row : raw.split("[＃#]")) {
          int p = row.indexOf('|'); if (p < 0) continue;
          try {
            long ms = (long)(Double.parseDouble(row.substring(0,p).trim()) * 1000);
            out.append(
                String.format(
                    Locale.ROOT,
                    "[%02d:%02d.%02d]%s\n",
                    ms / 60000,
                    ms / 1000 % 60,
                    ms / 10 % 100,
                    Lyrics.html(row.substring(p + 1))));
          } catch (NumberFormatException ignored) { }
        }
        if (out.length() > 0) return out.toString();
      } else if (kind.equals("T") && !Lyrics.parse(raw).isEmpty()) return raw;
      else if (kind.equals("N"))
        return Lyrics.html(raw.replace("＃", "\n").replaceAll("(?i)<br\\s*/?>", "\n"));
    }
    throw new IOException("이 곡에 제공되는 가사가 없습니다");
  }
  static String searchBugs(Library.Track track, Fetcher fetch) {
    // Title-only retry is important for bilingual artist names rejected by search.
    List<String> queries =
        Arrays.asList(track.title + " " + artists(track.artist).get(0), track.title);
    for (String query : queries) try {
        String page =
            fetch.get(
                "https://music.bugs.co.kr/search/track?q="
                    + Lyrics.enc(query)
                    + "&target=ARTIST_TRACK_ALBUM&page=1");
        Matcher rows =
            Pattern.compile(
                    "<tr\\b[^>]*trackId=\"([0-9]+)\"[^>]*>(.*?)</tr>",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                .matcher(page);
      int checked = 0;
      while (rows.find() && checked < 5) {
        String body = rows.group(2), id = rows.group(1);
        String title = Lyrics.match("track_title=\"([^\"]*)\"", body);
        String artist = Lyrics.match("artist_disp_nm=\"([^\"]*)\"", body);
        if (!sameTitle(track.title,title,track.artist) || !sameArtist(track.artist,artist)) continue;
        checked++;
        String detail = fetch.get("https://music.bugs.co.kr/track/" + id);
        String time = Lyrics.match("재생 시간</th>\\s*<td[^>]*>\\s*([0-9]+:[0-9]+)", detail);
        if (time.isEmpty()) continue;
        String[] parts = time.split(":");
        double seconds = Integer.parseInt(parts[0])*60 + Integer.parseInt(parts[1]);
        if (track.duration <= 0 || Math.abs(seconds-track.duration/1000.0)>2.5) continue;
        String raw = bugsLyrics(id,fetch);
        if (usable(raw,track)) return raw;
      }
    } catch (Exception ignored) { }
    return null;
  }
}
