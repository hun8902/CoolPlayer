package com.coolplayer.android;

import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.util.*;
import org.json.*;

final class Discovery {
  final MainActivity a;
  final Studio s;

  Discovery(Studio studio) {
    a = studio.a;
    s = studio;
  }

  void show() {
    s.menu(
        "내 음악 분석",
        Studio.parts("새 스마트 목록|저장된 규칙|개인 라디오|기간별 청취 통계|이퀄라이저|문장 검색 · 시간 맞춤"),
        i -> {
          if (i == 0) rule("", new String[] {"", "", "", "", "", "", "", "", "", ""});
          if (i == 1) {
            List<String> keys = new ArrayList<>();
            for (String k : s.prefs().getAll().keySet())
              if (k.startsWith("studio.rule.")) keys.add(k.substring(12));
            s.menu(
                "저장된 규칙",
                keys.toArray(new String[0]),
                n -> {
                  String name = keys.get(n);
                  s.menu(
                      name,
                      Studio.parts("새로 계산|수정|삭제"),
                      op -> {
                        if (op == 2) {
                          s.put("rule." + name, "");
                          return;
                        }
                        try {
                          JSONArray data = new JSONArray(s.get("rule." + name));
                          String[] values = new String[10];
                          for (int j = 0; j < 10; j++) values[j] = data.getString(j);
                          if (op == 0) run(values);
                          else rule(name, values);
                        } catch (Exception e) {
                          a.toast("규칙을 확인하세요");
                        }
                      });
                });
          }
          if (i == 2) radio();
          if (i == 3) s.menu("기간 선택", Studio.parts("오늘|최근 7일|이번 달|올해|작년 오늘|전체"), this::period);
          if (i == 4) a.audioPanel.equalizer();
          if (i == 5) MusicQuery.show(s);
        });
  }

  void rule(String name, String[] values) {
    s.form(
        "조건을 비우면 제한 없음",
        Studio.parts("목록 이름|아티스트|앨범|장르|태그|최소 별점|최소 BPM|최대 BPM|최대 길이 (초)|최근 N일 재생곡 제외"),
        values,
        v -> {
          try {
            if (v[0].isEmpty()) throw new IllegalArgumentException();
            for (int j = 5; j < v.length; j++)
              if (!v[j].matches("\\d{0,6}")) throw new IllegalArgumentException();
            if (num(v[5]) > 5 || num(v[7]) > 0 && num(v[6]) > num(v[7]))
              throw new IllegalArgumentException();
            if (!v[0].equals(name) && !s.get("rule." + v[0]).isEmpty()) {
              a.toast("이미 사용 중인 이름입니다");
              return;
            }
            if (!name.isEmpty() && !name.equals(v[0])) s.put("rule." + name, "");
            s.put("rule." + v[0], new JSONArray(Arrays.asList(v)).toString());
            run(v);
          } catch (IllegalArgumentException e) {
            a.toast("목록 이름과 숫자 조건을 확인하세요");
          }
        });
  }

  static int num(String v) {
    return v.matches("\\d{1,6}") ? Integer.parseInt(v) : 0;
  }

  static boolean matches(Track t, Listening.Row r, String[] v, long now) {
    return !t.missing
        && Studio.compact(t.artist).contains(Studio.compact(v[1]))
        && Studio.compact(t.album).contains(Studio.compact(v[2]))
        && Studio.compact(t.genre).contains(Studio.compact(v[3]))
        && Studio.compact(t.tags).contains(Studio.compact(v[4]))
        && t.rating >= num(v[5])
        && r.bpm >= num(v[6])
        && (num(v[7]) == 0 || r.bpm > 0 && r.bpm <= num(v[7]))
        && (num(v[8]) == 0 || t.duration <= num(v[8]) * 1000L)
        && (num(v[9]) == 0 || r.last == 0 || now - r.last >= num(v[9]) * 86400000L);
  }

  void run(String[] v) {
    List<Track> all = new ArrayList<>(a.library.tracks);
    s.report(
        all,
        r -> {
          long now = System.currentTimeMillis();
          all.removeIf(t -> !matches(t, r.get(t.id), v, now));
          s.preview(v[0], all);
        });
  }

  void radio() {
    Track seed = a.current();
    if (seed == null) {
      a.toast("라디오의 기준이 될 곡을 재생하세요");
      return;
    }
    List<Track> songs = new ArrayList<>(a.library.tracks);
    s.menu(
        seed.title,
        Studio.parts("비슷한 음악|아직 안 들은 비슷한 음악|같은 가수의 숨은 곡|선호한 곡의 다른 버전|최근에 잊은 곡|지금 시간대에 듣던 곡"),
        type ->
            s.report(
                songs,
                r -> {
                  long now = System.currentTimeMillis();
                  if (type == 0 || type == 1) {
                    if (type == 1) songs.removeIf(t -> r.get(t.id).plays > 0);
                    songs.removeIf(t -> t.missing);
                    s.preview("개인 라디오", r.mix(songs, 6, seed, now));
                    return;
                  }
                  if (type == 4) {
                    s.preview("다시 듣기", r.mix(songs, 2, seed, now));
                    return;
                  }
                  Set<String> favoriteVersions = new HashSet<>();
                  for (Track t : songs) if (t.favorite) favoriteVersions.add(Studio.version(t));
                  songs.removeIf(
                      t ->
                          t.missing
                              || t == seed
                              || switch (type) {
                                case 2 -> !t.artist.equalsIgnoreCase(seed.artist);
                                case 3 ->
                                    t.favorite || !favoriteVersions.contains(Studio.version(t));
                                default -> r.get(t.id).slot <= 0;
                              });
                  songs.sort(
                      Comparator.comparingInt(
                          t -> type == 5 ? -r.get(t.id).slot : r.get(t.id).plays));
                  s.preview("개인 라디오", songs);
                }));
  }

