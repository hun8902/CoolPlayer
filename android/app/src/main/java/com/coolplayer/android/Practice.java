package com.coolplayer.android;

import android.content.*;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import com.coolplayer.android.Lyrics.Line;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.*;

final class Practice {
  final Studio s;
  final MainActivity a;

  Practice(Studio s) {
    this.s = s;
    a = s.a;
  }

  void show(Track t) {
    s.menu(
        "가사 연습",
        Studio.parts(
            "가사 편집|들으면서 싱크 맞추기|줄별 시간 조절|번역이나 발음 추가|이전 가사로 바꾸기|LRC 저장|한 줄씩 받아쓰기|구간 저장 · 반복"
                + " 연습|저장한 구간 열기|반복 종료|연습 메모|자막을 가사로 가져오기|텍스트 공유"),
        i -> {
          ArrayList<Line> lines = Lyrics.parse(t.lyrics).isEmpty()?new ArrayList<>():Lyrics.parse(t.lyrics,true);
          switch (i) {
            case 0:
              editor("가사 · LRC", t.lyrics, v -> commit(t, v));
              break;
            case 1:
              tap(t, lines);
              break;
            case 2:
            case 3:
            case 6:
              s.menu(
                  "문장 선택",
                  lines.stream()
                      .map(l -> Chapters.time(l.time) + "  " + l.text)
                      .toArray(String[]::new),
                  k -> {
                    Line l = lines.get(k);
                    if (i == 2)
                      s.menu(
                          "적용 범위",
                          Studio.parts("이 줄|이후 모든 줄|전체"),
                          scope ->
                              a.prompt(
                                  "시간 보정 (ms)",
                                  "0",
                                  v -> {
                                    try {
                                      long delta = Integer.parseInt(v);
                                      for (int j = scope == 2 ? 0 : k;
                                          j < (scope == 0 ? k + 1 : lines.size());
                                          j++)
                                        lines.get(j).time = Math.max(0, lines.get(j).time + delta);
                                      lines.sort(Comparator.comparingLong(x -> x.time));
                                      commit(t, format(lines));
                                    } catch (NumberFormatException ex) {
                                      a.toast("숫자를 입력하세요");
                                    }
                                  }));
                    if (i == 3)
                      s.form(
                          "가사 병기",
                          Studio.parts("원문|번역|발음"),
                          Arrays.copyOf(l.text.split(" ／ ", 3), 3),
                          v -> {
                            l.text =
                                v[0]
                                    + (v[1].isEmpty() ? "" : " ／ " + v[1])
                                    + (v[2].isEmpty() ? "" : " ／ " + v[2]);
                            commit(t, format(lines));
                          });
                    if (i == 6) {
                      long end = k + 1 < lines.size() ? lines.get(k + 1).time : t.duration;
                      if (!range(t, l.time, end, 0, 0)) return;
                      a.prompt(
                          "들리는 대로 입력하세요",
                          "",
                          v -> {
                            stop();
                            new SheetDialog.Builder(a)
                                .setTitle(
                                    Studio.compact(v).equalsIgnoreCase(Studio.compact(l.text))
                                        ? "정답"
                                        : "원문 확인")
                                .setMessage(l.text + "\n\n" + v)
                                .setPositiveButton(
                                    "단어장 추가",
                                    (d, w) ->
                                        s.put(
                                            "study." + t.id,
                                            s.get("study." + t.id) + "\n" + l.text))
                                .setNegativeButton("닫기", null)
                                .show();
                          });
                    }
                  });
              break;
            case 4:
              String old = s.get("lyrics." + t.id);
              if (!old.isEmpty()) commit(t, old);
              else a.toast("이전 버전이 없습니다");
              break;
            case 5:
              s.writeText(t.title + ".lrc", t.lyrics);
              break;
            case 7:
            case 8:
              String key = "loop." + t.id;
              String[] init = Studio.parts(s.get(key));
              if (i == 8 && init.length != 4) {
                a.toast("저장된 구간이 없습니다");
                return;
              }
              if (i == 7 || init.length != 4) {
                long start = current(t) ? a.player.getCurrentPosition() : 0;
                init =
                    new String[] {
                      Chapters.time(start),
                      Chapters.time(Math.min(t.duration, start + 10000)),
                      "3",
                      "0"
                    };
              }
              s.form(
                  "구간 연습",
                  Studio.parts("시작|끝|반복 횟수 (0은 계속)|반복마다 속도 증가 (%)"),
                  init,
                  v -> {
                    try {
                      long from = Chapters.millis(v[0]), to = Chapters.millis(v[1]);
                      int count = Integer.parseInt(v[2]), step = Integer.parseInt(v[3]);
                      if (range(t, from, to, count, step)) s.put(key, String.join("|", v));
                    } catch (IllegalArgumentException ex) {
                      a.toast("시간과 횟수를 확인하세요");
                    }
                  });
              break;
            case 9:
              stop();
              break;
            case 10:
              editor("연습 메모", s.get("study." + t.id), v -> s.put("study." + t.id, v));
              break;
            case 11:
              s.readText(
                  raw -> {
                    String lrc = subtitles(raw);
                    if (lrc.isEmpty()) a.toast("자막 시간이 없습니다");
                    else editor("자막 변환 확인", lrc, v -> commit(t, v));
                  });
              break;
            case 12:
              a.startActivity(
                  Intent.createChooser(
                      new Intent(Intent.ACTION_SEND)
                          .setType("text/plain")
                          .putExtra(Intent.EXTRA_TEXT, t.lyrics),
                      "가사 공유"));
              break;
          }
        });
  }

