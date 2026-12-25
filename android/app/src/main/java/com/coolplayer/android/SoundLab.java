package com.coolplayer.android;

import android.content.*;
import android.widget.*;
import androidx.media3.common.PlaybackParameters;
import com.coolplayer.android.Library.Track;
import java.util.*;

final class SoundLab {
  static final int[] HZ = {
    20, 25, 31, 40, 50, 63, 80, 100, 125, 160, 200, 250, 315, 400, 500, 630, 800, 1000, 1250, 1600,
    2000, 2500, 3150, 4000, 5000, 6300, 8000, 10000, 12500, 16000, 20000
  };

  static int[] parse(String value) {
    int[] v = new int[66];
    v[1] = 100;
    String[] parts = value.split(",");
    if (parts.length == v.length)
      try {
        for (int i = 0; i < v.length; i++)
          v[i] =
              ToneProcessor.Profile.bound(
                  parts[i].trim(),
                  i == 0 ? 0 : i == 1 ? 0 : i >= 4 ? -12 : 0,
                  i == 0 ? 5 : i == 1 ? 200 : i == 2 ? 100 : i == 3 ? 60 : 12);
      } catch (NumberFormatException e) {
        return parse("");
      }
    return v;
  }

  static String encode(int[] v) {
    StringJoiner j = new StringJoiner(",");
    for (int n : v) j.add("" + n);
    return j.toString();
  }

  static String profile(SharedPreferences p, Track t) {
    String key = "studio.sound.";
    String base = p.getString(key + "base", "");
    if (t != null)
      base = p.getString(key + "track" + t.id, p.getString(key + "genre" + t.genre, base));
    return p.getString(key + "off", "").equals("1") ? "" : base;
  }

  /** Which entry decides how this song sounds: its own, its genre's, or the one for everything. */
  static String slot(SharedPreferences p, Track t) {
    if (t != null) {
      if (p.contains("studio.sound.track" + t.id)) return "track" + t.id;
      if (!t.genre.isEmpty() && p.contains("studio.sound.genre" + t.genre)) return "genre" + t.genre;
    }
    return "base";
  }

  /** The effects in force now, with the timetable and the main switch taken into account. */
  static String active(SharedPreferences p, Track t, String device, int hour) {
    if ("1".equals(p.getString("studio.sound.off", ""))) return "";
    String planned = SoundSchedule.at(p, device, hour);
    return planned == null ? profile(p, t) : planned;
  }

  static int bass(SharedPreferences p) {
    String v = p.getString("studio.sound.bass", "");
    return v.matches("\\d{1,2}") ? Math.min(12, Integer.parseInt(v)) : 0;
  }

  static PlaybackParameters pace(float speed, float pitch) {
    //noinspection Range (0 is replaced by 1 here)
    return new PlaybackParameters(
        speed >= .5f && speed <= 2 ? speed : 1, pitch >= .49f && pitch <= 2.01f ? pitch : 1);
  }

  static float ratio(int semitones) {
    return (float) Math.pow(2, semitones / 12.);
  }

  static int semitones(float pitch) {
    return (int) Math.round(12 * Math.log(pitch) / Math.log(2));
  }

  /** Stretches a ten-band curve over the 31 fine bands. */
  static int[] spread(int[] ten) {
    int[] out = new int[31];
    for (int i = 0; i < 31; i++) {
      double x = Math.log(HZ[i] / (double) ToneProcessor.HZ[0]) / Math.log(2);
      int k = (int) Math.max(0, Math.min(8, Math.floor(x)));
      double part = Math.max(0, Math.min(1, x - k));
      out[i] = (int) Math.round(ten[k] * (1 - part) + ten[k + 1] * part);
    }
    return out;
  }

  static final String[] CURVES = {"평평하게", "저음 강조", "보컬 강조", "고음 강조"};
  static final int[][] TEN = {
    new int[10],
    {5, 5, 4, 2, 0, 0, 0, 0, 0, 0},
    {-2, -2, -1, 0, 1, 3, 4, 2, 0, 0},
    {0, 0, 0, 0, 0, 0, 1, 3, 5, 5}
  };
  static final String[] MODES = {"스테레오", "모노", "좌우 바꾸기", "왼쪽만", "오른쪽만", "한쪽 소리 뒤집기"};

