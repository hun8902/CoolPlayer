package com.coolplayer.android;

import com.coolplayer.android.Library.Track;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.regex.*;

/** A small offline Korean query grammar. Show all inferred filters before playback. */
final class MusicQuery {
  final List<BiPredicate<Track, Listening.Row>> filters = new ArrayList<>();
  final List<String> summary = new ArrayList<>();
  long limit;
  boolean drive, popular;

  void add(String name, BiPredicate<Track, Listening.Row> predicate) {
    summary.add(name);
    filters.add(predicate);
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

  MusicQuery(String text, long now) {
    if (text.length() > 300) throw new IllegalArgumentException();
    String q = Studio.compact(text);
    Matcher keywords = Pattern.compile("\"([^\"]+)\"").matcher(q);
    while (keywords.find()) {
      String word = keywords.group(1);
      add(
          "‘" + word + "’",
          (t, r) ->
              Studio.compact(
                      t.artist + " " + t.alias + " " + t.title + " " + t.album + " " + t.tags)
                  .contains(word));
    }
    q = keywords.replaceAll("").replace("목록", "").replace("기록", "");
    int year = number(q, "((?:19|20)[0-9]{2})년");
    if (year > 0) {
      int end = year + (q.contains(year + "년대") ? 9 : 0);
      add(
          year == end ? year + "년" : year + "년대",
          (t, r) -> {
            int release = number(t.year, "^([0-9]{4})");
            return release >= year && release <= end;
          });
    }
    if (q.contains("가사없") || q.contains("가사가없")) add("가사 없음", (t, r) -> t.lyrics.trim().isEmpty());
    else if (q.contains("가사")) add("가사 있음", (t, r) -> !t.lyrics.trim().isEmpty());
    if (q.contains("즐겨찾기") || q.contains("좋아요")) add("즐겨찾기", (t, r) -> t.favorite);
    int stars = number(q, "별점([1-5])");
    if (stars > 0) add("★" + stars + " 이상", (t, r) -> t.rating >= stars);
    if (q.contains("조용") || q.contains("잔잔"))
      add(
          "90 BPM 이하 또는 차분한 태그",
          (t, r) -> (r.bpm > 0 && r.bpm <= 90) || t.tags.contains("잔잔") || t.tags.contains("조용"));
    if (q.contains("신나") || q.contains("신난"))
      add("115 BPM 이상 또는 신나는 태그", (t, r) -> r.bpm >= 115 || t.tags.contains("신나"));
    if (q.contains("비오는") || q.contains("비가오는"))
      add(
          "비·장마 태그",
          (t, r) ->
              Studio.compact(t.tags).matches(".*(비오는|비내리|장마|비올때|rain).*")
                  || Arrays.asList(Studio.compact(t.tags).split(",")).contains("비"));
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
            aliases[0],
            (t, r) -> {
              String genre = Studio.compact(t.genre + "," + t.tags);
              return Arrays.stream(aliases).anyMatch(genre::contains);
            });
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
        add("최근 " + days + "일 제외", (t, r) -> r.last == 0 || now - r.last >= days * 86400000L);
      else add("미재생", (t, r) -> r.last == 0 && r.plays == 0);
    }
    drive = q.contains("운전") || q.contains("차량") || q.contains("드라이브");
    if (drive) add("차량 재생 기록", (t, r) -> r.drive > 0);
    popular = q.contains("자주") || q.contains("많이들");
    if (popular) summary.add(drive ? "차량 재생순" : "재생 횟수순");
    int minutes =
        number(
                    q.replace("한시간", "1시간").replace("두시간", "2시간").replace("세시간", "3시간"),
                    "([0-9]{1,3})시간")
                * 60
            + number(q, "([0-9]{1,4})분");
    if (minutes > 0) {
      limit = minutes * 60000L;
      summary.add(minutes + "분 이내");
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

  static void show(Studio s) {
    show(s, "");
  }

  static void show(Studio s, String input) {
    MainActivity a = s.a;
    s.form(
        "문장 검색 · 기기에서 해석",
        new String[] {"예시  2000년대 발라드 중 가사가 있는 곡 30분\n가수·제목·태그는 큰따옴표로 묶으세요."},
        new String[] {input},
        v -> {
          try {
            MusicQuery query = new MusicQuery(v[0], System.currentTimeMillis());
            List<Track> songs = new ArrayList<>(a.library.tracks);
            s.report(
                songs,
                r -> {
                  long ms = query.select(songs, r);
                  new SheetDialog.Builder(a)
                      .setTitle("인식한 조건")
                      .setMessage(
                          String.join(" · ", query.summary)
                              + "\n\n"
                              + songs.size()
                              + "곡 · "
                              + Library.time(ms)
                              + "\n표시된 조건만 적용했습니다.")
                      .setPositiveButton("결과 보기", (d, w) -> s.preview("문장 검색", songs))
                      .setNeutralButton("다시 입력", (d, w) -> show(s, v[0]))
                      .setNegativeButton("닫기", null)
                      .show();
                });
          } catch (IllegalArgumentException e) {
            a.toast("연도, 장르, 재생 기간 또는 따옴표로 묶은 검색어를 입력하세요.");
          }
        });
  }
}
