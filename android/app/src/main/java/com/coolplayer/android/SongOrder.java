package com.coolplayer.android;

import com.coolplayer.android.Library.Track;
import java.util.*;

/** Every list in the app sorts through here, so an album plays in the same order everywhere. */
final class SongOrder {
  static final int TITLE = 0, ARTIST = 1, RECENT = 2, ALBUM = 3, LENGTH = 4, STARS = 5, YEAR = 6, NUMBER = 7;
  static final String[] NAMES = {
    "곡명순", "가수순", "최근 추가순", "앨범순", "길이순", "별점순", "연도순", "트랙 번호순"
  };
  private static final String[][] WAYS = {
    {"가나다순", "가나다 역순"}, {"가나다순", "가나다 역순"}, {"최근 곡 먼저", "오래된 곡 먼저"},
    {"가나다순", "가나다 역순"}, {"짧은 곡 먼저", "긴 곡 먼저"}, {"높은 별점 먼저", "낮은 별점 먼저"},
    {"오래된 연도 먼저", "최근 연도 먼저"}, {"첫 곡부터", "마지막 곡부터"}
  };

  static String[] ways(int sort) { return WAYS[sort]; }

  /** "3/12" is track 3; 0 when there is no number. */
  static int first(String value) {
    int n = 0, i = 0;
    String s = value.trim();
    while (i < s.length() && Character.isDigit(s.charAt(i)) && i < 7) n = n * 10 + Character.digit(s.charAt(i++), 10);
    return n;
  }

  static int disc(Track t) {
    int disc = first(t.disc), number = first(t.number);
    // The system catalogue stores disc 2, track 5 as 2005.
    return disc > 0 ? disc : number > 1000 ? number / 1000 : 1;
  }

  static int number(Track t) {
    int n = first(t.number);
    if (n > 1000) n %= 1000;
    return n == 0 ? Integer.MAX_VALUE : n;
  }

  static String file(Track t) {
    String path = t.mediaDocument.isEmpty() ? t.uri : t.mediaDocument;
    try {
      path = android.net.Uri.decode(path);
    } catch (RuntimeException ignored) {
    }
    return path.substring(path.lastIndexOf('/') + 1);
  }

  /** "2 song" comes before "10 song". */
  static int natural(String a, String b) {
    int i = 0, j = 0;
    while (i < a.length() && j < b.length()) {
      char x = a.charAt(i), y = b.charAt(j);
      if (Character.isDigit(x) && Character.isDigit(y)) {
        int p = i, q = j;
        while (p < a.length() && Character.isDigit(a.charAt(p))) p++;
        while (q < b.length() && Character.isDigit(b.charAt(q))) q++;
        String m = a.substring(i, p).replaceFirst("^0+(?=.)", ""), n = b.substring(j, q).replaceFirst("^0+(?=.)", "");
        int c = m.length() != n.length() ? Integer.compare(m.length(), n.length()) : m.compareTo(n);
        if (c != 0) return c;
        i = p;
        j = q;
        continue;
      }
      int c = Character.compare(Character.toLowerCase(x), Character.toLowerCase(y));
      if (c != 0) return c;
      i++;
      j++;
    }
    return Integer.compare(a.length() - i, b.length() - j);
  }

  static final Comparator<Track> IN_ALBUM = Comparator.comparingInt(SongOrder::disc)
      .thenComparingInt(SongOrder::number)
      .thenComparing(SongOrder::file, SongOrder::natural)
      .thenComparingLong(t -> t.startMs);

  private static final Comparator<String> WORDS = SongOrder::natural;