  /** The settings that differ from plain playback, in words. */
  static String words(MainActivity a, int[] v) {
    StringJoiner j = new StringJoiner(" · ");
    if (v[0] != 0) j.add(a.tr(MODES[v[0]]));
    if (v[1] != 100) j.add(a.tr(v[1] < 100 ? "공간 좁게" : "공간 넓게"));
    if (v[2] != 0) j.add(a.tr("밤 시간 모드"));
    if (v[3] != 0) j.add(a.tr("헤드폰 울림 줄이기"));
    for (int i = 4; i < v.length; i++) if (v[i] != 0) { j.add(a.tr("31칸 조절")); break; }
    return j.length() == 0 ? a.tr("원래 소리") : j.toString();
  }

  static final class Chain {
    final Signal.Filter[][] bands = new Signal.Filter[2][31];
    final int mode;
    final double width, compression, feed, release;
    final boolean active;
    double level = 1, lowL, lowR;

    Chain(String config, int rate) {
      int[] v = parse(config);
      mode = v[0];
      width = v[1] / 100.;
      compression = v[2] / 100.;
      feed = v[3] / 100.;
      release = 1 - Math.exp(-1. / (rate * .16));
      boolean eq = false;
      for (int c = 0; c < 2; c++)
        for (int k = 0; k < 31; k++) {
          int gain = v[4 + 31 * c + k];
          if (gain != 0) {
            eq = true;
            bands[c][k] = ToneProcessor.band(rate, HZ[k], 4.3, gain, false);
          }
        }
      active = eq || mode != 0 || width != 1 || compression != 0 || feed != 0;
    }

    /** Takes over the state of the chain it replaces, so moving a slider does not click. */
    void follow(Chain old) {
      if (old == null) return;
      level = compression > 0 ? old.level : 1;
      lowL = old.lowL;
      lowR = old.lowR;
      for (int c = 0; c < 2; c++)
        for (int k = 0; k < 31; k++) ToneProcessor.carry(bands[c][k], old.bands[c][k]);
    }

    void apply(double[] frame) {
      double l = frame[0], r = frame.length == 1 ? l : frame[1];
      for (Signal.Filter f : bands[0]) if (f != null) l = f.tick(l);
      for (Signal.Filter f : bands[1]) if (f != null) r = f.tick(r);
      lowL += .09 * (l - lowL);
      lowR += .09 * (r - lowR);
      double mid = (l + r) * .5, side = (l - r) * .5 * width;
      l = (mid + side + feed * lowR) / (1 + feed);
      r = (mid - side + feed * lowL) / (1 + feed);
      switch (mode) {
        case 1:
          l = r = (l + r) * .5;
          break;
        case 2:
          double tmp = l;
          l = r;
          r = tmp;
          break;
        case 3:
          r = l;
          break;
        case 4:
          l = r;
          break;
        case 5:
          r = -r;
          break;
      }
      if (compression > 0) {
        double peak = Math.max(Math.abs(l), Math.abs(r));
        double target = peak < 5800 ? 1 : Math.pow(5800 / peak, .8 * compression);
        level = Math.min(target, level + (1 - level) * release);
        l *= level;
        r *= level;
      }
      frame[0] = l;
      if (frame.length > 1) frame[1] = r;
    }
  }

  static final class Meter {
    volatile double l, r, phase, lufs;
    volatile int rate;
    int n;
    double ll, rr, lr, k;
    Signal.Filter[] f;

    void tick(double x, double y, int sr) {
      if (rate != sr) {
        rate = sr;
        f =
            new Signal.Filter[] {
              Signal.Filter.k(sr, true),
              Signal.Filter.k(sr, false),
              Signal.Filter.k(sr, true),
              Signal.Filter.k(sr, false)
            };
        n = 0;
        ll = rr = lr = k = 0;
      }
      x /= 32768;
      y /= 32768;
      ll += x * x;
      rr += y * y;
      lr += x * y;
      double a = f[1].tick(f[0].tick(x)), b = f[3].tick(f[2].tick(y));
      k += a * a + b * b;
      if (++n >= sr * .4) {
        l = 10 * Math.log10(Math.max(1e-10, ll / n));
        r = 10 * Math.log10(Math.max(1e-10, rr / n));
        phase = lr / Math.sqrt(Math.max(1e-12, ll * rr));
        lufs = -.691 + 10 * Math.log10(Math.max(1e-10, k / n));
        n = 0;
        ll = rr = lr = k = 0;
      }
    }
  }

