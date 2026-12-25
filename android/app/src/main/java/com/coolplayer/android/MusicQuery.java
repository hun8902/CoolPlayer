package com.coolplayer.android;

import com.coolplayer.android.Library.Track;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.regex.*;

/** A small offline Korean query grammar. Show all inferred filters before playback. */
final class MusicQuery {
  final List<BiPredicate<Track, Listening.Row>> filters = new ArrayList<>();
  final List<Object[]> summary = new ArrayList<>();
  long limit;
  boolean drive, popular;

  void add(BiPredicate<Track, Listening.Row> predicate, String format, Object... values) {
    note(format, values);
    filters.add(predicate);
  }

  private void note(String format, Object... values) {
    Object[] part = new Object[values.length + 1];
    part[0] = format;
    System.arraycopy(values, 0, part, 1, values.length);
    summary.add(part);
  }

  static int number(String text, String regex) {
    Matcher match = Pattern.compile(regex).matcher(text);
    return match.find() ? Integer.parseInt(match.group(1)) : 0;
  }

  boolean matches(Track track, Listening.Row row) {
    if (track.missing) return false;
    for (BiPredicate<Track, Listening.Row> f : filters) if (!f.test(track, row)) return false;
    return true;
  }

  /** What the words ask for, or null when they are only a name. */
  static MusicQuery of(String words) {
    try {
      return new MusicQuery(words, System.currentTimeMillis());
    } catch (IllegalArgumentException onlyAName) {
      return null;
    }
  }

  MusicQuery(String text, long now) {
    if (text.length() > 300) throw new IllegalArgumentException();
    String q = Studio.compact(text);
    Matcher keywords = Pattern.compile("\"([^\"]+)\"").matcher(q);
    while (keywords.find()) {
      String word = keywords.group(1);
      add(
          (t, r) ->
              Studio.compact(
                      t.artist + " " + t.alias + " " + t.title + " " + t.album + " " + t.tags)
                  .contains(word),
          "‘%s’", word);
    }
    q = keywords.replaceAll("").replace("목록", "").replace("기록", "");
    // "90년대" and "00년대" as people say them.
    Matcher decade = Pattern.compile("(?<![0-9])([0-9])0년대").matcher(q);
    if (decade.find()) q = decade.replaceFirst((Integer.parseInt(decade.group(1)) < 4 ? "20" : "19") + "$10년대");
    int year = number(q, "((?:19|20)[0-9]{2})년");
    if (year > 0) {
      int end = year + (q.contains(year + "년대") ? 9 : 0);
      add(
          (t, r) -> {
            int release = number(t.year, "^([0-9]{4})");
            return release >= year && release <= end;
          },
          year == end ? "%d년" : "%d년대", year);
    }
    if (q.contains("가사없") || q.contains("가사가없")) add((t, r) -> LyricData.missing(t), "가사 없음");
    else if (q.contains("가사")) add((t, r) -> !t.lyrics.trim().isEmpty(), "가사 있음");
    if (q.contains("즐겨찾기") || q.contains("좋아요")) add((t, r) -> t.favorite, "즐겨찾기");
    int stars = number(q, "별점([1-5])");
    if (stars > 0) add((t, r) -> t.rating >= stars, "★%d 이상", stars);
    if (q.contains("조용") || q.contains("잔잔"))
      add(
          (t, r) -> (r.bpm > 0 && r.bpm <= 90) || t.tags.contains("잔잔") || t.tags.contains("조용"),
          "90 BPM 이하 또는 차분한 태그");
    if (q.contains("신나") || q.contains("신난"))
      add((t, r) -> r.bpm >= 115 || t.tags.contains("신나"), "115 BPM 이상 또는 신나는 태그");
    if (q.contains("비오는") || q.contains("비가오는"))
      add(
          (t, r) ->
              Studio.compact(t.tags).matches(".*(비오는|비내리|장마|비올때|rain).*")
                  || Arrays.asList(Studio.compact(t.tags).split(",")).contains("비"),
          "비·장마 태그");
    for (String genres :
        new String[] {
          "발라드|ballad",
          "힙합|hiphop|hip-hop",
          "재즈|jazz",
          "클래식|classical",
          "록|rock",
          "댄스|dance",
          "팝|pop",
          "인디|indie",
          "트로트|trot"
        }) {
      String[] aliases = genres.split("\\|");
      if (Arrays.stream(aliases).anyMatch(q::contains)) {
        add(
            (t, r) -> {
              String genre = Studio.compact(t.genre + "," + t.tags);
              return Arrays.stream(aliases).anyMatch(genre::contains);
            },
            aliases[0]);
        break;
      }
    }
    if (q.contains("안들")
        || q.contains("안듣")
        || q.contains("않은")
        || q.contains("않았")
        || q.contains("못들")
        || q.contains("미재생")) {
      int days = q.contains("한달") ? 30 : q.contains("일주일") ? 7 : number(q, "([0-9]{1,3})일");
      if (days > 0)
        add((t, r) -> r.last == 0 || now - r.last >= days * 86400000L, "최근 %d일 제외", days);
      else add((t, r) -> r.last == 0 && r.plays == 0, "미재생");
    }
    drive = q.contains("운전") || q.contains("차량") || q.contains("드라이브");
    if (drive) add((t, r) -> r.drive > 0, "차량 재생 기록");
    popular = q.contains("자주") || q.contains("많이들");
    if (popular) note(drive ? "차량 재생순" : "재생 횟수순");
    int minutes =
        number(
                    q.replace("한시간", "1시간").replace("두시간", "2시간").replace("세시간", "3시간"),
                    "([0-9]{1,3})시간")
                * 60
            + number(q, "([0-9]{1,4})분");
    if (minutes > 0) {
      limit = minutes * 60000L;
      note("%d분 이내", minutes);
    }
    if (summary.isEmpty()) throw new IllegalArgumentException();
  }

  long select(List<Track> tracks, Listening.Report report) {
    tracks.removeIf(t -> !matches(t, report.get(t.id)));
    if (popular || drive)
      tracks.sort(
          Comparator.comparingInt(
                  (Track t) -> drive ? report.get(t.id).drive : report.get(t.id).plays)
              .reversed());
    long total = 0;
    for (Iterator<Track> it = tracks.iterator(); it.hasNext(); ) {
      long duration = it.next().duration;
      if (limit > 0 && (duration <= 0 || duration > limit - total)) it.remove();
      else total += Math.max(0, duration);
    }
    return total;
  }

  String describe(MainActivity a) {
    return summary.stream()
        .map(part -> String.format(a.tr((String) part[0]), Arrays.copyOfRange(part, 1, part.length)))
        .collect(java.util.stream.Collectors.joining(" · "));
  }

  static void run(Studio s, String words) {
    MusicQuery query = new MusicQuery(words, System.currentTimeMillis());
    List<Track> songs = new ArrayList<>(s.a.library.tracks);
    s.report(songs, r -> {
      query.select(songs, r);
      s.preview(query.describe(s.a), songs);
    });
  }
}