  /** {@code songs} arrives in the order it was added to the library. */
  static void sort(List<Track> songs, int sort, boolean reversed) {
    Comparator<Track> by;
    switch (sort) {
      case ARTIST: by = Comparator.comparing((Track t) -> t.artist, WORDS).thenComparing(Track::albumLabel, WORDS).thenComparing(IN_ALBUM); break;
      case ALBUM: by = Comparator.comparing(Track::albumLabel, WORDS).thenComparing(IN_ALBUM); break;
      case LENGTH: by = Comparator.comparingLong(t -> t.duration); break;
      case STARS: by = Comparator.comparingInt((Track t) -> -t.rating); break;
      case YEAR: by = Comparator.comparing((Track t) -> t.year.isEmpty() ? "9999" : t.year, WORDS).thenComparing(Track::albumLabel, WORDS).thenComparing(IN_ALBUM); break;
      case NUMBER: by = IN_ALBUM; break;
      case RECENT:
        if (!reversed) Collections.reverse(songs);
        return;
      default: by = Comparator.comparing((Track t) -> t.title, WORDS);
    }
    songs.sort(reversed ? by.reversed() : by);
  }

  /** The heading a name belongs under in the quick index: ㄱ, A, あ, 漢 or #. */
  static String section(String name) {
    for (int i = 0; i < name.length(); i++) {
      char c = name.charAt(i);
      if (Character.isWhitespace(c) || "\"'([{<‘“".indexOf(c) >= 0) continue;
      if (c >= '가' && c <= '힣') return "ㄱㄱㄴㄷㄷㄹㅁㅂㅂㅅㅅㅇㅈㅈㅊㅋㅌㅍㅎ".charAt((c - '가') / 588) + "";
      if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z') return Character.toUpperCase(c) + "";
      if (c >= 0x3040 && c <= 0x30ff) return "あ";
      if (c >= 0x4e00 && c <= 0x9fff) return "漢";
      return "#";
    }
    return "#";
  }

  // ---- albums ----

  static final String NO_ALBUM = "앨범 없음", MANY = "여러 가수";

  /**
   * Songs of one album stay together even when guests change the artist or the year from song to song.
   * Without an album artist, only songs lying in the same folder are taken for one album.
   */
  static void shelve(List<Track> songs) {
    Map<String, List<Track>> groups = new HashMap<>();
    for (Track t : songs) {
      t.shelf = "";
      if (t.album.isEmpty() || t.album.equals(NO_ALBUM)) continue;
      String where = t.albumArtist.isEmpty() ? "in\n" + Studio.folder(t) : "by\n" + t.albumArtist;
      groups.computeIfAbsent(t.album + "\n" + where, k -> new ArrayList<>()).add(t);
    }
    for (List<Track> group : groups.values()) {
      if (group.size() < 2) continue;
      String label = group.get(0).albumLabel();
      boolean same = true;
      for (Track t : group) same &= t.albumLabel().equals(label);
      if (same) continue;
      Track one = group.get(0);
      String who = one.albumArtist.isEmpty() ? usual(group, true) : one.albumArtist, year = usual(group, false);
      String shelf = one.album + " · " + who + (year.isEmpty() ? "" : " · " + year);
      for (Track t : group) t.shelf = shelf;
    }
  }

  /** The label for people: the words this app put in itself follow the language of the app. */
  static String shown(android.content.Context c, String label) {
    String[] parts = label.split(" · ", -1);
    for (int i = 0; i < parts.length; i++)
      if (parts[i].equals(NO_ALBUM) || parts[i].equals(MANY)) parts[i] = AppLanguage.text(c, parts[i]);
    return String.join(" · ", parts);
  }

  private static String usual(List<Track> group, boolean artist) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    for (Track t : group) {
      String value = artist ? t.artist : t.year;
      if (!value.isEmpty()) counts.merge(value, 1, Integer::sum);
    }
    String best = "";
    int most = 0;
    for (Map.Entry<String, Integer> e : counts.entrySet())
      if (e.getValue() > most) { best = e.getKey(); most = e.getValue(); }
    return artist && most * 2 < group.size() ? MANY : best;
  }

  static TreeMap<String, List<Track>> albums(List<Track> songs) {
    TreeMap<String, List<Track>> albums = new TreeMap<>(SongOrder::natural);
    for (Track t : songs) albums.computeIfAbsent(t.albumLabel(), k -> new ArrayList<>()).add(t);
    for (List<Track> album : albums.values()) album.sort(IN_ALBUM);
    return albums;
  }
}
