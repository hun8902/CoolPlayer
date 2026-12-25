package com.coolplayer.android;

import android.content.SharedPreferences;
import android.os.SystemClock;
import android.widget.*;
import java.util.*;

/** The small sheets opened while listening: when to stop, how fast to play, and when the lyrics appear. */
final class QuickSheets {
  static final int[] MINUTES = {15, 30, 45, 60, 90};
  /** Stored as "n" and a number; 1 is the end of this song, 2 the end of this album. */
  private static final String[] SONG_STOPS = {"n1", "2", "n3", "n5", "n10"};

  static String speed(float value) {
    String text = String.format(Locale.ROOT, "%.2f", value);
    return text.replaceFirst("\\.?0+$", "") + "×";
  }

  private static SharedPreferences prefs(MainActivity a) { return a.getSharedPreferences("settings", 0); }

  static int songs(String stop) {
    if (stop.equals("1")) return 1;
    return stop.matches("n\\d{1,3}") ? Integer.parseInt(stop.substring(1)) : 0;
  }

  /** What the timer is waiting for, or nothing when it is off. */
  static String timer(MainActivity a) {
    long left = prefs(a).getLong("sleepEnd", 0) - System.currentTimeMillis();
    if (left > 0) {
      long seconds = (left + 999) / 1000;
      return seconds >= 3600 ? String.format(Locale.getDefault(), a.tr("%1$d시간 %2$d분 남음"), seconds / 3600, seconds % 3600 / 60)
          : seconds >= 60 ? String.format(Locale.getDefault(), a.tr("%1$d분 %2$d초 남음"), seconds / 60, seconds % 60)
          : String.format(Locale.getDefault(), a.tr("%d초 남음"), seconds);
    }
    String stop = prefs(a).getString("studio.stop", "");
    if (stop.equals("2")) return a.tr("앨범이 끝나면 멈춤");
    int songs = songs(stop);
    return songs == 0 ? "" : songs == 1 ? a.tr("이 곡이 끝나면 멈춤")
        : String.format(Locale.getDefault(), a.tr("%d곡 더 듣고 멈춤"), songs);
  }

  static void minutes(MainActivity a, long minutes) {
    prefs(a).edit().remove("studio.stop")
        .putLong("sleepEnd", minutes == 0 ? 0 : System.currentTimeMillis() + minutes * 60_000).apply();
    a.startService(PlaybackCommands.command(a, PlaybackService.SLEEP).putExtra("minutes", minutes));
  }

  private static void songs(MainActivity a, String stop) {
    minutes(a, 0);
    prefs(a).edit().putString("studio.stop", stop).apply();
  }

  static void sleep(MainActivity a) {
    Panel panel = new Panel(a, "취침 타이머");
    SheetDialog[] sheet = {null};
    TextView[] status = {null};
    Runnable draw = new Runnable() {
      public void run() {
        panel.box.removeAllViews();
        String now = timer(a), stop = prefs(a).getString("studio.stop", "");
        status[0] = a.text(now.isEmpty() ? a.tr("꺼짐") : now, 22, now.isEmpty() ? a.muted : a.accent);
        status[0].setTypeface(null, android.graphics.Typeface.BOLD);
        status[0].setPadding(a.dp(4), 0, 0, a.dp(8));
        panel.view(status[0]);
        long left = prefs(a).getLong("sleepEnd", 0) - System.currentTimeMillis();
        if (!now.isEmpty()) {
          LinearLayout row = a.row();
          if (left > 0) row.addView(a.pages.link("add", "10분 더", () -> {
            minutes(a, Math.min(1440, (left + 59_999) / 60_000 + 10));
            run();
          }), new LinearLayout.LayoutParams(0, -2, 1));
          row.addView(a.pages.link("close", "타이머 끄기", () -> {
            minutes(a, 0);
            run();
          }), new LinearLayout.LayoutParams(0, -2, 1));
          panel.view(row);
        }
        panel.section("시간이 지나면");
        String[] names = new String[MINUTES.length + 1];
        for (int i = 0; i < MINUTES.length; i++) names[i] = String.format(Locale.getDefault(), a.tr("%d분"), MINUTES[i]);
        names[MINUTES.length] = a.tr("직접 입력");
        panel.chips(names, i -> false, false, (i, on) -> {
          if (i < MINUTES.length) {
            minutes(a, MINUTES[i]);
            run();
            return;
          }
          Panel own = new Panel(a, "취침 타이머");
          Panel.Field minutes = own.number("몇 분 뒤에 멈출까요?", "", 1, 1440, false);
          own.show("시작", () -> {
            minutes(a, minutes.number());
            run();
            return null;
          });
          run();
        });
        panel.section("듣던 곡이 끝나면");
        panel.chips(new String[] {"이 곡까지", "이 앨범까지", "3곡 더", "5곡 더", "10곡 더"},
            i -> SONG_STOPS[i].equals(stop) || i == 0 && stop.equals("1"), true, (i, on) -> {
              songs(a, SONG_STOPS[i]);
              run();
            });
        panel.space(8);
        panel.toggle("마지막 15초 동안 점점 작게", !"0".equals(prefs(a).getString("studio.fade", "")),
            on -> prefs(a).edit().putString("studio.fade", on ? "1" : "0").apply());
      }
    };
    draw.run();
    sheet[0] = panel.onClose(a::render).show();
    a.handler.post(new Runnable() {
      private boolean running = !timer(a).isEmpty();
      public void run() {
        if (a.destroyed || !sheet[0].isShowing()) return;
        String now = timer(a);
        if (running != !now.isEmpty()) {
          running = !running;
          draw.run();
        } else if (running) status[0].setText(now);
        a.handler.postAtTime(this, SystemClock.uptimeMillis() + 500);
      }
    });
  }

