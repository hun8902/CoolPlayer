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
  interface Fetcher {
    String get(String address) throws Exception;
  }

  private static final String[][] ARTISTS = {
    {"아이유", "IU"},
    {"TWICE", "트와이스"},
    {"WOODZ", "우즈"},
    {"Kenshi Yonezu", "米津玄師", "요네즈 켄시"},
    {"YOASOBI", "요아소비", "ヨアソビ"},
    {"싸이", "PSY"},
    {"버스커 버스커", "Busker Busker"},
    {"헤이즈", "Heize"},
    {"펀치", "Punch"},
    {"린", "LYn"},
    {"방예담", "BANG YEDAM", "BANG YE DAM"},
    {"김태래", "KIM TAE RAE"},
    {"손디아", "Sondia"},
    {"부석순", "BSS", "BSS (SEVENTEEN)"},
    {"김수현", "Kim Soo Hyun"},
    {"벤", "BEN"},
    {"도리", "dori"}
  };
  private static final Pattern PARENS = Pattern.compile("[（(]([^）)]*)[）)]");
  private static final Pattern FEAT =
      Pattern.compile("(?i)^(feat\\.?|ft\\.?|featuring|with)\\s+.*");
  private static final Pattern VERSION =
      Pattern.compile(
          "(?i)\\b(inst(?:rumental)?\\.?|karaoke|live|cover|remix|acoustic|unplugged|demo|instrumental|sped"
              + " up|slowed|japanese ver(?:sion)?|korean"
              + " ver(?:sion)?|english\\s+(?:ver(?:sion)?\\.?|version)|eng\\s+ver\\.?)\\b");

  private static final Map<String, List<String>> artistCache = new HashMap<>();
  private static final Map<String, List<String>> titleCache = new HashMap<>();

  static synchronized List<String> artists(String original) {
    if (artistCache.containsKey(original)) return artistCache.get(original);
    LinkedHashSet<String> names = new LinkedHashSet<>();
    String name = Lyrics.international(original).trim();
    Matcher m = PARENS.matcher(name);
    String base = m.replaceAll("").trim();
    names.add(base);
    m.reset();
    // Parenthetical alternate spellings are names, not extra featured artists.
    while (m.find())
      if (!FEAT.matcher(m.group(1)).matches()
          && !(Lyrics.norm(base).equals("bss") && Lyrics.norm(m.group(1)).equals("seventeen")))
        names.add(m.group(1).trim());
    names.add(name);
    for (String[] group : ARTISTS) {
      boolean found = false;
      for (String alias : group)
        for (String n : new ArrayList<>(names))
          if (Lyrics.norm(alias).equals(Lyrics.norm(n))) found = true;
      if (found) names.addAll(Arrays.asList(group));
    }
    names.add(original.trim());
    names.remove("");
    names.remove("알 수 없는 아티스트");
    names.remove("<unknown>");
    if (artistCache.size() >= 512) artistCache.clear();
    List<String> result = Collections.unmodifiableList(new ArrayList<>(names));
    artistCache.put(original, result);
    return result;
  }

  static boolean sameArtist(String a, String b) {
    for (String x : artists(a))
      for (String y : artists(b)) if (Lyrics.norm(x).equals(Lyrics.norm(y))) return true;
    return false;
  }

  static String versions(String title) {
    TreeSet<String> markers = new TreeSet<>();
    Matcher m = VERSION.matcher(title);
    while (m.find()) {
      String v = m.group().toLowerCase(Locale.ROOT);
      if (v.startsWith("inst")) v = "instrumental";
      if (v.startsWith("eng")) v = "english";
      markers.add(v.replace(".", ""));
    }
    if (title.matches(".*(?:라이브|ライブ|실황).*")) markers.add("live");
    if (title.matches(".*(?:반주|伴奏|カラオケ).*")) markers.add("instrumental");
    if (title.matches(".*(?:영어판|英語版).*")) markers.add("english");
    if (title.matches(".*(?:커버|カバー).*")) markers.add("cover");
    return String.join("/", markers);
  }

  private static void titleParts(Set<String> out, String title) {
    if (title == null || title.trim().isEmpty()) return;
    out.add(title.trim());
    Matcher m = PARENS.matcher(title);
    boolean version = false;
    while (m.find()) if (VERSION.matcher(m.group(1)).find()) version = true;
    // Do not turn an instrumental/live/remix into a normal studio recording.
    if (version) return;
    String base = PARENS.matcher(title).replaceAll("").trim();
    if (!base.isEmpty()) out.add(base);
    m.reset();
    while (m.find()) {
      String inner = m.group(1).trim();
      if (!inner.isEmpty()
          && !FEAT.matcher(inner).matches()
          && !inner.matches(
              "(?i).*(?:ost\\b|soundtrack|주제가|오프닝|엔딩|테마|삽입곡|주제곡|official|뮤직비디오|part \\d+).*")
          && !LyricData.norm(inner).equals("ost")
          && !LyricData.firstTake(inner)
          && !inner.matches("[0-9 .-]+")) out.add(inner);
    }
  }

  static synchronized List<String> titles(String title, String artist) {
    String key = artist + "\n" + title;
    if (titleCache.containsKey(key)) return titleCache.get(key);
    LinkedHashSet<String> out = new LinkedHashSet<>();
    // Verified original release titles first: avoid spending every query on a translation.
    LinkedHashSet<String> parts = new LinkedHashSet<>();
    titleParts(parts, title);
    for (String[] row : LyricsCatalog.TITLES) {
      if (!sameArtist(artist, row[0])) continue;
      for (String part : parts)
        if (LyricData.norm(part).equals(LyricData.norm(row[1]))
            || LyricData.norm(part).equals(LyricData.norm(row[2]))) {
          titleParts(out, row[2]);
          titleParts(out, row[1]);
          break;
        }
    }
    titleParts(out, title);
    if (titleCache.size() >= 1024) titleCache.clear();
    List<String> result = Collections.unmodifiableList(new ArrayList<>(out));
    titleCache.put(key, result);
    return result;
  }

  static boolean sameTitle(String expected, String actual, String artist) {
    if (LyricData.firstTake(expected) != LyricData.firstTake(actual)) return false;
    if (!versions(expected).equals(versions(actual))) return false;
    for (String x : titles(expected, artist))
      for (String y : titles(actual, artist))
        if (!LyricData.norm(x).isEmpty() && LyricData.norm(x).equals(LyricData.norm(y)))
          return true;
    return false;
  }

  static boolean usable(String raw, Library.Track track) {
    if (raw == null || raw.trim().equals("null") || raw.trim().isEmpty() || raw.length() > 500000)
      return false;
    String words = LyricData.body(raw);
    if (words.length() < 5) return false;
    if (LyricData.rejected(track, LyricData.key(raw))) return false;
    // Explicit edition tags are stronger evidence than the language of a display name.
    if (versions(track.title).contains("english")) return words.matches(".*[a-z].*");
    boolean japanese = Pattern.compile("[ぁ-ヿ]").matcher(words).find();
    boolean korean = Pattern.compile("[가-힣]").matcher(words).find();
    if (versions(track.title).contains("japanese")) return japanese;
    if (versions(track.title).contains("korean")) return korean;
    if (japanese || korean) return true;
    // A verified Korean original with only transliteration available needs user review.
    for (String[] pair : LyricsCatalog.TITLES)
      if (pair[1].matches(".*[가-힣].*")
          && sameArtist(track.artist, pair[0])
          && sameTitle(track.title, pair[1], track.artist)) return false;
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
        for (String ext : new String[] {".lrc", ".txt"})
          uris.add(DocumentsContract.buildDocumentUriUsingTree(audio, stem + ext));
      }
    } catch (Exception ignored) {
    }
    for (Uri uri : uris)
      try (InputStream in = context.getContentResolver().openInputStream(uri)) {
        if (in == null) continue;
        String raw =
            new String(Library.readBytes(in, 2_000_000), StandardCharsets.UTF_8)
                .replace("\uFEFF", "");
        if (!raw.trim().isEmpty() && !LyricData.rejected(track, LyricData.key(raw))) return raw;
      } catch (Exception ignored) {
      }
    return null;
  }

  /** Lyrics that came with the song: a file next to it, or words stored inside it. Needs no connection. */
  static String local(Context context, Library.Track track) {
    String beside = readSidecar(context, track);
    if (beside != null || track.video || track.clip()) return beside;
    String scheme = String.valueOf(Uri.parse(track.uri).getScheme());
    if (!scheme.equals("content") && !scheme.equals("file")) return null;
    String inside = TagFile.lyrics(context, track.uri);
    return inside == null || inside.trim().isEmpty() || LyricData.rejected(track, LyricData.key(inside)) ? null : inside;
  }

  static byte[] flacMd5(InputStream in) throws IOException {
    DataInputStream data = new DataInputStream(in);
    if (data.readInt() != 0x664c6143) return null; // fLaC
    int header = data.readInt();
    if ((header >>> 24 & 127) != 0 || (header & 0xffffff) != 34) return null;
    byte[] streamInfo = new byte[34];
    data.readFully(streamInfo);
    byte[] hash = Arrays.copyOfRange(streamInfo, 18, 34);
    for (byte b : hash) if (b != 0) return hash;
    return null; // An unset hash is not evidence of identical audio.
  }

  static byte[] audioHash(Context c, Library.Track track) {
    if (!"FLAC".equalsIgnoreCase(track.format)) return null;
    try (InputStream in = c.getContentResolver().openInputStream(Uri.parse(track.uri))) {
      return in == null ? null : flacMd5(in);
    } catch (Exception ignored) {
      return null;
    }
  }

  static String automatic(Context context, Library.Track track) throws Exception {
    return automatic(context, track, false, Lyrics::request);
  }

  static String automatic(Context context, Library.Track track, boolean refresh, Fetcher fetch)
      throws Exception {
    return automatic(context, track, refresh, fetch, Library.catalog(context));
  }

  static String automatic(
      Context context, Library.Track track, boolean refresh, Fetcher fetch, Library catalog)
      throws Exception {
    return find(context, track, refresh, fetch, new Index(catalog));
  }

  static final class Index {
    final Map<Long, List<Library.Track>> peers = new HashMap<>();

    Index(Library lib) {
      for (Library.Track t : lib.page(0, lib.tracks.size())) add(t);
    }

    void add(Library.Track t) {
      if (t != null && !t.clip() && !t.lyrics.trim().isEmpty() && !LyricData.flagged(t, "wrong"))
        peers.computeIfAbsent(t.duration / 1000, k -> new ArrayList<>()).add(t);
    }

    List<Library.Track> near(long duration) {
      ArrayList<Library.Track> list = new ArrayList<>();
      for (long i = duration / 1000 - 1; i <= duration / 1000 + 1; i++)
        list.addAll(peers.getOrDefault(i, Collections.emptyList()));
      return list;
    }
  }

  /** The same song on two albums, or in two files, is one question. */
  static String recording(Library.Track t) {
    Library.Track q = LyricData.query(t);
    List<String> who = artists(q.artist);
    return LyricData.norm(q.title) + "|" + (who.isEmpty() ? "" : Lyrics.norm(who.get(0))) + "|"
        + versions(q.title) + "|" + t.duration / 2000 + "|" + t.startMs + "|" + t.lyricRejected;
  }

  static Library.Track twin(Library.Track track, Index index) {
    if (track.clip() || track.duration <= 0) return null;
    Library.Track best = null;
    for (Library.Track peer : index.near(track.duration)) {
      if (peer.id.equals(track.id) || Math.abs(peer.duration - track.duration) > 1000
          || LyricData.instrumental(peer) || !artistMatches(track, peer.artist)
          || LyricData.differentVersion(track, peer.title, peer.album)
          || !sameTitle(track.title, peer.title, track.artist) || !usable(peer.lyrics, track)) continue;
      boolean timed = LyricData.inspect(peer.lyrics, track.duration).valid();
      if (timed) return peer;
      if (best == null) best = peer;
    }
    return best;
  }

  static String find(
      Context context, Library.Track source, boolean refresh, Fetcher fetch, Index index)
      throws Exception {
    if (!refresh && !source.lyrics.trim().isEmpty()) return source.lyrics;
    if (source.id.equals("cool-player-experience-morning-blue"))
      return Library.catalog(context).bundledLyrics("morning-blue.lrc");
    if (!source.clip() && !refresh) {
      String local = local(context, source);
      if (local != null) return local;
    }
    Library.Track track = LyricData.query(source);
    boolean wantsTime = refresh && !LyricData.missing(source) && !LyricData.flagged(source, "wrong")
        && !LyricData.inspect(source.lyrics, source.duration).valid();
    if (!refresh || wantsTime) {
      Library.Track twin = twin(track, index);
      if (twin != null && !LyricData.rejected(track, LyricData.key(twin.lyrics))
          && (!refresh || LyricData.inspect(twin.lyrics, track.duration).valid())) {
        String[] from = twin.lyricSource.split(":", 2);
        if (from.length == 2 && !from[1].isEmpty() && !LyricData.rejected(track, twin.lyricSource))
          source.match = Lyrics.Result.of(from[0], from[1], twin.title, twin.artist, twin.album,
              twin.duration / 1000d, twin.lyrics);
        return twin.lyrics;
      }
    }
    if (!source.clip() && !track.lyricRecording.isEmpty()) {
      String resolved = originalTitle(track, fetch);
      if (!resolved.isEmpty() && !LyricData.differentVersion(track, resolved, ""))
        track.title = resolved;
    }
    if (!track.clip() && "FLAC".equalsIgnoreCase(track.format)) {
      byte[] hash = null;
      for (Library.Track peer : index.near(track.duration)) {
        if (peer.id.equals(track.id)
            || Math.abs(peer.duration - track.duration) > 100
            || !sameArtist(peer.artist, track.artist)
            || refresh
            || !usable(peer.lyrics, track)) continue;
        if (hash == null) hash = audioHash(context, track);
        if (hash == null) break;
        if (Arrays.equals(hash, audioHash(context, peer))) return peer.lyrics;
      }
    }
    try {
      try {
        return remote(track, fetch);
      } catch (IOException missing) {
        if (missing instanceof Lyrics.HttpFailure
            || missing instanceof InterruptedIOException
            || track.clip()
            || track.match != null) throw missing;
        if (missing.getCause() instanceof IOException) throw missing;
        if (!track.lyricRecording.isEmpty()) throw missing;
        RecordingLookup.identify(context, track);
        String original = originalTitle(track, fetch);
        if (!original.isEmpty()
            && !sameTitle(track.title, original, track.artist)
            && !LyricData.differentVersion(track, original, "")) {
          track.title = original;
          return remote(track, fetch);
        }
        throw missing;
      }
    } finally {
      source.match = track.match;
    }
  }

  /** Only a hint: when its source is busy or down, the lyrics search has still been answered. */
  private static String originalTitle(Library.Track track, Fetcher fetch) throws Exception {
    try {
      return Lyrics.originalTitle(track, fetch);
    } catch (InterruptedException | InterruptedIOException e) {
      if (!(e instanceof java.net.SocketTimeoutException)) throw e;
    } catch (IOException e) {
      // A paused or offline queue says so in Korean; that must not count as a miss.
      if (!(e instanceof Lyrics.HttpFailure) && String.valueOf(e.getMessage()).startsWith("Wi-Fi")) throw e;
    }
    return "";
  }

  static JSONArray search(String title, String artist, Fetcher fetch) throws Exception {
    String query =
        (title.isEmpty() ? "" : "track_name=" + Lyrics.enc(title) + "&")
            + "artist_name="
            + Lyrics.enc(artist)
            + (title.isEmpty() ? "&limit=100" : "");
    try {
      return new JSONArray(fetch.get("https://lrclib.net/api/v2/search?" + query));
    } catch (Lyrics.HttpFailure e) {
      if (e.status != 404) throw e;
      return new JSONArray(fetch.get("https://lrclib.net/api/search?" + query));
    }
  }

  static String raw(JSONObject j) {
    String synced = j.optString("syncedLyrics", "");
    if (!synced.trim().isEmpty() && !j.isNull("lyricsfile")) {
      String words = Lyrics.fromLyricsfile(j.optString("lyricsfile", ""));
      if (!words.isEmpty() && LyricData.body(words).equals(LyricData.body(synced))) return words;
    }
    if (!synced.trim().isEmpty() && !synced.equals("null")) return synced;
    String plain = j.optString("plainLyrics", "");
    return plain.equals("null") ? "" : plain;
  }

  static boolean matches(JSONObject j, Library.Track track) {
    double duration = j.optDouble("duration", -1);
    return !j.optBoolean("instrumental")
        && artistMatches(track, j.optString("artistName"))
        && !LyricData.differentVersion(track, j.optString("trackName"), j.optString("albumName"))
        && (sameTitle(track.title, j.optString("trackName"), track.artist)
            || (!track.alias.isEmpty()
                && sameTitle(track.title, j.optString("trackName"), track.alias)))
        && Double.isFinite(duration)
        && duration > 0
        && track.duration > 0
        && Math.abs(duration - track.duration / 1000.0) <= 2.5;
  }

  static boolean artistMatches(Library.Track t, String artist) {
    return sameArtist(t.artist, artist)
        || (!t.alias.trim().isEmpty() && sameArtist(t.alias, artist));
  }

  static String remote(Library.Track track, Fetcher fetch) throws Exception {
    return LyricResolver.resolve(track, fetch);
  }

  /** @return songs in the form LRCLIB uses, without their lyrics */
  static JSONArray netease(String title, String artist, int page, Fetcher fetch) throws Exception {
    JSONObject answer = new JSONObject(fetch.get("https://" + Lyrics.NETEASE + "/api/cloudsearch/pc?type=1&limit=20&offset="
        + page * 20 + "&s=" + Lyrics.enc((title + " " + artist).trim())));
    JSONObject result = answer.optJSONObject("result");
    JSONArray songs = result == null ? null : result.optJSONArray("songs"), out = new JSONArray();
    for (int i = 0; songs != null && i < songs.length(); i++) {
      JSONObject song = songs.getJSONObject(i), album = song.optJSONObject("al");
      JSONArray people = song.optJSONArray("ar");
      List<String> names = new ArrayList<>();
      String known = "";
      for (int k = 0; people != null && k < people.length(); k++) {
        String name = people.getJSONObject(k).optString("name");
        names.add(name);
        if (known.isEmpty() && !artist.isEmpty() && sameArtist(artist, name)) known = name;
      }
      out.put(new JSONObject().put("id", song.optString("id")).put("trackName", song.optString("name"))
          .put("artistName", known.isEmpty() ? String.join(", ", names) : known)
          .put("albumName", album == null ? "" : album.optString("name"))
          .put("duration", song.optLong("dt") / 1000d).put("more", (page + 1) * 20 < result.optInt("songCount")));
    }
    return out;
  }

  private static final Pattern CREDIT = Pattern.compile(
      "(?m)^(?:\\s*\\[[^\\]]*\\])*\\s*(?:作词|作詞|作曲|编曲|編曲|制作人|词|曲|混音|母带|监制|出品)[^:：\\n]{0,12}[:：].*(?:\\n|$)|^\\{.*\\}\\s*(?:\\n|$)");

  static String neteaseLyrics(String id, Fetcher fetch) throws Exception {
    JSONObject words = new JSONObject(fetch.get("https://" + Lyrics.NETEASE + "/api/song/lyric?lv=-1&kv=-1&tv=-1&id=" + id))
        .optJSONObject("lrc");
    String raw = words == null || words.isNull("lyric") ? "" : CREDIT.matcher(words.optString("lyric")).replaceAll("");
    // Lines with a time and no words only mark a pause; before the first words they mean nothing.
    raw = raw.replaceFirst("^(?:\\s*\\[[^\\]]*\\]\\s*?(?:\\n|$))+", "").trim();
    return raw.contains("纯音乐") ? "" : raw;
  }

  static String bugsLyrics(String id, Fetcher fetch) throws Exception {
    for (String kind : new String[] {"T", "N"}) {
      String raw =
          new JSONObject(fetch.get("https://music.bugs.co.kr/player/lyrics/" + kind + "/" + id))
              .optString("lyrics", "");
      if (raw.trim().isEmpty() || raw.equals("null")) continue;
      if (kind.equals("T") && raw.contains("|")) {
        StringBuilder out = new StringBuilder();
        for (String row : raw.split("[＃#]")) {
          int p = row.indexOf('|');
          if (p < 0) continue;
          try {
            long ms = (long) (Double.parseDouble(row.substring(0, p).trim()) * 1000);
            out.append(
                String.format(
                    Locale.ROOT,
                    "[%02d:%02d.%02d]%s\n",
                    ms / 60000,
                    ms / 1000 % 60,
                    ms / 10 % 100,
                    Lyrics.html(row.substring(p + 1))));
          } catch (NumberFormatException ignored) {
          }
        }
        if (out.length() > 0) return out.toString();
      } else if (kind.equals("T") && !Lyrics.parse(raw).isEmpty()) return raw;
      else if (kind.equals("N"))
        return Lyrics.html(raw.replace("＃", "\n").replaceAll("(?i)<br\\s*/?>", "\n"));
    }
    throw new IOException("이 곡에 제공되는 가사가 없습니다");
  }

  static double bugsDuration(String id, Fetcher fetch) throws Exception {
    if (!id.matches("[0-9]+")) return 0;
    String detail = fetch.get("https://music.bugs.co.kr/track/" + id);
    String time = Lyrics.match("재생 시간</th>\\s*<td[^>]*>\\s*([0-9]+:[0-9]+)", detail);
    if (time.isEmpty()) return 0;
    String[] parts = time.split(":");
    return Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
  }

  static String searchBugs(Library.Track track, Fetcher fetch) throws Exception {
    // Title-only retry is important for bilingual artist names rejected by search.
    List<String> queries =
        Arrays.asList(track.title + " " + artists(track.artist).get(0), track.title);
    for (String query : queries)
      try {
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
        while (rows.find() && checked < 3) {
          String body = rows.group(2), id = rows.group(1);
          String title = Lyrics.match("track_title=\"([^\"]*)\"", body);
          String artist = Lyrics.match("artist_disp_nm=\"([^\"]*)\"", body);
          if (!sameTitle(track.title, title, track.artist) || !sameArtist(track.artist, artist))
            continue;
          checked++;
          double seconds = bugsDuration(id, fetch);
          if (seconds <= 0) continue;
          if (track.duration <= 0 || Math.abs(seconds - track.duration / 1000.0) > 2.5) continue;
          String raw = bugsLyrics(id, fetch);
          if (usable(raw, track) && !LyricData.rejected(track, "Bugs:" + id)) {
            track.match = Lyrics.Result.of("Bugs", id, title, artist, "", seconds, raw);
            return raw;
          }
        }
        if (checked > 0) break; // The right song was there; asking by title alone returns it again.
      } catch (Lyrics.HttpFailure e) {
        if (e.status != 404) throw e;
      } catch (InterruptedException | InterruptedIOException e) {
        throw e;
      } catch (Exception ignored) {
      }
    return null;
  }
}