  final Studio s;
  final MainActivity a;

  SoundLab(Studio s) {
    this.s = s;
    a = s.a;
  }

  private SheetDialog sheet;

  void show() {
    Panel panel = new Panel(a, "음향 효과");
    Runnable[] draw = new Runnable[1];
    draw[0] = () -> {
      panel.box.removeAllViews();
      fill(panel, draw[0]);
    };
    draw[0].run();
    sheet = panel.show();
  }

  private void fill(Panel panel, Runnable redraw) {
    Track t = a.current();
    SharedPreferences p = s.prefs();
    int[] v = parse(profile(p, t));
    boolean off = s.on("sound.off");
    if (off) System.arraycopy(parse(p.getString("studio.sound." + slot(p, t), "")), 0, v, 0, v.length);
    panel.toggle("음향 효과 사용", !off, on -> {
      s.put("sound.off", on ? "" : "1");
      redraw.run();
    });

    panel.section("속도와 음높이");
    PlaybackParameters now = a.player == null ? PlaybackParameters.DEFAULT : a.player.getPlaybackParameters();
    int[] pace = {Math.round(now.speed * 20), semitones(now.pitch)};
    Runnable apply = () -> {
      if (a.player == null) a.toast("재생 준비 중입니다. 잠시 후 다시 눌러 주세요.");
      else a.player.setPlaybackParameters(pace(pace[0] / 20f, ratio(pace[1])));
    };
    // Every change rebuilds the stretcher, so wait until the finger settles.
    Runnable soon = () -> {
      a.handler.removeCallbacks(apply);
      a.handler.postDelayed(apply, 150);
    };
    panel.slider("재생 속도", Math.max(10, Math.min(40, pace[0])), 10, 40,
        n -> String.format(Locale.ROOT, "%.2f×", n / 20f), n -> { pace[0] = n; soon.run(); });
    panel.slider("음높이", Math.max(-12, Math.min(12, pace[1])), -12, 12,
        n -> n == 0 ? "원래 높이" : BandBoard.gain(n), n -> { pace[1] = n; soon.run(); });
    panel.note("속도와 음높이는 모든 곡에 함께 적용됩니다. 음높이는 한 칸이 건반 하나만큼입니다.");

    panel.section("소리 바꾸기를 적용할 곡");
    String slot = slot(p, t);
    int scope = slot.startsWith("track") ? 2 : slot.startsWith("genre") ? 1 : 0;
    boolean genre = t != null && !t.genre.isEmpty();
    String[] names = t == null ? new String[] {"모든 곡"}
        : genre ? new String[] {"모든 곡", "이 장르에만 사용", "이 곡에만 사용"}
        : new String[] {"모든 곡", "이 곡에만 사용"};
    panel.chips(names, i -> (genre || i == 0 ? i : 2) == scope, true, (i, on) -> {
      Map<String, String> before = remember();
      int pick = genre || i == 0 ? i : 2;
      String config = encode(v);
      s.put("sound.track" + t.id, pick == 2 ? config : "");
      if (genre && pick != 2) s.put("sound.genre" + t.genre, pick == 1 ? config : "");
      redraw.run();
      if (pick < scope) SheetUndo.show(a, sheet, "따로 저장한 소리를 지웠습니다", () -> {
        restore(before);
        redraw.run();
      });
    });
    a.space(panel.box, 8);
    TextView kept = a.text("", 13, a.muted);
    kept.setPadding(a.dp(4), a.dp(2), a.dp(4), a.dp(4));
    kept.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
    Runnable tell = () -> kept.setText(
        a.tr(scope == 2 ? "이 곡에 저장된 소리" : scope == 1 ? "이 장르에 저장된 소리" : "모든 곡에 쓰는 소리")
            + (scope == 1 ? " (" + t.genre + ")" : "") + "\n" + words(a, v));
    tell.run();
    panel.view(kept);
    Runnable save = () -> {
      s.put("sound." + slot, encode(v));
      if (s.on("sound.off")) s.put("sound.off", "");
      tell.run();
    };
    PlaybackTools tools = a.audioPanel.tools();
    int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
    if (!off && SoundSchedule.at(p, tools == null ? ToneProcessor.GLOBAL : tools.device, hour) != null)
      panel.note("지금은 시간대별 소리가 먼저 적용되고 있습니다. 아래에서 바꾸는 소리는 그 시간이 지나면 들립니다.");

    panel.choice("나오는 방식", MODES, v[0], i -> { v[0] = i; save.run(); });
    panel.slider("공간감", v[1], 0, 200,
        n -> n == 100 ? "원래대로" : a.tr(n < 100 ? "좁게" : "넓게") + " " + n + "%", n -> { v[1] = n; save.run(); });
    panel.slider("밤 시간 모드", v[2], 0, 100, n -> n == 0 ? "끔" : n + "%", n -> { v[2] = n; save.run(); });
    panel.note("큰 소리를 눌러 작은 소리와 차이를 줄입니다. 밤에 작게 들을 때 좋습니다.");
    panel.slider("헤드폰 울림 줄이기", v[3], 0, 60, n -> n == 0 ? "끔" : n + "%", n -> { v[3] = n; save.run(); });
    panel.note("양쪽 소리를 조금 섞어 스피커로 듣는 것처럼 들려줍니다.");

    panel.section("곡과 곡 사이");
    panel.slider("부드럽게 잇기", Overlap.seconds(s.get("overlap")), 0, 12,
        n -> n == 0 ? "끔" : String.format(a.tr("%d초"), n), n -> s.put("overlap", n == 0 ? "" : "" + n));
    panel.note("앞 곡이 작아지는 동안 다음 곡이 커집니다. 운전 중이거나 취침 타이머를 켠 동안에는 쓰지 않습니다.");

    panel.section("음질");
    panel.toggle("고음질 음원을 원본 그대로 재생", !p.contains(SoundPath.PLAIN), on -> {
      if (on) p.edit().remove(SoundPath.PLAIN).apply();
      else p.edit().putString(SoundPath.PLAIN, "1").apply();
      a.toast("다음에 재생하는 곡부터 적용됩니다");
    });
    if (tools != null && a.player != null && a.player.isPlaying() && tools.tone.rate > 0)
      panel.note(a.tr(tools.tone.fine ? "소리를 깎지 않고 그대로 내보내는 중" : "일반 방식으로 내보내는 중") + " · "
          + String.format(Locale.ROOT, "%.4g kHz", tools.tone.rate / 1000f));

    panel.section("더 보기");
    panel.action("eq", "이퀄라이저", a.audioPanel::equalizer);
    panel.action("clock", "시간대별 소리", () -> new SoundSchedule(s).show());
    panel.action("wave", "지금 나오는 소리 크기 보기", this::meter);
    panel.action("history", "모두 처음으로 되돌리기", () -> {
      Map<String, String> before = remember();
      PlaybackParameters old = a.player == null ? null : a.player.getPlaybackParameters();
      SharedPreferences.Editor e = p.edit();
      for (String k : before.keySet()) e.remove(k);
      e.apply();
      if (a.player != null) a.player.setPlaybackParameters(PlaybackParameters.DEFAULT);
      redraw.run();
      SheetUndo.show(a, sheet, "음향 효과를 처음으로 되돌렸습니다", () -> {
        restore(before);
        if (old != null && a.player != null) a.player.setPlaybackParameters(old);
        redraw.run();
      });
    });
  }