  static void speed(MainActivity a) {
    if (a.player == null) { a.toast("재생 준비 중입니다. 잠시 후 다시 눌러 주세요."); return; }
    Panel panel = new Panel(a, "재생 속도");
    float now = a.player.getPlaybackParameters().speed;
    float[] presets = {.75f, 1, 1.25f, 1.5f, 2};
    Panel.Flow[] keys = new Panel.Flow[1];
    Panel.Dial dial = panel.slider("속도", Math.round(now * 20), 10, 60, v -> speed(v / 20f), v -> {
      if (a.player != null) a.player.setPlaybackSpeed(v / 20f);
      panel.mark(keys[0], i -> Math.round(presets[i] * 20) == v);
    });
    // A speed set elsewhere may lie between two steps; show what is really heard.
    dial.readout.setText(speed(now));
    String[] names = new String[presets.length];
    for (int i = 0; i < names.length; i++) names[i] = speed(presets[i]);
    panel.space(6);
    keys[0] = panel.chips(names, i -> Math.abs(presets[i] - now) < .001f, true, (i, on) -> dial.bar.setProgress(Math.round(presets[i] * 20) - 10));
    panel.note("");
    panel.note("바꾼 속도는 다시 바꿀 때까지 모든 곡에 적용됩니다. 음높이는 그대로입니다.");
    panel.onClose(a::render).show();
  }

  static void lyricOffset(MainActivity a) {
    Library.Track t = a.current();
    if (t == null) return;
    List<Lyrics.Line> lines = Lyrics.parse(t.lyrics);
    if (lines.isEmpty()) {
      boolean none = t.lyrics.trim().isEmpty();
      MainActivity.Actions menu = a.new Actions();
      menu.add(none ? "가사 찾기" : "싱크 가사 찾기", () -> a.findLyrics(t));
      if (!none) menu.add("싱크 자동 맞춤", () -> LyricTiming.draft(a, t.copy()));
      menu.show(none ? "아직 가사가 없습니다" : "이 가사에는 시간 정보가 없습니다");
      return;
    }
    String key = "offset:" + t.id;
    long saved = prefs(a).getLong(key, 0);
    int limit = (int) Math.max(100, Math.abs(saved) / 100 + 20);
    Panel panel = new Panel(a, "가사 싱크 조절");
    TextView line = a.text("", 20, a.accent);
    line.setTypeface(null, android.graphics.Typeface.BOLD);
    line.setMinLines(2);
    line.setGravity(android.view.Gravity.CENTER);
    panel.view(line);
    Panel.Dial dial = panel.slider("가사가 나오는 때", (int) (saved / 100), -limit, limit, v -> v == 0 ? "그대로"
        : String.format(Locale.getDefault(), a.tr(v < 0 ? "%.1f초 빠르게" : "%.1f초 늦게"), Math.abs(v) / 10f), v -> {
          if (v == 0) prefs(a).edit().remove(key).apply();
          else prefs(a).edit().putLong(key, v * 100L).apply();
          a.updatePlayback();
        });
    LinearLayout row = a.row();
    row.addView(a.button("0.5초 빠르게", () -> dial.bar.setProgress(dial.bar.getProgress() - 5)), new LinearLayout.LayoutParams(0, a.dp(50), 1));
    row.addView(a.button("그대로", () -> dial.bar.setProgress(limit)), new LinearLayout.LayoutParams(0, a.dp(50), 1));
    row.addView(a.button("0.5초 늦게", () -> dial.bar.setProgress(dial.bar.getProgress() + 5)), new LinearLayout.LayoutParams(0, a.dp(50), 1));
    panel.view(row);
    panel.note("");
    panel.note("노래보다 가사가 먼저 나오면 늦게, 뒤처지면 빠르게 옮기세요. 이 곡에만 적용됩니다.");
    panel.action("lyrics", "일부 줄만 시간 옮기기", () -> { panel.dismiss(); new Practice(a.studio).move(t); });
    SheetDialog sheet = panel.show();
    a.handler.post(new Runnable() {
      public void run() {
        if (a.destroyed || !sheet.isShowing()) return;
        if (a.current() != t) { sheet.dismiss(); return; }
        int at = Lyrics.active(lines, a.player.getCurrentPosition() - prefs(a).getLong(key, 0));
        String words = at < 0 || lines.get(at).text.trim().isEmpty() ? "♪" : lines.get(at).text;
        if (!words.contentEquals(line.getText())) line.setText(words);
        a.handler.postDelayed(this, 60);
      }
    });
  }
}
