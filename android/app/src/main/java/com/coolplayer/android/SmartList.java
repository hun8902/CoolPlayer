package com.coolplayer.android;

import com.coolplayer.android.Library.Track;
import java.util.*;
import org.json.*;

/** A list described by its conditions, worked out again every time it is opened. */
final class SmartList {
  static final int NAME = 0, ARTIST = 1, ALBUM = 2, GENRE = 3, TAG = 4, STARS = 5, BPM_MIN = 6, BPM_MAX = 7,
      LONGEST = 8, REST_DAYS = 9, SHORTEST = 10, SORT = 11, MOST = 12, HEARTS = 13, SIZE = 14;
  static final String[] SORTS = {
    "제목 순", "최근에 넣은 순", "많이 들은 순", "오래 안 들은 순", "별점 높은 순", "날마다 다르게 섞기"
  };

  /** Stored as text in this order. Lists made before 3.3 have the first ten only. */
  final String[] v;
  private final String[][] words = new String[5][];
  private final int[] n = new int[SIZE];

  SmartList(String... values) {
    v = Arrays.copyOf(values, SIZE);
    for (int i = 0; i < SIZE; i++) {
      if (v[i] == null) v[i] = "";
      n[i] = Discovery.num(v[i]);
    }
    for (int i = ARTIST; i <= TAG; i++) {
      List<String> any = new ArrayList<>();
      for (String part : v[i].split(",")) if (!Studio.compact(part).isEmpty()) any.add(Studio.compact(part));
      words[i] = any.toArray(new String[0]);
    }
  }

  static SmartList parse(String saved) {
    try {
      JSONArray data = new JSONArray(saved);
      String[] v = new String[Math.min(SIZE, data.length())];
      for (int i = 0; i < v.length; i++) v[i] = data.optString(i);
      return new SmartList(v);
    } catch (JSONException e) {
      return null;
    }
  }

  String save() {
    return new JSONArray(Arrays.asList(v)).toString();
  }

  /** Any one of the words, separated by commas, is enough. */
  private boolean has(int field, String text) {
    if (words[field].length == 0) return true;
    String plain = Studio.compact(text);
    for (String word : words[field]) if (plain.contains(word)) return true;
    return false;
  }

  boolean matches(Track t, Listening.Row r, long now) {
    return !t.missing
        && t.rating >= n[STARS]
        && (n[HEARTS] == 0 || t.favorite)
        && r.bpm >= n[BPM_MIN]
        && (n[BPM_MAX] == 0 || r.bpm > 0 && r.bpm <= n[BPM_MAX])
        && (n[LONGEST] == 0 || t.duration <= n[LONGEST] * 1000L)
        && t.duration >= n[SHORTEST] * 1000L
        && (n[REST_DAYS] == 0 || r.last == 0 || now - r.last >= n[REST_DAYS] * 86400000L)
        && has(ARTIST, t.artist)
        && has(ALBUM, t.album)
        && has(GENRE, t.genre)
        && has(TAG, t.tags);
  }

  /** @param all in the order the songs were added */
  ArrayList<Track> select(List<Track> all, Listening.Report report, long now) {
    ArrayList<Track> out = new ArrayList<>();
    Map<Track, Integer> added = new IdentityHashMap<>();
    for (int i = 0; i < all.size(); i++) {
      Track t = all.get(i);
      Listening.Row row = report.rows.get(t.id);
      if (!matches(t, row == null ? new Listening.Row() : row, now)) continue;
      added.put(t, i);
      out.add(t);
    }
    Comparator<Track> order = Comparator.comparing((Track t) -> Studio.compact(t.title));
    switch (n[SORT]) {
      case 1:
        order = Comparator.comparingInt((Track t) -> -added.get(t));
        break;
      case 2:
        order = Comparator.comparingInt((Track t) -> -report.get(t.id).plays).thenComparing(order);
        break;
      case 3:
        order = Comparator.comparingLong((Track t) -> report.get(t.id).last).thenComparing(order);
        break;
      case 4:
        order = Comparator.comparingInt((Track t) -> -t.rating).thenComparing(order);
        break;
      case 5:
        Collections.shuffle(out, new Random(Math.floorDiv(now + TimeZone.getDefault().getOffset(now), 86400000L)));
        order = null;
        break;
      default:
        break;
    }
    if (order != null) out.sort(order);
    if (n[MOST] > 0 && out.size() > n[MOST]) out.subList(n[MOST], out.size()).clear();
    return out;
  }

  String describe(MainActivity a) {
    StringJoiner j = new StringJoiner(" · ");
    for (int i = ARTIST; i <= TAG; i++) if (words[i].length > 0) j.add(v[i].trim());
    if (n[STARS] > 0) j.add("★" + n[STARS] + "+");
    if (n[HEARTS] > 0) j.add(a.tr("즐겨찾기"));
    if (n[BPM_MIN] > 0 || n[BPM_MAX] > 0)
      j.add((n[BPM_MIN] > 0 ? n[BPM_MIN] : "") + "–" + (n[BPM_MAX] > 0 ? n[BPM_MAX] : "") + " BPM");
    if (n[SHORTEST] > 0 || n[LONGEST] > 0)
      j.add((n[SHORTEST] > 0 ? Library.time(n[SHORTEST] * 1000L) : "") + "–"
          + (n[LONGEST] > 0 ? Library.time(n[LONGEST] * 1000L) : ""));
    if (n[REST_DAYS] > 0) j.add(String.format(a.tr("%d일 안에 들은 곡 빼기"), n[REST_DAYS]));
    j.add(a.tr(SORTS[Math.min(SORTS.length - 1, n[SORT])]));
    if (n[MOST] > 0) j.add(String.format(a.tr("%d곡까지"), n[MOST]));
    return j.toString();
  }
}
