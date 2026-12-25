package com.coolplayer.android;

import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.util.*;
import org.json.*;

/** Parts of a song to play over and over, kept by name for each song. */
final class Sections {
  static final class Part {
    String name;
    long a, b;
    int count, step;

    Part(String name, long a, long b, int count, int step) {
      this.name = name;
      this.a = a;
      this.b = b;
      this.count = count;
      this.step = step;
    }
  }

  static final int SHORTEST = 250;

  static List<Part> parse(String saved, String older) {
    List<Part> out = new ArrayList<>();
    try {
      JSONArray all = new JSONArray(saved.isEmpty() ? "[]" : saved);
      for (int i = 0; i < all.length(); i++) {
        JSONObject o = all.getJSONObject(i);
        Part p = new Part(o.optString("n"), o.optLong("a"), o.optLong("b"), o.optInt("c"), o.optInt("s"));
        if (p.a >= 0 && p.b >= p.a + SHORTEST) out.add(p);
      }
    } catch (JSONException e) {
      android.util.Log.w("CoolPlayer", "Damaged section list", e);
    }
    // Versions up to 3.2 kept a single one as start|end|count|speed.
    String[] one = older.split("\\|", -1);
    if (saved.isEmpty() && one.length == 4)
      try {
        out.add(new Part("", Chapters.millis(one[0]), Chapters.millis(one[1]),
            Integer.parseInt(one[2]), Integer.parseInt(one[3])));
      } catch (IllegalArgumentException ignored) {
      }
    return out;
  }

  static String format(List<Part> parts) {
    JSONArray all = new JSONArray();
    try {
      for (Part p : parts)
        all.put(new JSONObject().put("n", p.name).put("a", p.a).put("b", p.b).put("c", p.count).put("s", p.step));
    } catch (JSONException impossible) {
      throw new IllegalStateException(impossible);
    }
    return all.toString();
  }

  /** Minutes, seconds and tenths. */
  static String clock(long ms) {
    return String.format(Locale.ROOT, "%d:%02d.%d", ms / 60000, ms / 1000 % 60, ms / 100 % 10);
  }

  /** Moves one end and keeps the part long enough; returns {a, b}. An end of -1 is not set yet. */
  static long[] move(long a, long b, boolean start, long delta, long length) {
    if (start) a = Math.max(0, Math.min((b < 0 ? length : b) - SHORTEST, a + delta));
    else b = Math.max(a + SHORTEST, Math.min(length, b + delta));
    return new long[] {a, b};
  }

  final Studio s;
  final MainActivity a;
  private SheetDialog sheet;

  Sections(Studio s) {
    this.s = s;
    a = s.a;
  }

  List<Part> list(Track t) {
    return parse(s.get("loops." + t.id), s.get("loop." + t.id));
  }

  void save(Track t, List<Part> parts) {
    s.put("loop." + t.id, "");
    s.put("loops." + t.id, format(parts));
  }

  private PlaybackTools tools(Track t) {
    PlaybackTools tools = a.audioPanel.tools();
    return tools != null && tools.player != null && a.player != null && tools.id().equals(t.id) ? tools : null;
  }