  /** Everything this page can change, including the entries of single songs and genres. */
  Map<String, String> remember() {
    Map<String, String> all = new TreeMap<>();
    for (Map.Entry<String, ?> e : s.prefs().getAll().entrySet())
      if ((e.getKey().startsWith("studio.sound.") && !e.getKey().equals("studio.sound.bass")
          || e.getKey().equals("studio.overlap")) && e.getValue() instanceof String)
        all.put(e.getKey(), (String) e.getValue());
    return all;
  }

  void restore(Map<String, String> before) {
    SharedPreferences.Editor e = s.prefs().edit();
    for (String k : remember().keySet()) e.remove(k);
    for (Map.Entry<String, String> old : before.entrySet()) e.putString(old.getKey(), old.getValue());
    e.apply();
  }

  void editBands() {
    editBands(() -> {});
  }

  /** Fine sliders for both ears. Everything is heard and stored while it moves. */
  void editBands(Runnable closed) {
    SharedPreferences p = s.prefs();
    Track t = a.current();
    String slot = slot(p, t);
    int[] v = parse(p.getString("studio.sound." + slot, ""));
    int[] side = {2};
    Panel panel = new Panel(a, "31칸 이퀄라이저");
    SheetDialog[] open = new SheetDialog[1];
    BandBoard[] board = new BandBoard[1];
    Runnable save = () -> {
      s.put("sound." + slot, encode(v));
      if (s.on("sound.off")) s.put("sound.off", "");
    };
    Runnable show = () -> board[0].set(Arrays.copyOfRange(v, side[0] == 1 ? 35 : 4, side[0] == 1 ? 66 : 35));
    java.util.function.BiConsumer<String, Runnable> change = (message, act) -> {
      int[] before = v.clone();
      act.run();
      if (Arrays.equals(before, v)) return;
      save.run();
      show.run();
      SheetUndo.show(a, open[0], message, () -> {
        System.arraycopy(before, 0, v, 0, v.length);
        save.run();
        show.run();
      });
    };
    panel.action("left", "이전 화면으로 돌아가기", panel::dismiss);
    if (!slot.equals("base")) panel.note(slot.startsWith("track")
        ? "이 곡에만 쓰는 소리를 바꾸고 있습니다." : "이 장르에만 쓰는 소리를 바꾸고 있습니다.");
    panel.choice("어느 쪽", new String[] {"왼쪽", "오른쪽", "양쪽 함께"}, side[0], i -> {
      side[0] = i;
      show.run();
    });
    a.space(panel.box, 12);
    board[0] = new BandBoard(a, HZ, Arrays.copyOfRange(v, 4, 35), (band, gain) -> {
      if (side[0] != 1) v[4 + band] = gain;
      if (side[0] != 0) v[35 + band] = gain;
      save.run();
    });
    panel.view(board[0]);
    panel.note("왼쪽이 낮은 소리, 오른쪽이 높은 소리입니다. 막대를 위아래로 끌고, 옆으로 밀면 나머지가 보입니다.");
    panel.section("빠른 선택");
    LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(-1, -2);
    Panel.Flow keys = new Panel.Flow(a);
    for (int i = 0; i < CURVES.length; i++) {
      int[] curve = spread(TEN[i]);
      keys.addView(a.button(CURVES[i], () -> change.accept("이퀄라이저를 바꿨습니다", () -> {
        for (int k = 0; k < 31; k++) {
          if (side[0] != 1) v[4 + k] = curve[k];
          if (side[0] != 0) v[35 + k] = curve[k];
        }
      })));
    }
    panel.box.addView(keys, wide);
    panel.section("양쪽 맞추기");
    panel.action("right", "왼쪽을 오른쪽에 복사", () -> change.accept("왼쪽을 오른쪽에 복사했습니다",
        () -> System.arraycopy(v, 4, v, 35, 31)));
    panel.action("left", "오른쪽을 왼쪽에 복사", () -> change.accept("오른쪽을 왼쪽에 복사했습니다",
        () -> System.arraycopy(v, 35, v, 4, 31)));
    panel.onClose(closed);
    open[0] = panel.show();
  }

