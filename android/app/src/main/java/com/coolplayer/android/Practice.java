package com.coolplayer.android;

import android.content.*;
import android.graphics.Typeface;
import android.view.View;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import com.coolplayer.android.Lyrics.Line;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.*;

/** Work on the words of one song: give them times, translate them, sing along, take them elsewhere. */
final class Practice {
  static final int ALL = 0, ONWARD = 1, ONE = 2;
  final Studio s;
  final MainActivity a;
  private SheetDialog sheet;

  Practice(Studio s) {
    this.s = s;
    a = s.a;
  }

  /** The library may hold a newer copy than the caller. */
  private Track live(Track t) {
    Track now = a.library.find(t.id);
    return now == null ? t : now;
  }

  static ArrayList<Line> timed(Track t) {
    return Lyrics.parse(t.lyrics).isEmpty() ? new ArrayList<>() : Lyrics.parse(t.lyrics, true);
  }

  static ArrayList<Line> plain(Track t) {
    ArrayList<Line> out = new ArrayList<>();
    for (String row : t.lyrics.split("\\r?\\n"))
      if (!row.trim().isEmpty() && !LyricData.META.matcher(row.trim()).matches()) out.add(new Line(-1, row.trim()));
    return out;
  }

  /** What has to happen before singing along can start, or null when nothing does. */
  static String missing(Track t) {
    if (!timed(t).isEmpty()) return null;
    if (LyricData.instrumental(t) && t.lyrics.trim().isEmpty())
      return "연주곡으로 표시된 곡이라 가사가 없습니다.";
    if (t.lyrics.trim().isEmpty())
      return "이 곡에는 아직 가사가 없습니다. 가사를 찾거나 직접 적으면 연습을 시작할 수 있습니다.";
    return "가사는 있지만 각 줄을 언제 부르는지 시간이 없습니다. 시간을 맞추면 한 줄씩 연습할 수 있습니다.";
  }

  void show(Track song) {
    Panel panel = new Panel(a, "가사 연습");
    String[] drawn = {null};
    Runnable draw = () -> {
      Track t = live(song);
      if (t.lyrics.equals(drawn[0])) return;
      drawn[0] = t.lyrics;
      panel.box.removeAllViews();
      fill(panel, t);
    };
    draw.run();
    // Finding, writing and timing lyrics all happen on other sheets; look again on the way back.
    android.view.ViewTreeObserver.OnWindowFocusChangeListener back = focus -> {
      if (focus) a.handler.postDelayed(() -> {
        if (sheet != null && sheet.isShowing()) draw.run();
      }, 250);
    };
    sheet = panel.show();
    panel.box.getViewTreeObserver().addOnWindowFocusChangeListener(back);
  }

