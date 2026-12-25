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

  static void show(Studio s) {
    show(s, "");
  }

  static void show(Studio s, String input) {
    MainActivity a = s.a;
    Panel panel = new Panel(a, "문장으로 곡 찾기");
    panel.note("듣고 싶은 음악을 말하듯이 적어 주세요. 기기 안에서만 찾습니다.");
    Panel.Field field = panel.text("찾을 내용", input).hint("2000년대 발라드 중 가사가 있는 곡 30분");
    field.rule(v -> {
      if (v.isEmpty()) return "찾을 내용을 입력해 주세요";
      try {
        new MusicQuery(v, 0);
        return null;
      } catch (IllegalArgumentException e) {
        return "알아듣지 못했습니다. 연도, 장르, 들은 때를 적거나 가수·제목을 큰따옴표로 묶어 주세요";
      }
    });
    a.space(panel.box, 10);
    Panel.Flow keys = new Panel.Flow(a);
    for (String example : new String[] {"비 오는 날 조용한 곡", "운전하면서 자주 들은 신나는 곡 1시간", "최근 한 달 동안 안 들은 즐겨찾기",
        "별점 4 이상 발라드"})
      keys.addView(a.button(example, () -> field.input.setText(example)));
    panel.view(keys);
    panel.note("가수나 제목은 큰따옴표로 묶어 주세요.");
    panel.show("찾기", () -> {
      MusicQuery query = new MusicQuery(field.text(), System.currentTimeMillis());
      List<Track> songs = new ArrayList<>(a.library.tracks);
      s.report(songs, r -> {
        long ms = query.select(songs, r);
        Panel found = new Panel(a, "이렇게 찾았습니다");
        found.note(query.summary.stream()
            .map(part -> String.format(a.tr((String) part[0]), Arrays.copyOfRange(part, 1, part.length)))
            .collect(java.util.stream.Collectors.joining(" · ")) + "\n\n" + String.format(a.tr("%d곡"), songs.size()) + " · "
            + Library.time(ms));
        found.also("다시 입력", () -> show(s, field.text()));
        found.show("결과 보기", () -> {
          s.preview(a.tr("문장으로 곡 찾기"), songs);
          return null;
        });
      });
      return null;
    });
  }
}