  void meter() {
    PlaybackTools tools = a.audioPanel.tools();
    if (tools == null) {
      a.toast("먼저 곡을 재생하세요");
      return;
    }
    ToneProcessor tone = tools.tone;
    Meter m = new Meter();
    tone.meter = m;
    Panel panel = new Panel(a, "지금 나오는 소리 크기");
    TextView state = a.text("재생 대기 중", 15, a.ink);
    state.setPadding(a.dp(4), 0, a.dp(4), a.dp(10));
    panel.view(state);
    ProgressBar[] bars = new ProgressBar[3];
    TextView[] values = new TextView[3];
    String[] names = {"왼쪽", "오른쪽", "귀에 느껴지는 크기"};
    for (int i = 0; i < 3; i++) {
      LinearLayout head = a.row();
      head.setPadding(a.dp(4), a.dp(10), a.dp(4), a.dp(6));
      head.addView(a.text(names[i], 14, a.muted), new LinearLayout.LayoutParams(0, -2, 1));
      head.addView(values[i] = a.text("", 14, a.ink));
      panel.view(head);
      bars[i] = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
      bars[i].setMax(60);
      bars[i].setProgressTintList(android.content.res.ColorStateList.valueOf(a.accent));
      panel.view(bars[i]);
    }
    TextView warning = a.text("", 13, a.muted);
    warning.setPadding(a.dp(4), a.dp(14), a.dp(4), 0);
    panel.view(warning);
    panel.onClose(() -> {
      if (tone.meter == m) tone.meter = null;
    });
    SheetDialog dialog = panel.show();
    state.post(new Runnable() {
      public void run() {
        if (!dialog.isShowing()) return;
        if (m.rate > 0) {
          state.setText(a.tr(tone.fine ? "소리를 깎지 않고 그대로 내보내는 중" : "일반 방식으로 내보내는 중") + " · "
              + String.format(Locale.ROOT, "%.4g kHz", m.rate / 1000f));
          double[] now = {m.l, m.r, m.lufs};
          for (int i = 0; i < 3; i++) {
            bars[i].setProgress((int) Math.max(0, Math.min(60, 60 + now[i])));
            values[i].setText(now[i] <= -99 ? a.tr("조용함") : String.format(Locale.ROOT, "%.0f dB", now[i]));
          }
          warning.setText(a.tr(m.phase < -.4
              ? "양쪽 소리가 서로 지우고 있습니다. 스피커 하나로 들으면 작게 들릴 수 있습니다."
              : "0에 가까울수록 큰 소리입니다."));
        }
        state.postDelayed(this, 250);
      }
    });
  }