  private void fill(Panel panel, Track t) {
    TextView title = a.text("", 14, a.muted);
    title.setText(Studio.label(t));
    title.setPadding(a.dp(4), 0, a.dp(4), a.dp(10));
    panel.view(title);
    String why = missing(t);
    boolean ready = why == null, words = !t.lyrics.trim().isEmpty();
    if (!ready) {
      LinearLayout card = a.column();
      card.setBackground(a.dockSurface(18));
      card.setPadding(a.dp(14), a.dp(14), a.dp(14), a.dp(14));
      TextView reason = a.text(why, 15, a.ink);
      reason.setLineSpacing(a.dp(3), 1);
      card.addView(reason);
      a.space(card, 12);
      Panel.Flow keys = new Panel.Flow(a);
      if (words) {
        keys.addView(a.button("들으면서 맞추기", () -> tap(t)));
        keys.addView(a.button("자동으로 맞추기", () -> LyricTiming.draft(a, t.copy())));
        keys.addView(a.button("시간 있는 가사 찾기", () -> a.searchLyrics(t)));
      } else {
        keys.addView(a.button("가사 찾기", () -> a.searchLyrics(t)));
        keys.addView(a.button("직접 적기", () -> editor("가사 적기", "", v -> commit(t, v))));
      }
      card.addView(keys);
      panel.view(card);
    }
    panel.section("싱크 만들기");
    LinearLayout make = a.pages.card();
    row(make, "clock", "들으면서 싱크 맞추기", "노래를 들으며 줄이 시작할 때마다 누릅니다", words, () -> tap(t));
    row(make, "history", "가사 시간 당기기·늦추기", "가사가 노래보다 빠르거나 느릴 때", ready, () -> move(t));
    row(make, "tools", "자동으로 맞추기", "소리 크기로 시간을 짐작합니다. 저장 전에 확인할 수 있습니다", words,
        () -> LyricTiming.draft(a, t.copy()));
    row(make, "edit", "가사 직접 고치기", "", true, () -> editor("가사 고치기", t.lyrics, v -> commit(t, v)));
    row(make, "download", "자막 파일에서 가져오기", "자막 파일의 글과 시간을 가사로 바꿉니다", true, () -> s.readText(raw -> {
      String lrc = subtitles(raw);
      if (lrc.isEmpty()) a.toast("이 파일에서 자막을 찾지 못했습니다");
      else editor("가져온 가사 확인", lrc, v -> commit(t, v));
    }));
    String old = s.get("lyrics." + t.id);
    if (!old.isEmpty() && !old.equals(t.lyrics))
      row(make, "left", "바로 전 가사로 되돌리기", "", true, () -> commit(t, old));
    panel.view(make);

    panel.section("번역·발음");
    LinearLayout mean = a.pages.card();
    row(mean, "language", "줄마다 번역·발음 적기", "가사 아래에 함께 보입니다", words, () -> meaning(t));
    panel.view(mean);

    panel.section("따라 하기");
    LinearLayout sing = a.pages.card();
    int saved = new Sections(s).list(t).size();
    row(sing, "repeat", "구간 반복 연습", saved == 0 ? "어려운 부분만 되풀이해서 듣습니다"
        : String.format(a.tr("저장한 구간 %d개"), saved), true, () -> new Sections(s).show(t));
    row(sing, "edit", "한 줄씩 받아쓰기", "한 줄을 듣고 들리는 대로 적어 봅니다", ready, () -> dictation(t, 0));
    row(sing, "wave", "녹음 연습실", "따라 부른 소리를 녹음하고 원곡과 비교합니다", true, () -> s.rehearsal.show(t));
    row(sing, "bookmark", "연습 메모", "", true,
        () -> editor("연습 메모", s.get("study." + t.id), v -> s.put("study." + t.id, v)));
    panel.view(sing);

    panel.section("내보내기");
    LinearLayout out = a.pages.card();
    row(out, "export", "가사 파일로 저장 (LRC)", "", words, () -> s.writeText(t.title + ".lrc", t.lyrics));
    row(out, "link", "가사 글 공유", "", words, () -> a.startActivity(Intent.createChooser(
        new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t.lyrics), a.tr("가사 글 공유"))));
    panel.view(out);
  }

  private void row(LinearLayout card, String glyph, String title, String detail, boolean usable, Runnable run) {
    a.pages.row(card, glyph, title, detail, a.accent, usable ? run : () -> a.toast("위 안내대로 가사를 먼저 준비해 주세요"));
    if (!usable) card.getChildAt(card.getChildCount() - 1).setAlpha(.45f);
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

  /**
   * Moves the times of all lines, of one line and everything after it, or of one line. Nothing goes
   * below zero or past the end, and the distances between moved lines stay as they were.
   *
   * @return how far they really moved
   */
  static long shift(List<Line> lines, Line from, int scope, long delta, long length) {
    int at = lines.indexOf(from);
    if (lines.isEmpty() || scope != ALL && at < 0) return 0;
    List<Line> moved = scope == ALL ? lines : scope == ONWARD ? lines.subList(at, lines.size())
        : lines.subList(at, at + 1);
    long first = Long.MAX_VALUE, last = 0;
    for (Line l : moved) {
      first = Math.min(first, l.time);
      last = Math.max(last, l.time);
    }
    delta = Math.max(delta, -first);
    if (delta > 0 && length > 0) delta = Math.min(delta, Math.max(0, length - last));
    for (Line l : moved) l.time += delta;
    lines.sort(Comparator.comparingLong(l -> l.time));
    return delta;
  }

  /** Runs once this song is the one playing, starting it when necessary. */
  void ready(Track t, Runnable run) {
    PlaybackTools now = a.audioPanel.tools();
    if (current(t) && now != null && now.player != null && now.id().equals(t.id)) {
      run.run();
      return;
    }
    a.play(Collections.singletonList(t), 0);
    long limit = android.os.SystemClock.uptimeMillis() + 6000;
    a.handler.postDelayed(new Runnable() {
      public void run() {
        PlaybackTools tools = a.audioPanel.tools();
        if (a.destroyed) return;
        if (current(t) && tools != null && tools.player != null && tools.id().equals(t.id)) run.run();
        else if (android.os.SystemClock.uptimeMillis() < limit) a.handler.postDelayed(this, 120);
        else a.toast("곡을 재생하지 못했습니다");
      }
    }, 120);
  }

  private static String first(String text) {
    return text.split("\n", 2)[0];
  }

  void move(Track t) {
    ArrayList<Line> lines = timed(t);
    if (lines.isEmpty()) {
      a.toast("시간이 있는 가사가 필요합니다");
      return;
    }
    Line[] chosen = {lines.get(0)};
    int[] scope = {ALL};
    long[] total = {0};
    Panel panel = new Panel(a, "가사 시간 당기기·늦추기");
    LinearLayout stage = a.column();
    stage.setBackground(a.dockSurface(18));
    stage.setPadding(a.dp(16), a.dp(12), a.dp(8), a.dp(14));
    LinearLayout top = a.row();
    TextView clock = a.text("", 13, a.muted);
    top.addView(clock, new LinearLayout.LayoutParams(0, -2, 1));
    TextView play = a.icon("play", a.tr("재생"), () -> {
      if (current(t)) a.toggle();
      else ready(t, () -> {});
    });
    top.addView(play);
    stage.addView(top);
    TextView now = a.text("", 18, a.ink), next = a.text("", 14, a.muted);
    now.setTypeface(null, Typeface.BOLD);
    stage.addView(now);
    a.space(stage, 6);
    stage.addView(next);
    panel.view(stage);
    panel.note("노래를 들으며 아래 버튼을 누르세요. 위에 보이는 가사가 노래와 맞으면 저장합니다.");

    LinearLayout list = a.column();
    Runnable[] draw = new Runnable[1];
    TextView amount = a.text("", 15, a.accent);
    amount.setTypeface(null, Typeface.BOLD);
    amount.setPadding(a.dp(4), a.dp(12), a.dp(4), a.dp(8));
    amount.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    panel.choice("옮길 가사", new String[] {"전체", "고른 줄부터 끝까지", "고른 줄만"}, 0, i -> {
      scope[0] = i;
      list.setVisibility(i == ALL ? View.GONE : View.VISIBLE);
      draw[0].run();
    });
    panel.view(amount);
    panel.view(SheetRow.nudge(a, "가사", delta -> {
      total[0] += shift(lines, chosen[0], scope[0], delta, t.duration);
      draw[0].run();
    }));
    panel.note("앞으로 옮기면 가사가 더 빨리 나옵니다.");
    list.setVisibility(View.GONE);
    TextView[] rows = new TextView[Math.min(lines.size(), 400)];
    for (int i = 0; i < rows.length; i++) {
      int index = i;
      rows[i] = a.text("", 14, a.ink);
      rows[i].setMinHeight(a.dp(48));
      rows[i].setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
      rows[i].setOnClickListener(v -> {
        chosen[0] = lines.get(index);
        draw[0].run();
        ready(t, () -> a.player.seekTo(Math.max(0, chosen[0].time - 1500)));
      });
      list.addView(rows[i], new LinearLayout.LayoutParams(-1, -2));
    }
    panel.view(list);
    draw[0] = () -> {
      amount.setText(total[0] == 0 ? a.tr("아직 옮기지 않았습니다")
          : String.format(a.tr(total[0] < 0 ? "%.1f초 앞으로 옮김" : "%.1f초 뒤로 옮김"), Math.abs(total[0]) / 1000f));
      if (scope[0] == ALL) return;
      for (int i = 0; i < rows.length; i++) {
        Line l = lines.get(i);
        boolean on = l == chosen[0];
        rows[i].setText(Sections.clock(l.time) + "   " + first(l.text));
        rows[i].setSelected(on);
        rows[i].setTextColor(on ? a.accent : a.ink);
        rows[i].setBackground(on ? a.shape(a.card, 12) : a.pages.ripple(12));
      }
    };
    draw[0].run();
    panel.also("처음 시간으로", () -> move(t));
    SheetDialog open = panel.show("저장", () -> {
      commit(t, format(lines), "가사 시간을 옮겼습니다");
      return null;
    });
    now.post(new Runnable() {
      public void run() {
        if (!open.isShowing() || a.destroyed) return;
        boolean here = current(t);
        long at = here ? a.player.getCurrentPosition() : 0;
        int i = here ? Lyrics.active(lines, at) : -1;
        clock.setText(here ? Sections.clock(Math.max(0, at)) : a.tr("이 곡을 재생하면 가사가 움직입니다"));
        now.setText(i < 0 ? "· · ·" : first(lines.get(i).text).isEmpty() ? "♪" : first(lines.get(i).text));
        next.setText(i + 1 < lines.size() ? first(lines.get(i + 1).text) : "");
        boolean playing = here && PlaybackCommands.playing(a.player);
        a.setIcon(play, playing ? "pause" : "play", a.accent, 22);
        play.setContentDescription(a.tr(playing ? "일시정지" : "재생"));
        now.postDelayed(this, 80);
      }
    });
  }

  /** Original, translation and pronunciation share one line of text with this between them. */
  private static final String MARK = " ／ ";

  void meaning(Track t) {
    boolean clocked = !timed(t).isEmpty();
    ArrayList<Line> lines = clocked ? timed(t) : plain(t);
    lines.removeIf(l -> l.text.trim().isEmpty() && !clocked);
    if (lines.isEmpty()) {
      a.toast("먼저 가사를 넣어 주세요");
      return;
    }
    Panel panel = new Panel(a, "줄마다 번역·발음 적기");
    panel.note("줄을 눌러 번역이나 발음을 적으세요. 다 적은 뒤 저장을 누르면 가사에 들어갑니다.");
    TextView[] rows = new TextView[Math.min(400, lines.size())];
    Runnable draw = () -> {
      for (int i = 0; i < rows.length; i++) {
        String[] parts = lines.get(i).text.split(MARK, 3);
        StringBuilder b = new StringBuilder(parts[0]);
        for (int k = 1; k < parts.length; k++) if (!parts[k].trim().isEmpty()) b.append("\n   ").append(parts[k]);
        rows[i].setText(b);
        rows[i].setTextColor(parts.length > 1 ? a.ink : a.muted);
      }
    };
    for (int i = 0; i < rows.length; i++) {
      int index = i;
      rows[i] = a.text("", 15, a.ink);
      rows[i].setMinHeight(a.dp(48));
      rows[i].setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
      rows[i].setBackground(a.pages.ripple(12));
      rows[i].setVisibility(lines.get(i).text.trim().isEmpty() ? View.GONE : View.VISIBLE);
      rows[i].setOnClickListener(v -> line(lines, index, draw));
      panel.view(rows[i]);
    }
    draw.run();
    panel.show("저장", () -> {
      if (clocked) commit(t, format(lines), "번역과 발음을 저장했습니다");
      else {
        StringJoiner text = new StringJoiner("\n");
        for (Line l : lines) text.add(l.text);
        commit(t, text.toString(), "번역과 발음을 저장했습니다");
      }
      return null;
    });
  }

  private void line(List<Line> lines, int index, Runnable done) {
    Line l = lines.get(index);
    String[] parts = Arrays.copyOf(l.text.split(MARK, 3), 3);
    Panel panel = new Panel(a, String.format(a.tr("%1$d / %2$d줄"), index + 1, lines.size()));
    Panel.Field original = panel.text("원문", parts[0]).rule(v -> v.isEmpty() ? "원문을 비워 둘 수 없습니다" : null);
    Panel.Field meaning = panel.text("번역", parts[1] == null ? "" : parts[1]);
    Panel.Field sound = panel.text("발음", parts[2] == null ? "" : parts[2]);
    Runnable keep = () -> {
      l.text = original.text() + (meaning.text().isEmpty() && sound.text().isEmpty() ? "" : MARK + meaning.text())
          + (sound.text().isEmpty() ? "" : MARK + sound.text());
      done.run();
    };
    int next = index + 1;
    while (next < lines.size() && lines.get(next).text.trim().isEmpty()) next++;
    int after = next;
    if (after < lines.size()) panel.also("넣고 다음 줄", () -> {
      if (!original.text().isEmpty()) keep.run();
      line(lines, after, done);
    });
    panel.show("넣기", () -> {
      keep.run();
      return null;
    });
    meaning.input.requestFocus();
  }

  void dictation(Track t, int start) {
    ArrayList<Line> lines = timed(t);
    List<Integer> usable = new ArrayList<>();
    for (int i = 0; i < lines.size(); i++) if (!LyricData.norm(lines.get(i).text).isEmpty()) usable.add(i);
    if (usable.isEmpty()) {
      a.toast("시간이 있는 가사가 필요합니다");
      return;
    }
    int[] at = {Math.max(0, Math.min(usable.size() - 1, start))};
    Panel panel = new Panel(a, "한 줄씩 받아쓰기");
    TextView where = a.text("", 14, a.muted);
    where.setPadding(a.dp(4), 0, a.dp(4), a.dp(4));
    panel.view(where);
    panel.note("같은 줄을 되풀이해서 들려줍니다. 들리는 대로 적고 확인을 누르세요.");
    Panel.Field heard = panel.text("들은 가사", "");
    TextView result = a.text("", 16, a.ink);
    result.setLineSpacing(a.dp(3), 1);
    result.setPadding(a.dp(4), a.dp(12), a.dp(4), a.dp(4));
    result.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    panel.view(result);
    Runnable play = () -> ready(t, () -> {
      Line l = lines.get(usable.get(at[0]));
      int next = usable.get(at[0]) + 1;
      long end = next < lines.size() ? lines.get(next).time : t.duration;
      range(t, l.time, Math.min(t.duration, Math.max(end, l.time + Sections.SHORTEST)), 0, 0);
    });
    Runnable load = () -> {
      where.setText(String.format(a.tr("%1$d / %2$d줄"), at[0] + 1, usable.size()));
      heard.input.setText("");
      result.setText("");
      play.run();
    };
    a.space(panel.box, 8);
    Panel.Flow keys = new Panel.Flow(a);
    keys.addView(a.button("확인", () -> {
      KeyboardDismiss.hide(heard.input);
      String[] parts = lines.get(usable.get(at[0])).text.split(MARK, 3);
      boolean same = LyricData.norm(heard.text()).equals(LyricData.norm(parts[0]));
      result.setText(a.tr(heard.text().isEmpty() ? "정답" : same ? "맞았습니다" : "조금 다릅니다") + "\n" + String.join("\n", parts));
    }));
    keys.addView(a.button("다시 듣기", play));
    keys.addView(a.button("앞 줄", () -> {
      if (at[0] == 0) return;
      at[0]--;
      load.run();
    }));
    keys.addView(a.button("다음 줄", () -> {
      if (at[0] + 1 >= usable.size()) {
        a.toast("마지막 줄입니다");
        return;
      }
      at[0]++;
      load.run();
    }));
    keys.addView(a.button("메모에 넣기", () -> {
      String line = first(lines.get(usable.get(at[0])).text), memo = s.get("study." + t.id);
      if (Arrays.asList(memo.split("\n")).contains(line)) a.toast("이미 메모에 있습니다");
      else {
        s.put("study." + t.id, memo.isEmpty() ? line : memo + "\n" + line);
        a.toast("연습 메모에 넣었습니다");
      }
    }));
    panel.view(keys);
    panel.onClose(this::stop);
    panel.show();
    load.run();
  }

  void editor(String title, String value, Consumer<String> action) {
    Panel panel = new Panel(a, title);
    boolean memo = title.equals("연습 메모");
    Panel.Field field = panel.text(memo ? "메모" : "가사", value).lines(8)
        .rule(v -> memo ? null : v.isEmpty() ? "가사를 입력해 주세요"
            : v.length() > 250000 ? "가사가 너무 깁니다" : null);
    field.input.setMaxLines(12);
    // A one-line box, which this was a moment ago, cuts its text at 5000 characters.
    field.input.setText(value);
    panel.show("저장", () -> {
      action.accept(field.text());
      return null;
    });
  }

  void commit(Track t, String text) {
    commit(t, text, "가사를 저장했습니다");
  }

  void commit(Track song, String text, String message) {
    Track t = live(song);
    if (text.length() > 250000 || text.trim().isEmpty()) {
      a.toast("가사 길이를 확인하세요");
      return;
    }
    String before = t.lyrics;
    if (!before.isEmpty() && before.length() <= 250000) s.put("lyrics." + t.id, before);
    a.applyLyrics(t, text);
    if (!before.trim().isEmpty()) a.handler.postDelayed(() -> SheetUndo.show(a, sheet, message, () -> {
      a.applyLyrics(live(t), before);
      s.put("lyrics." + t.id, "");
    }), 300);
  }

  void tap(Track t) {
    ArrayList<Line> lines = timed(t).isEmpty() ? plain(t) : timed(t);
    if (lines.isEmpty()) {
      a.toast("먼저 가사를 넣어 주세요");
      return;
    }
    int[] index = {0};
    Panel panel = new Panel(a, "들으면서 싱크 맞추기");
    TextView count = a.text("", 13, a.muted), now = a.text("", 21, a.ink), next = a.text("", 15, a.muted);
    count.setPadding(a.dp(4), 0, 0, a.dp(8));
    now.setTypeface(null, Typeface.BOLD);
    now.setMinHeight(a.dp(64));
    now.setPadding(a.dp(4), 0, a.dp(4), a.dp(6));
    now.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    next.setPadding(a.dp(4), 0, a.dp(4), a.dp(14));
    panel.view(count).view(now).view(next);
    TextView mark = a.button("이 줄 시작", () -> {});
    Runnable draw = () -> {
      boolean done = index[0] == lines.size();
      count.setText(String.format(a.tr("%1$d / %2$d줄"), Math.min(index[0] + 1, lines.size()), lines.size()));
      now.setText(done ? a.tr("끝까지 맞췄습니다. 저장을 눌러 주세요.") : lines.get(index[0]).text);
      next.setText(index[0] + 1 < lines.size() ? first(lines.get(index[0] + 1).text) : "");
      mark.setEnabled(!done);
      mark.setAlpha(done ? .45f : 1);
    };
    mark.setMinHeight(a.dp(72));
    mark.setTextSize(18);
    mark.setTextColor(a.bg);
    mark.setBackground(a.shape(a.accent, 24));
    mark.setOnClickListener(v -> {
      if (!current(t)) {
        ready(t, () -> a.player.seekTo(0));
        return;
      }
      if (index[0] >= lines.size()) return;
      long position = a.player.getCurrentPosition();
      if (index[0] > 0 && lines.get(index[0] - 1).time >= position) {
        a.toast("바로 앞 줄보다 뒤에서 눌러 주세요");
        return;
      }
      v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
      lines.get(index[0]++).time = position;
      draw.run();
    });
    panel.view(mark);
    a.space(panel.box, 12);
    Panel.Flow keys = new Panel.Flow(a);
    keys.addView(a.button("처음부터 듣기", () -> ready(t, () -> {
      a.player.seekTo(0);
      a.player.play();
    })));
    keys.addView(a.button("재생 / 일시정지", () -> {
      if (current(t)) a.toggle();
      else ready(t, () -> {});
    }));
    keys.addView(a.button("한 줄 되돌리기", () -> {
      if (index[0] == 0) return;
      index[0]--;
      if (current(t)) a.player.seekTo(Math.max(0, lines.get(index[0]).time - 3000));
      draw.run();
    }));
    panel.view(keys);
    panel.note("각 줄을 부르기 시작하는 순간에 큰 버튼을 누르세요. 중간까지만 하고 저장해도 됩니다.");
    draw.run();
    panel.show("저장", () -> {
      if (index[0] == 0) return "아직 맞춘 줄이 없습니다";
      StringBuilder value = new StringBuilder();
      for (Line l : lines) {
        if (l.time >= 0) value.append('[').append(Chapters.time(l.time)).append(']');
        value.append(l.text).append('\n');
      }
      commit(t, value.toString(), "가사 시간을 저장했습니다");
      return null;
    });
  }
}