  boolean current(Track t) {
    return a.player != null && a.current() != null && a.current().id.equals(t.id);
  }

  void stop() {
    PlaybackService p = PlaybackService.active();
    if (p != null && p.tools != null) p.tools.clearLoop();
  }

  boolean range(Track t, long from, long to, int count, int step) {
    if (from < 0
        || to - from < 250
        || to > t.duration
        || count < 0
        || count > 1000
        || step < 0
        || step > 50) {
      a.toast("구간과 반복 설정을 확인하세요");
      return false;
    }
    PlaybackService p = PlaybackService.active();
    if (p == null || p.tools == null || !current(t) || !p.tools.id().equals(t.id)) {
      a.toast("먼저 이 곡을 재생하세요");
      return false;
    }
    PlaybackTools tools = p.tools;
    tools.clearLoop();
    p.player.seekTo(from);
    tools.loopId = t.id;
    tools.a = from;
    tools.b = to;
    tools.repeats = count;
    tools.step = step;
    tools.original = step == 0 ? null : p.player.getPlaybackParameters();
    p.player.play();
    tools.schedule();
    return true;
  }

  static String format(List<Line> lines) {
    StringBuilder b = new StringBuilder();
    for (Line l : lines)
      b.append('[').append(Chapters.time(l.time)).append(']').append(l.text).append('\n');
    return b.toString();
  }

  static String subtitles(String raw) {
    ArrayList<Line> lines = new ArrayList<>();
    String[] rows = raw.replace("\r", "").split("\n");
    Pattern arrow = Pattern.compile("^\\s*((?:\\d+:)?\\d+:\\d\\d[.,]\\d+)\\s*-->");
    for (int j = 0; j < rows.length && lines.size() < 5000; j++) {
      String row = rows[j];
      Matcher m = arrow.matcher(row);
      String at = "", text = "";
      if (m.find()) {
        at = m.group(1);
        StringBuilder b = new StringBuilder();
        while (j + 1 < rows.length && !rows[j + 1].trim().isEmpty() && !rows[j + 1].contains("-->"))
          b.append(rows[++j]).append(' ');
        text = b.toString();
      } else if (row.startsWith("Dialogue:")) {
        String[] f = row.split(",", 10);
        if (f.length == 10) {
          at = f[1];
          text = f[9].replace("\\N", " ");
        }
      }
      if (!at.isEmpty())
        try {
          lines.add(
              new Line(Chapters.millis(at), text.replaceAll("<[^>]*>|\\{[^}]*\\}", "").trim()));
        } catch (IllegalArgumentException ignored) {
        }
    }
    lines.sort(Comparator.comparingLong(l -> l.time));
    return format(lines);
  }