  static List<Track> shuffle(
      List<Track> songs,
      Listening.Report r,
      long now,
      boolean recent,
      boolean favorites,
      Random rng) {
    List<Track> rest = new ArrayList<>(), result = new ArrayList<>();
    for (Track t : songs)
      if (!t.missing && (!recent || now - r.get(t.id).last >= 86400000L)) rest.add(t);
    Collections.shuffle(rest, rng);
    Track prev = null;
    while (!rest.isEmpty()) {
      int pick = 0;
      double high = Double.NEGATIVE_INFINITY;
      for (int i = 0; i < Math.min(40, rest.size()); i++) {
        Track t = rest.get(i);
        Listening.Row row = r.get(t.id);
        double score =
            rng.nextDouble() * 2 + (favorites && t.favorite ? 2 : 0) - Math.log1p(row.plays);
        if (prev != null) {
          if (!t.artist.isEmpty() && prev.artist.equalsIgnoreCase(t.artist)) score -= 20;
          if (!t.album.isEmpty() && prev.album.equalsIgnoreCase(t.album)) score -= 12;
          int bpm = r.get(prev.id).bpm;
          if (bpm > 0 && row.bpm > 0) score -= Math.min(4, Math.abs(row.bpm - bpm) / 15.);
        }
        if (score > high) {
          pick = i;
          high = score;
        }
      }
      Collections.swap(rest, pick, rest.size() - 1);
      prev = rest.remove(rest.size() - 1);
      result.add(prev);
    }
    return result;
  }

  void mix() {
    LinearLayout box = a.column();
    s.toggle(box, "24시간 내 재생곡 제외", "avoid24");
    s.toggle(box, "즐겨찾기 우선", "weight");
    new SheetDialog.Builder(a)
        .setTitle("스마트 셔플")
        .setView(box)
        .setPositiveButton(
            "순서 미리보기",
            (d, w) -> {
              List<Track> all = new ArrayList<>(a.library.tracks);
              s.report(
                  all,
                  r -> {
                    boolean recent = s.on("avoid24"), fav = s.on("weight");
                    a.searchIo.execute(
                        () -> {
                          List<Track> mix =
                              shuffle(
                                  all, r, System.currentTimeMillis(), recent, fav, new Random());
                          a.organizer.ui(() -> s.preview("스마트 셔플", mix));
                        });
                  });
            })
        .setNegativeButton("취소", null)
        .show();
  }
}