  static String cell(String v) {
    v = v.replace("\n", " ").replace("\r", " ");
    if (!v.trim().isEmpty() && "=+-@".indexOf(v.trim().charAt(0)) >= 0) v = "'" + v;
    return "\"" + v.replace("\"", "\"\"") + "\"";
  }

  static int day(Calendar date) {
    return date.get(Calendar.YEAR) * 1000 + date.get(Calendar.DAY_OF_YEAR);
  }

  void period(int type) {
    Calendar from = Calendar.getInstance();
    int last = day(from);
    switch (type) {
      case 1:
        from.add(Calendar.DATE, -6);
        break;
      case 2:
        from.set(Calendar.DAY_OF_MONTH, 1);
        break;
      case 3:
        from.set(Calendar.DAY_OF_YEAR, 1);
        break;
      case 4:
        from.add(Calendar.YEAR, -1);
        last = day(from);
        break;
    }
    int start = type == 5 ? 0 : day(from), end = last;
    List<Track> songs = new ArrayList<>(a.library.tracks);
    Listening.io.execute(
        () -> {
          try {
            Listening.Report r = Listening.read(a, songs, System.currentTimeMillis(), start, end);
            songs.removeIf(t -> r.get(t.id).ms == 0);
            songs.sort(Comparator.comparingLong((Track t) -> r.get(t.id).ms).reversed());
            Map<String, Long> artists = new HashMap<>();
            StringBuilder csv =
                new StringBuilder("\ufefftitle,artist,album,plays,complete,skips,seconds\n");
            for (Track t : songs) {
              Listening.Row v = r.get(t.id);
              artists.merge(t.artist, v.ms, Long::sum);
              csv.append(cell(t.title))
                  .append(',')
                  .append(cell(t.artist))
                  .append(',')
                  .append(cell(t.album))
                  .append(',')
                  .append(v.plays)
                  .append(',')
                  .append(v.complete)
                  .append(',')
                  .append(v.skips)
                  .append(',')
                  .append(v.ms / 1000)
                  .append('\n');
            }
            StringBuilder text =
                new StringBuilder(
                    "총 "
                        + r.total / 60000
                        + "분 · "
                        + r.plays
                        + "회\n완주 "
                        + r.complete
                        + " · 건너뜀 "
                        + r.skips
                        + "\n\n아티스트\n");
            artists.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(5)
                .forEach(
                    e ->
                        text.append(e.getKey())
                            .append(" · ")
                            .append(e.getValue() / 60000)
                            .append("분\n"));
            text.append("\n시간대\n");
            for (int j = 0; j < 8; j++)
              text.append(j * 3).append("시 · ").append(r.hours[j] / 60000).append("분\n");
            a.organizer.ui(
                () ->
                    new SheetDialog.Builder(a)
                        .setTitle("청취 리포트")
                        .setMessage(text.toString())
                        .setPositiveButton("곡 순위", (d, w) -> s.preview("청취 시간순", songs))
                        .setNeutralButton(
                            "CSV 저장", (d, w) -> s.writeText("Listening.csv", csv.toString()))
                        .setNegativeButton("닫기", null)
                        .show());
          } catch (Exception e) {
            a.toast("통계를 읽을 수 없습니다");
          }
        });
  }

  void route() {
    PlaybackService p = PlaybackService.active();
    if (p == null || p.tools == null || p.tools.output == null) {
      a.toast("음악 재생 후 출력 장치를 선택하세요");
      return;
    }
    PlaybackTools tools = p.tools;
    String device = tools.device;
    if (device.equals(ToneProcessor.GLOBAL)) {
      a.toast("출력 장치를 확인할 수 없습니다");
      return;
    }
    String key = "route." + device;
    s.menu(
        tools.label,
        Studio.parts("재생 시작 시간대별 추가 EQ 저장|이 출력의 시간대 설정 해제"),
        n -> {
          if (n == 1) {
            for (int j = 0; j < 24; j++) s.put(key + "." + j, "");
            tools.update();
            return;
          }
          s.form(
              "현재 기본 31밴드 효과 적용",
              Studio.parts("시작 시각 0~23|종료 시각 1~24"),
              new String[] {"0", "24"},
              v -> {
                try {
                  int start = Integer.parseInt(v[0]), end = Integer.parseInt(v[1]);
                  if (start < 0 || start > 23 || end < 1 || end > 24 || start == end)
                    throw new IllegalArgumentException();
                  for (int h = start; h != (end < start ? end + 24 : end); h++)
                    s.put(
                        key + "." + (h % 24), SoundLab.encode(SoundLab.parse(s.get("sound.base"))));
                  tools.update();
                  a.toast("출력별 설정을 저장했습니다");
                } catch (IllegalArgumentException e) {
                  a.toast("시간 범위를 확인하세요");
                }
              });
        });
  }
}
