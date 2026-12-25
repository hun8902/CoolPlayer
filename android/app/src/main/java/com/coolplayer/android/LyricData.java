package com.coolplayer.android;

import com.coolplayer.android.Library.Track;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;
import org.json.*;

/** All decisions concern search metadata, never the name shown in the user's library. */
final class LyricData {
  static final Pattern STAMP = Pattern.compile("\\[(\\d{1,9}):([0-5]\\d)(?:[.:](\\d{1,3}))?\\]");
  /** The time of one word inside a line, in either of the two ways it is written. */
  static final Pattern WORD = Pattern.compile("[<\\[](\\d{1,3}):([0-5]\\d)(?:[.:](\\d{1,3}))?[>\\]]");
  static final Pattern META =
      Pattern.compile("(?i)^\\[(ar|al|ti|by|re|ve|offset|length|au|la|tool|id):[^\\]]*\\]$");
  static final Pattern MALFORMED = Pattern.compile("^\\[\\d+:[^\\]]*\\]");
  static final String NONE = "가사 없음",
      PLAIN = "시간 없는 가사",
      PART = "일부 시간 누락",
      BAD = "시간 오류",
      SYNC = "시간 가사",
      INST = "연주곡";

  static String display(String type) {
    if (PLAIN.equals(type)) return "싱크 없음";
    if (PART.equals(type)) return "일부 줄에 시간 없음";
    if (BAD.equals(type)) return "싱크 오류";
    if (SYNC.equals(type)) return "싱크 가사";
    return type;
  }

  static final class Quality {
    String type, reason = "";
    int timed, plain;

    boolean valid() {
      return SYNC.equals(type);
    }

    String label() {
      return display(type)
          + (timed > 0 ? " · " + timed + "줄" : "")
          + (reason.isEmpty() ? "" : " · " + reason);
    }
  }

  static Quality inspect(String raw, long duration) {
    Quality q = new Quality();
    if (raw == null || raw.trim().isEmpty()) {
      q.type = NONE;
      return q;
    }
    long prior = -1;
    HashSet<Long> marks = new HashSet<>();
    for (String s : raw.split("\\r?\\n")) {
      s = s.trim();
      if (s.isEmpty() || META.matcher(s).matches()) continue;
      Matcher m = STAMP.matcher(s);
      if (!m.find()) {
        if (MALFORMED.matcher(s).find()) q.reason = "시간 형식";
        q.plain++;
        continue;
      }
      long first = stamp(m);
      if (first < prior) q.reason = "시간 역순";
      prior = first;
      String body = STAMP.matcher(s).replaceAll("").trim();
      if (body.isEmpty()) continue;
      int end = m.start();
      do {
        if (!s.substring(end, m.start()).trim().isEmpty()) break; // Word times follow.
        end = m.end();
        long ms = stamp(m);
        if (!marks.add(ms)) q.reason = "중복 시각";
        q.timed++;
      } while (m.find());
    }
    List<Lyrics.Line> parsed = Lyrics.parse(raw);
    if (!parsed.isEmpty() && duration > 0 && parsed.get(parsed.size() - 1).time > duration + 1200)
      q.reason = "재생 길이 초과";
    if (q.timed > 0 && parsed.isEmpty()) q.reason = "시간 해석 실패";
    if (q.timed == 0 && q.plain == 0) q.reason = "본문 없음";
    if (q.timed == 1 && duration > 30000 && q.plain == 0) q.reason = "시각 1개";
    q.type = !q.reason.isEmpty() ? BAD : q.timed == 0 ? PLAIN : q.plain > 0 ? PART : SYNC;
    return q;
  }

  static long stamp(Matcher m) {
    String part = m.group(3);
    return Long.parseLong(m.group(1)) * 60000
        + Long.parseLong(m.group(2)) * 1000
        + (part == null ? 0 : Long.parseLong((part + "00").substring(0, 3)));
  }