  LinearLayout wrap(EditText text) {
    LinearLayout box = a.column();
    box.addView(text);
    return box;
  }

  void editor(String title, String value, Consumer<String> action) {
    EditText v = new EditText(a);
    v.setTextColor(a.ink);
    v.setMinLines(5);
    v.setMaxLines(12);
    v.setText(value);
    new SheetDialog.Builder(a)
        .setTitle(title)
        .setView(wrap(v))
        .validate(() -> {
          if (title.equals("연습 메모")
              || v.length() <= 250000 && !v.getText().toString().trim().isEmpty()) return true;
          v.setError(a.tr("가사 길이를 확인하세요"));
          return false;
        })
        .setPositiveButton("저장", (d, i) -> action.accept(v.getText().toString()))
        .setNegativeButton("취소", null)
        .show();
  }

  void commit(Track t, String text) {
    if (text.length() > 250000 || text.trim().isEmpty()) {
      a.toast("가사 길이를 확인하세요");
      return;
    }
    if (!t.lyrics.isEmpty() && t.lyrics.length() <= 250000) s.put("lyrics." + t.id, t.lyrics);
    a.applyLyrics(t, text);
  }

  void tap(Track t, ArrayList<Line> lines) {
    if (!current(t)) {
      a.toast("먼저 이 곡을 재생하세요");
      return;
    }
    if (lines.isEmpty())
      for (String row : t.lyrics.split("\n"))
        if (!row.trim().isEmpty()) lines.add(new Line(-1, row));
    if (lines.isEmpty()) {
      a.toast("먼저 가사를 입력하세요");
      return;
    }
    LinearLayout box = a.column();
    int[] index = {0};
    TextView text = a.text("", 18, a.ink);
    box.addView(text);
    Runnable render =
        () ->
            text.setText(
                index[0] == lines.size()
                    ? "완료"
                    : (index[0] + 1) + " / " + lines.size() + "\n" + lines.get(index[0]).text);
    render.run();
    box.addView(
        a.button(
            "현재 시간으로 지정",
            () -> {
              if (!current(t)) { a.toast("곡이 변경되었습니다"); return; }
              if (index[0] >= lines.size()) { a.toast("완료"); return; }
              long at = a.player.getCurrentPosition();
              if (index[0] > 0 && lines.get(index[0] - 1).time >= at) {
                a.toast("이전 줄보다 뒤에서 찍으세요");
                return;
              }
              lines.get(index[0]++).time = at;
              render.run();
            }));
    box.addView(
        a.button(
            "한 줄 되돌리기",
            () -> {
              if (index[0] > 0) index[0]--;
              render.run();
            }));
    box.addView(a.button("재생 / 일시정지", a::toggle));
    new SheetDialog.Builder(a)
        .setTitle("싱크 맞추기")
        .setView(box)
        .setPositiveButton(
            "편집 내용 확인",
            (d, w) -> {
              StringBuilder value = new StringBuilder();
              for (int j = 0; j < lines.size(); j++) {
                Line l = lines.get(j);
                if (j < index[0] || l.time >= 0)
                  value.append("[").append(Chapters.time(l.time)).append("]");
                value.append(l.text).append("\n");
              }
              editor("LRC", value.toString(), v -> commit(t, v));
            })
        .setNegativeButton("취소", null)
        .show();
  }
}