  void show(Track t) {
    Panel panel = new Panel(a, "A–B 구간 반복");
    long[] at = {-1, -1};
    int[] set = {0, 0};
    PlaybackTools now = tools(t);
    if (now != null && now.loopId.equals(t.id)) {
      at[0] = now.a;
      at[1] = now.b;
      set[0] = now.repeats;
      set[1] = now.step;
    }

    TextView live = a.text("", 14, a.muted);
    LinearLayout head = a.row();
    head.setPadding(a.dp(4), 0, 0, 0);
    LinearLayout names = a.column();
    TextView song = a.text(t.title, 15, a.ink);
    song.setMaxLines(2);
    names.addView(song);
    a.space(names, 4);
    names.addView(live);
    head.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
    TextView play = a.icon("play", a.tr("재생"), () -> {
      if (tools(t) != null) a.toggle();
      else a.play(Collections.singletonList(t), 0);
    });
    a.setIcon(play, "play", a.accent, 24);
    head.addView(play);
    panel.view(head);

    TextView[] times = new TextView[2];
    TextView main = a.button("반복 시작", () -> {});
    Runnable draw = () -> {
      for (int i = 0; i < 2; i++) times[i].setText(at[i] < 0 ? a.tr("아직 안 정함") : clock(at[i]));
      boolean ready = at[0] >= 0 && at[1] >= 0;
      PlaybackTools tools = tools(t);
      main.setText(a.tr(tools != null && tools.b >= 0 && tools.loopId.equals(t.id) ? "반복 멈추기" : "반복 시작"));
      main.setEnabled(ready);
      main.setAlpha(ready ? 1 : .45f);
    };
    Runnable start = () -> {
      if (new Practice(s).range(t, at[0], at[1], set[0], set[1])) a.updatePlayback();
      draw.run();
    };
    for (int i = 0; i < 2; i++) {
      int end = i;
      String name = i == 0 ? "시작 (A)" : "끝 (B)";
      a.space(panel.box, 14);
      LinearLayout row = a.row();
      row.setPadding(a.dp(4), 0, 0, a.dp(6));
      LinearLayout words = a.column();
      words.addView(a.text(name, 13, a.muted));
      a.space(words, 4);
      times[i] = a.text("", 22, a.ink);
      times[i].setTypeface(null, android.graphics.Typeface.BOLD);
      times[i].setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
      words.addView(times[i]);
      row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
      TextView here = a.button("지금 위치로", () -> {
        PlaybackTools tools = tools(t);
        if (tools == null) {
          a.toast("먼저 이 곡을 재생하세요");
          return;
        }
        long position = a.player.getCurrentPosition();
        if (end == 0) {
          tools.clearLoop();
          at[0] = Math.max(0, Math.min(position, t.duration - SHORTEST));
          if (at[1] >= 0 && at[1] < at[0] + SHORTEST) at[1] = -1;
          tools.loopId = t.id;
          tools.a = at[0];
          a.updatePlayback();
          draw.run();
        } else if (at[0] < 0) a.toast("먼저 시작 위치를 정해 주세요");
        else if (position < at[0] + SHORTEST) a.toast("끝은 시작보다 뒤여야 합니다");
        else {
          at[1] = Math.min(position, t.duration);
          start.run();
        }
      });
      here.setContentDescription(a.tr(name) + " " + a.tr("지금 위치로"));
      row.addView(here);
      panel.view(row);
      panel.view(SheetRow.nudge(a, name, delta -> {
        if (at[end] < 0) {
          a.toast("먼저 '지금 위치로'를 눌러 주세요");
          return;
        }
        long[] moved = move(at[0], at[1], end == 0, delta, t.duration);
        at[0] = moved[0];
        at[1] = moved[1];
        PlaybackTools tools = tools(t);
        if (tools != null && tools.loopId.equals(t.id)) {
          tools.a = at[0];
          tools.b = tools.b < 0 ? -1 : at[1];
          // Play the edge that moved, so the change is heard at once.
          a.player.seekTo(end == 0 ? at[0] : Math.max(at[0], at[1] - 1500));
          tools.schedule();
        }
        draw.run();
      }));
    }
    a.space(panel.box, 6);
    Runnable again = () -> {
      PlaybackTools tools = tools(t);
      if (tools == null || tools.b < 0 || !tools.loopId.equals(t.id)) return;
      tools.repeats = set[0];
      if (set[1] > 0 && tools.original == null) tools.original = a.player.getPlaybackParameters();
      tools.step = set[1];
    };
    Panel.Dial count = panel.slider("반복 횟수", Math.min(30, set[0]), 0, 30,
        n -> n == 0 ? a.tr("계속 반복") : String.format(a.tr("%d번"), n), n -> { set[0] = n; again.run(); });
    Panel.Dial faster = panel.slider("반복할 때마다 빠르게", Math.min(20, set[1]), 0, 20,
        n -> n == 0 ? a.tr("끔") : "+" + n + "%", n -> { set[1] = n; again.run(); });
    a.space(panel.box, 12);
    main.setBackground(a.shape(a.accent, 24));
    main.setTextColor(a.bg);
    main.setOnClickListener(v -> {
      PlaybackTools tools = tools(t);
      if (tools != null && tools.b >= 0 && tools.loopId.equals(t.id)) {
        tools.clearLoop();
        a.updatePlayback();
        draw.run();
      } else start.run();
    });
    panel.view(main);

    LinearLayout saved = a.column();
    Runnable[] fill = new Runnable[1];
    fill[0] = () -> {
      saved.removeAllViews();
      List<Part> parts = list(t);
      if (parts.isEmpty()) {
        TextView none = a.text("저장한 구간이 없습니다. 시작과 끝을 정한 뒤 이름을 붙여 두면 다음에 바로 쓸 수 있습니다.", 13, a.muted);
        none.setPadding(a.dp(4), 0, a.dp(4), a.dp(8));
        saved.addView(none);
      }
      for (int i = 0; i < parts.size(); i++) {
        int index = i;
        Part p = parts.get(i);
        String name = p.name.isEmpty() ? a.tr("이름 없는 구간") : p.name;
        String detail = clock(p.a) + " – " + clock(p.b) + " · "
            + (p.count == 0 ? a.tr("계속 반복") : String.format(a.tr("%d번"), p.count))
            + (p.step == 0 ? "" : " · +" + p.step + "%");
        saved.addView(new SheetRow(a, "repeat", name, detail, () -> {
          at[0] = p.a;
          at[1] = p.b;
          set[0] = p.count;
          set[1] = p.step;
          count.set(p.count);
          faster.set(p.step);
          start.run();
        }).key("edit", name + " " + a.tr("이름 바꾸기"), () -> rename(t, index, fill[0]))
            .key("trash", name + " " + a.tr("삭제"), () -> {
              List<Part> left = list(t);
              left.remove(index);
              save(t, left);
              fill[0].run();
              SheetUndo.show(a, sheet, "구간을 지웠습니다", () -> {
                List<Part> back = list(t);
                back.add(Math.min(index, back.size()), p);
                save(t, back);
                fill[0].run();
              });
            }).view);
      }
    };
    panel.section("저장한 구간");
    fill[0].run();
    panel.view(saved);
    panel.action("add", "지금 구간 저장", () -> {
      if (at[0] < 0 || at[1] < 0) {
        a.toast("먼저 시작과 끝을 정해 주세요");
        return;
      }
      List<Part> parts = list(t);
      Panel name = new Panel(a, "구간 저장");
      Panel.Field field = name.text("이름", String.format(a.tr("구간 %d"), parts.size() + 1))
          .rule(v -> v.isEmpty() ? "이름을 입력해 주세요" : null);
      name.show("저장", () -> {
        parts.add(new Part(field.text(), at[0], at[1], set[0], set[1]));
        save(t, parts);
        fill[0].run();
        return null;
      });
    });
    draw.run();
    sheet = panel.show();
    live.post(new Runnable() {
      boolean looping;

      public void run() {
        if (!sheet.isShowing() || a.destroyed) return;
        PlaybackTools tools = tools(t);
        boolean playing = tools != null && PlaybackCommands.playing(a.player);
        live.setText(tools == null ? a.tr("이 곡이 재생 중이 아닙니다")
            : a.tr("지금 위치") + " " + clock(Math.max(0, a.player.getCurrentPosition())));
        a.setIcon(play, playing ? "pause" : "play", a.accent, 24);
        play.setContentDescription(a.tr(playing ? "일시정지" : "재생"));
        boolean on = tools != null && tools.b >= 0;
        if (on != looping) {
          looping = on;
          draw.run();
        }
        live.postDelayed(this, 120);
      }
    });
  }

  private void rename(Track t, int index, Runnable done) {
    List<Part> parts = list(t);
    if (index >= parts.size()) return;
    Panel panel = new Panel(a, "구간 이름 바꾸기");
    Panel.Field field = panel.text("이름", parts.get(index).name)
        .rule(v -> v.isEmpty() ? "이름을 입력해 주세요" : null);
    panel.show("저장", () -> {
      parts.get(index).name = field.text();
      save(t, parts);
      done.run();
      return null;
    });
  }
}