  static String norm(String s) {
    return Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFKC)
        .toLowerCase(Locale.ROOT)
        .replaceAll("[^\\p{L}\\p{N}]", "");
  }

  static String body(String raw) {
    StringBuilder b = new StringBuilder();
    for (String line : raw.split("\\r?\\n"))
      if (!META.matcher(line.trim()).matches()) b.append(WORD.matcher(STAMP.matcher(line).replaceAll("")).replaceAll(""));
    return norm(b.toString());
  }

  static String state(Track t) {
    return instrumental(t) ? INST : inspect(t.lyrics, t.duration).type;
  }

  static boolean flagged(Track t, String flag) {
    return t.lyricState.contains("|" + flag + "|");
  }

  static void flag(Track t, String flag, boolean on) {
    String s = "|" + flag + "|";
    t.lyricState = t.lyricState.replace(s, "") + (on ? s : "");
  }

  static boolean locked(Track t) {
    return flagged(t, "lock");
  }

  static boolean instrumental(Track t) {
    return flagged(t, "inst")
        || (!flagged(t, "vocal") && LyricsAuto.versions(t.title).contains("instrumental"));
  }

  static boolean missing(Track t) {
    return !instrumental(t) && t.lyrics.trim().isEmpty();
  }

  static boolean protectedSong(Track t) {
    return locked(t) || instrumental(t) || t.missing;
  }

  static boolean same(Track t, Track x) {
    return t != null
        && x != null
        && t.id.equals(x.id)
        && t.uri.equals(x.uri)
        && t.title.equals(x.title)
        && t.artist.equals(x.artist)
        && t.album.equals(x.album)
        && t.duration == x.duration
        && t.startMs == x.startMs
        && t.endMs == x.endMs
        && t.missing == x.missing
        && t.fileStamp.equals(x.fileStamp)
        && t.fingerprint.equals(x.fingerprint)
        && t.lyrics.equals(x.lyrics)
        && t.syncLyrics.equals(x.syncLyrics)
        && t.alias.equals(x.alias)
        && t.lyricState.equals(x.lyricState)
        && t.lyricUri.equals(x.lyricUri)
        && t.lyricSource.equals(x.lyricSource)
        && t.lyricRejected.equals(x.lyricRejected)
        && t.lyricBatch.equals(x.lyricBatch)
        && t.lyricSearchTitle.equals(x.lyricSearchTitle)
        && t.lyricArtist.equals(x.lyricArtist)
        && t.lyricRecording.equals(x.lyricRecording);
  }

  static String signature(Track t) {
    return FolderSync.signature(
        new org.json.JSONArray(
                Arrays.asList(
                    t.id,
                    t.uri,
                    t.title,
                    t.artist,
                    t.album,
                    t.duration,
                    t.startMs,
                    t.endMs,
                    t.fileStamp,
                    t.fingerprint,
                    t.alias,
                    t.lyricState,
                    t.lyricUri,
                    t.lyricSource,
                    t.lyricBatch,
                    t.lyricSearchTitle,
                    t.lyricArtist,
                    t.lyricRecording,
                    t.lyricRejected,
                    t.syncLyrics,
                    t.missing,
                    FolderSync.signature(t.lyrics)))
            .toString());
  }

  static void copyInfo(Track from, Track to) {
    to.lyricState = from.lyricState;
    to.lyricSearchTitle = from.lyricSearchTitle;
    to.lyricArtist = from.lyricArtist;
    to.lyricRejected = from.lyricRejected;
    to.lyricSource = from.lyricSource;
    to.lyricBatch = from.lyricBatch;
    to.lyricRecording = from.lyricRecording;
    to.invalidate();
  }

  static boolean rejected(Track t, String key) {
    return !key.isEmpty() && t.lyricRejected.contains("|" + key + "|");
  }

  static String key(String raw) {
    return "body:" + FolderSync.signature(body(raw));
  }

  static void reject(Track t, String key) {
    if (!key.isEmpty() && !rejected(t, key)) t.lyricRejected += "|" + key + "|";
  }

  static boolean differentVersion(Track t, String title, String album) {
    return !version(t.title, t.album).equals(version(title, album));
  }

  static String version(String title, String album) {
    String s = LyricsAuto.versions(title);
    if (firstTake(title + " " + album) && !s.contains("firsttake")) s += "/firsttake";
    return s;
  }

  static boolean firstTake(String s) {
    return norm(s).contains("thefirsttake");
  }

  static String clean(String title) {
    return title
        .replaceFirst("(?i)^\\s*(?:\\d{1,3}[.)_-]\\s+|\\d{1,3}\\s+-\\s+)", "")
        .replaceFirst(
            "(?i)\\s*\\[(?:official (?:music )?video|mv|official"
                + " audio|lyrics?|가사|\\d{3,4}p)\\]\\s*$",
            "")
        .trim();
  }

  static Track query(Track source) {
    Track t = source.copy();
    t.title = clean(t.title);
    String[] split = t.title.split("\\s+[-–—]\\s+", 2);
    if (split.length == 2
        && !split[1].trim().isEmpty()
        && (LyricsAuto.artists(t.artist).isEmpty() || LyricsAuto.sameArtist(split[0], t.artist))) {
      t.artist = split[0].trim();
      t.title = split[1].trim();
    }
    if (LyricsAuto.artists(t.artist).isEmpty()
        && !t.albumArtist.isEmpty()
        && !norm(t.albumArtist).equals("variousartists")) t.artist = t.albumArtist;
    if (LyricsAuto.artists(t.artist).isEmpty() && !t.alias.isEmpty()) t.artist = t.alias;
    if (!t.lyricArtist.isEmpty()) t.artist = t.lyricArtist;
    if (!t.lyricSearchTitle.isEmpty()) t.title = t.lyricSearchTitle;
    if (firstTake(t.album) && !firstTake(t.title)) {
      String base = t.album.replaceFirst("(?i)\\s*[-(]\\s*from .*the first take.*", "").trim();
      if (!base.isEmpty() && LyricsAuto.sameTitle(t.title, base, t.artist))
        t.title = t.album.replaceFirst("(?i) - single$", "");
    }
    return t;
  }

  static boolean near(String a, String b) {
    a = norm(a);
    b = norm(b);
    if (Math.min(a.length(), b.length()) < 5
        || Math.max(a.length(), b.length()) > 100
        || Math.abs(a.length() - b.length()) > 2) return false;
    int[] prev = new int[b.length() + 1];
    for (int j = 0; j < prev.length; j++) prev[j] = j;
    for (int i = 1; i <= a.length(); i++) {
      int[] next = new int[prev.length];
      next[0] = i;
      for (int j = 1; j < prev.length; j++)
        next[j] =
            Math.min(
                Math.min(next[j - 1], prev[j]) + 1,
                prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
      prev = next;
    }
    return prev[b.length()] <= (Math.max(a.length(), b.length()) >= 9 ? 2 : 1);
  }
}
