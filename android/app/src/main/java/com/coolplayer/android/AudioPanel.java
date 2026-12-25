package com.coolplayer.android;

import android.content.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

final class AudioPanel {
  final MainActivity a;

  AudioPanel(MainActivity a) {
    this.a = a;
  }

  SharedPreferences prefs() {
    return a.getSharedPreferences("settings", 0);
  }

  PlaybackTools tools() {
    PlaybackService live = PlaybackService.active();
    return live == null ? null : live.tools;
  }

  void settings(LinearLayout group, LinearLayout records) {
    SharedPreferences s = prefs();
    a.settingRow(
        group,
        "settings",
        "음량 평준화",
        s.getBoolean("normalize", false) ? LOUDNESS[loudness()] : "끔",
        this::normalize);
    a.settingSwitch(
        group,
        "무음 구간 건너뛰기",
        s.getBoolean("skipSilence", false),
        v -> s.edit().putBoolean("skipSilence", v).apply());
    a.settingRow(group, "repeat", "A–B 구간 반복", "", this::loop);
    a.settingRow(records, "queue", "스마트 재생목록", "", this::mixes);
    a.settingRow(records, "settings", "청취 통계", "", () -> report(8));
  }

  void loop() {
    Library.Track t = a.current();
    if (tools() == null || t == null) {
      a.toast("먼저 곡을 재생해 주세요.");
      return;
    }
    new Sections(a.studio).show(t);
  }

  static final int[] TARGETS = {-18, -14, -11};
  static final String[] LOUDNESS = {"조용하게", "보통", "크게"};

  private int loudness() {
    int target = prefs().getInt("targetLufs", -14);
    return target <= -17 ? 0 : target >= -12 ? 2 : 1;
  }

  void normalize() {
    SharedPreferences s = prefs();
    Panel panel = new Panel(a, "음량 평준화");
    panel.note("곡마다 다른 소리 크기를 비슷하게 맞춥니다. 곡을 재생하면 기기 안에서 크기를 재고, 다음부터는 처음부터 맞춰 들려줍니다.");
    panel.toggle("음량 자동 평준화", s.getBoolean("normalize", false),
        v -> s.edit().putBoolean("normalize", v).apply());
    panel.choice("맞출 크기", LOUDNESS, loudness(),
        i -> s.edit().putInt("targetLufs", TARGETS[i]).putBoolean("normalize", true).apply());
    panel.space(8);
    panel.toggle("큰 소리가 깨지지 않게 막기", s.getBoolean("limitGain", true),
        v -> s.edit().putBoolean("limitGain", v).apply());
    panel.toggle("앨범 안의 크기 차이는 그대로 두기", s.getBoolean("albumGain", false),
        v -> s.edit().putBoolean("albumGain", v).apply());
    Library.Track t = a.current();
    AnalysisStore.Value db = AnalysisStore.get(t);
    if (db != null) {
      panel.section("지금 곡");
      float gain = Signal.gain(a, t);
      panel.note(t.title + "\n" + (gain == 0 ? a.tr("크기를 바꾸지 않습니다")
          : String.format(a.tr(gain < 0 ? "%.1f만큼 줄여서 들려줍니다" : "%.1f만큼 키워서 들려줍니다"), Math.abs(gain)))
          + (db.bpm > 0 ? " · " + db.bpm + " BPM" : ""));
    }
    panel.section("모든 곡 미리 재기");
    TextView state = a.text(AnalysisJob.status(a), 13, a.muted);
    state.setPadding(a.dp(4), 0, a.dp(4), a.dp(8));
    panel.view(state);
    TextView[] key = new TextView[1];
    key[0] = a.button(AnalysisJob.pending(a) ? "분석 일시 정지" : "전체 곡 분석", () -> {
      analyze();
      key[0].setText(a.tr(AnalysisJob.pending(a) ? "분석 일시 정지" : "전체 곡 분석"));
      state.setText(a.tr(AnalysisJob.status(a)));
    });
    panel.view(key[0]);
    panel.toggle("충전 중에만 전체 곡 분석", s.getBoolean("chargeOnly", false), v -> {
      s.edit().putBoolean("chargeOnly", v).apply();
      if (AnalysisJob.pending(a)) AnalysisJob.launch(a);
    });
    panel.onClose(() -> {
      if (!a.destroyed) a.render();
    });
    panel.show();
  }

  void analyze() {
    if (AnalysisJob.pending(a)) {
      AnalysisJob.pause(a);
      a.toast("분석을 멈췄습니다. 끝난 곡은 다시 분석하지 않습니다.");
    } else {
      AnalysisJob.launch(a);
      a.toast("전체 분석을 예약했습니다. 음량 평준화에서 진행률을 확인하세요.");
    }
  }

  static final int OFF = 0, SIMPLE = 1, FULL = 2;

  int mode() {
    SharedPreferences s = prefs();
    return s.getBoolean("advancedEq", false) ? FULL : s.getInt("eqPreset", 0) > 0 ? SIMPLE : OFF;
  }

  void mode(int next) {
    SharedPreferences s = prefs();
    int simple = s.getInt("eqPreset", 0);
    SharedPreferences.Editor e = s.edit().putBoolean("advancedEq", next == FULL);
    if (next == OFF) e.putInt("eqPreset", 0);
    if (next == OFF && simple > 0) e.putString("studio.eq.last", "" + simple);
    if (next == SIMPLE && simple <= 0) {
      String last = s.getString("studio.eq.last", "");
      e.putInt("eqPreset", last.matches("[1-9]|1[01]") ? Integer.parseInt(last) : 1);
    }
    e.apply();
  }

  /** Built-in curves by name, then the saved ones. */
  Map<String, String> curves() {
    Map<String, String> out = new LinkedHashMap<>();
    for (int i = 0; i < SoundLab.CURVES.length; i++) out.put(SoundLab.CURVES[i], curve(i).save());
    TreeMap<String, String> own = new TreeMap<>();
    for (Map.Entry<String, ?> e : prefs().getAll().entrySet())
      if (e.getKey().startsWith("preset.") && e.getValue() instanceof String)
        own.put(e.getKey().substring(7), (String) e.getValue());
    out.putAll(own);
    return out;
  }

  static ToneProcessor.Profile curve(int index) {
    ToneProcessor.Profile p = new ToneProcessor.Profile();
    p.db = SoundLab.TEN[index].clone();
    int top = 0;
    for (int v : p.db) top = Math.max(top, v);
    p.preamp = -top;
    return p;
  }

  /** The name of the curve in use, or null when it has been changed by hand. */
  String matching(ToneProcessor.Profile p) {
    String now = p.save();
    for (Map.Entry<String, String> e : curves().entrySet())
      if (new ToneProcessor.Profile(e.getValue()).save().equals(now)) return e.getKey();
    return null;
  }

  private String device() {
    PlaybackTools tools = tools();
    return tools == null ? ToneProcessor.GLOBAL : tools.device;
  }

  /** Where the full equalizer reads its sliders from now. */
  private String key(String device) {
    return prefs().contains("tone." + device) ? device : ToneProcessor.GLOBAL;
  }

  String baseName() {
    SharedPreferences s = prefs();
    int mode = mode();
    if (mode == OFF) return a.tr("끔");
    if (mode == SIMPLE) return a.tr(AppEqualizer.NAMES[Math.min(AppEqualizer.NAMES.length - 1, s.getInt("eqPreset", 0))]);
    String name = matching(ToneProcessor.profile(s, device()));
    return name == null ? a.tr("직접 조절") : a.tr(name);
  }

  String eqStatus(String device, String label) {
    SharedPreferences s = prefs();
    int mode = mode();
    StringBuilder b = new StringBuilder(a.tr(mode == OFF ? "끔" : mode == SIMPLE ? "간단" : "고급"));
    if (mode != OFF) b.append(" · ").append(baseName());
    if (mode == FULL) b.append(" · ").append(key(device).equals(ToneProcessor.GLOBAL) ? a.tr("모든 기기") : label);
    int bass = SoundLab.bass(s);
    if (bass > 0) b.append("\n").append(a.tr("저음 더하기")).append(" +").append(bass);
    Library.Track t = a.current();
    int[] fine = SoundLab.parse(SoundLab.active(s, t, device, Calendar.getInstance().get(Calendar.HOUR_OF_DAY)));
    for (int i = 4; i < fine.length; i++)
      if (fine[i] != 0) {
        String slot = SoundLab.slot(s, t);
        boolean planned = SoundSchedule.at(s, device, Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) != null;
        b.append("\n").append(a.tr("31칸 이퀄라이저")).append(" · ").append(a.tr(planned ? "시간대별 소리"
            : slot.startsWith("track") ? "이 곡에만" : slot.startsWith("genre") ? "이 장르에만" : "모든 곡"));
        break;
      }
    return b.toString();
  }

  private SheetDialog eq;

  void equalizer() {
    Panel panel = new Panel(a, "이퀄라이저");
    Runnable[] draw = new Runnable[1];
    draw[0] = () -> {
      panel.box.removeAllViews();
      fill(panel, draw[0]);
    };
    draw[0].run();
    panel.onClose(() -> {
      if (!a.destroyed && !a.now) a.render();
    });
    eq = panel.show();
  }

  /** Every equalizer setting as it stands, so that any change can be taken back in one step. */
  private Runnable snapshot(Runnable redraw) {
    SharedPreferences s = prefs();
    Map<String, Object> before = new HashMap<>();
    for (Map.Entry<String, ?> e : s.getAll().entrySet()) if (equalizerKey(e.getKey())) before.put(e.getKey(), e.getValue());
    return () -> {
      SharedPreferences.Editor e = s.edit();
      for (String k : s.getAll().keySet()) if (equalizerKey(k) && !before.containsKey(k)) e.remove(k);
      for (Map.Entry<String, Object> old : before.entrySet()) {
        Object v = old.getValue();
        if (v instanceof Boolean) e.putBoolean(old.getKey(), (Boolean) v);
        else if (v instanceof Integer) e.putInt(old.getKey(), (Integer) v);
        else e.putString(old.getKey(), String.valueOf(v));
      }
      e.apply();
      redraw.run();
    };
  }

  private static boolean equalizerKey(String k) {
    return k.startsWith("tone.") || k.startsWith("preset.") || k.equals("eqPreset")
        || k.equals("advancedEq") || k.equals("studio.sound.bass") || k.equals("studio.eq.last");
  }

  private void fill(Panel panel, Runnable redraw) {
    SharedPreferences s = prefs();
    PlaybackTools tools = tools();
    String device = device(), label = tools == null ? a.tr("기본 출력") : tools.label;
    LinearLayout card = a.column();
    card.setBackground(a.dockSurface(16));
    card.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
    card.addView(a.text("지금 쓰는 소리", 13, a.muted));
    a.space(card, 5);
    TextView status = a.text(eqStatus(device, label), 15, a.ink);
    status.setLineSpacing(a.dp(3), 1);
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    card.addView(status);
    if (tools != null) card.addView(new Spectrum(tools.tone), new LinearLayout.LayoutParams(-1, a.dp(52)));
    panel.view(card);
    Runnable tell = () -> status.setText(eqStatus(device, label));

    int mode = mode();
    panel.choice("조절 방식", new String[] {"끔", "간단", "고급"}, mode, i -> {
      Runnable undo = snapshot(redraw);
      mode(i);
      redraw.run();
      SheetUndo.show(a, eq, "조절 방식을 바꿨습니다", undo);
    });
    if (mode == SIMPLE) {
      String[] names = Arrays.copyOfRange(AppEqualizer.NAMES, 1, AppEqualizer.NAMES.length);
      panel.choice("소리 고르기", names, s.getInt("eqPreset", 0) - 1, i -> {
        Runnable undo = snapshot(redraw);
        s.edit().putInt("eqPreset", i + 1).apply();
        tell.run();
        SheetUndo.show(a, eq, "이퀄라이저를 바꿨습니다", undo);
      });
    }
    if (mode == FULL) full(panel, redraw, tell, device, label);
    a.space(panel.box, 8);
    panel.slider("저음 더하기", SoundLab.bass(s), 0, 12, n -> n == 0 ? "끔" : "+" + n, n -> {
      a.studio.put("sound.bass", n == 0 ? "" : "" + n);
      tell.run();
    });
    if (mode != FULL) panel.note("이퀄라이저를 꺼 두어도 저음은 따로 더할 수 있습니다.");
    panel.section("더 자세히");
    panel.action("wave", "31칸 이퀄라이저 (왼쪽·오른쪽 따로)", () -> new SoundLab(a.studio).editBands(redraw));
    panel.action("clock", "시간대별 소리", () -> new SoundSchedule(a.studio).show());
    panel.action("tools", "음향 효과", () -> new SoundLab(a.studio).show());
  }

  private void full(Panel panel, Runnable redraw, Runnable tell, String device, String label) {
    SharedPreferences s = prefs();
    String key = key(device);
    if (!device.equals(ToneProcessor.GLOBAL))
      panel.choice("적용할 기기", new String[] {"모든 기기", a.tr("이 기기만") + " (" + label + ")"},
          key.equals(ToneProcessor.GLOBAL) ? 0 : 1, i -> {
            Runnable undo = snapshot(redraw);
            if (i == 0) s.edit().remove("tone." + device).apply();
            else s.edit().putString("tone." + device, ToneProcessor.profile(s, device).save()).apply();
            redraw.run();
            SheetUndo.show(a, eq, i == 0 ? "모든 기기에 같은 소리를 씁니다" : "이 기기에만 쓰는 소리를 만들었습니다", undo);
          });
    ToneProcessor.Profile p = ToneProcessor.profile(s, device);
    Panel.Flow[] keys = new Panel.Flow[1];
    Runnable apply = () -> {
      s.edit().putString("tone." + key, p.save()).apply();
      tell.run();
      // Changed by hand: no name fits any more, and the same name can be chosen again to go back.
      for (int i = 0; i < keys[0].getChildCount(); i++) {
        TextView name = (TextView) keys[0].getChildAt(i);
        if (!name.isSelected()) continue;
        name.setSelected(false);
        name.setTextColor(a.ink);
        name.setBackground(a.shape(a.darkTheme ? 0xff303139 : 0xffe4e8ef, 24));
      }
    };
    Map<String, String> curves = curves();
    List<String> names = new ArrayList<>(curves.keySet());
    int chosen = names.indexOf(matching(p));
    panel.section("소리 고르기");
    keys[0] = panel.chips(names.toArray(new String[0]), i -> i == chosen, true, (i, on) -> {
      Runnable undo = snapshot(redraw);
      ToneProcessor.Profile next = new ToneProcessor.Profile(curves.get(names.get(i)));
      if (i < SoundLab.CURVES.length) next.balance = p.balance;
      s.edit().putString("tone." + key, next.save()).apply();
      redraw.run();
      SheetUndo.show(a, eq, "이퀄라이저를 바꿨습니다", undo);
    });
    a.space(panel.box, 12);
    panel.view(new BandBoard(a, p.hz, p.db, (band, gain) -> {
      p.db[band] = gain;
      apply.run();
    }));
    panel.note("왼쪽이 낮은 소리, 오른쪽이 높은 소리입니다. 막대를 위아래로 끌면 바로 들립니다.");
    panel.slider("전체 크기", p.preamp, -15, 6, BandBoard::gain, v -> { p.preamp = v; apply.run(); });
    panel.slider("왼쪽·오른쪽 균형", p.balance, -100, 100,
        n -> n == 0 ? "가운데" : a.tr(n < 0 ? "왼쪽" : "오른쪽") + " " + Math.abs(n) + "%",
        v -> { p.balance = v; apply.run(); });
    a.space(panel.box, 8);
    panel.action("add", "지금 소리를 이름 붙여 저장", () -> keep(p, redraw));
    if (names.size() > SoundLab.CURVES.length)
      panel.action("bookmark", "저장한 소리 관리", () -> presets(device, redraw));
    panel.action("settings", "막대마다 높이와 폭 바꾸기", () -> shape(p, apply, redraw));
  }

  private void keep(ToneProcessor.Profile p, Runnable redraw) {
    SharedPreferences s = prefs();
    Panel panel = new Panel(a, "소리 저장");
    Panel.Field name = panel.text("이름", "").rule(v -> v.isEmpty() ? "이름을 입력해 주세요"
        : Arrays.asList(SoundLab.CURVES).contains(v) ? "기본으로 들어 있는 이름입니다. 다른 이름을 입력해 주세요"
        : s.contains("preset." + v) ? "같은 이름이 있습니다. 다른 이름을 입력해 주세요" : null);
    panel.show("저장", () -> {
      s.edit().putString("preset." + name.text(), p.save()).apply();
      redraw.run();
      return null;
    });
  }

  void presets(String device, Runnable redraw) {
    SharedPreferences s = prefs();
    Panel panel = new Panel(a, "저장한 소리");
    SheetDialog[] open = new SheetDialog[1];
    Runnable[] draw = new Runnable[1];
    draw[0] = () -> {
      redraw.run();
      panel.box.removeAllViews();
      panel.action("left", "이전 화면으로 돌아가기", panel::dismiss);
      boolean any = false;
      for (Map.Entry<String, String> e : curves().entrySet()) {
        String name = e.getKey(), k = "preset." + name;
        if (!s.contains(k)) continue;
        any = true;
        ToneProcessor.Profile p = new ToneProcessor.Profile(e.getValue());
        boolean used = name.equals(matching(ToneProcessor.profile(s, device)));
        panel.view(new SheetRow(a, "eq", name, a.tr(used ? "쓰는 중" : "눌러서 쓰기"), () -> {
          Runnable undo = snapshot(draw[0]);
          s.edit().putString("tone." + key(device), p.save()).putBoolean("advancedEq", true).apply();
          draw[0].run();
          SheetUndo.show(a, open[0], "이퀄라이저를 바꿨습니다", undo);
        }).key("edit", name + " " + a.tr("이름 바꾸기"), () -> {
          Panel rename = new Panel(a, "이름 바꾸기");
          Panel.Field field = rename.text("이름", name).rule(v -> v.isEmpty() ? "이름을 입력해 주세요"
              : !v.equals(name) && curves().containsKey(v) ? "같은 이름이 있습니다. 다른 이름을 입력해 주세요" : null);
          rename.show("저장", () -> {
            s.edit().remove(k).putString("preset." + field.text(), p.save()).apply();
            draw[0].run();
            return null;
          });
        }).key("trash", name + " " + a.tr("삭제"), () -> {
          Runnable undo = snapshot(draw[0]);
          s.edit().remove(k).apply();
          draw[0].run();
          SheetUndo.show(a, open[0], "저장한 소리를 지웠습니다", undo);
        }).view);
      }
      if (!any) panel.note("저장한 소리가 없습니다.");
    };
    draw[0].run();
    open[0] = panel.show();
  }

  /** Which pitch each of the ten sliders works on, and how far to either side it reaches. */
  private void shape(ToneProcessor.Profile p, Runnable apply, Runnable redraw) {
    Panel panel = new Panel(a, "막대마다 높이와 폭 바꾸기");
    int[] band = {0};
    Panel.Dial[] dials = new Panel.Dial[2];
    String[] names = new String[10];
    for (int i = 0; i < 10; i++) names[i] = String.valueOf(i + 1);
    panel.action("left", "이전 화면으로 돌아가기", panel::dismiss);
    panel.choice("왼쪽에서 몇 번째 막대", names, 0, i -> {
      band[0] = i;
      dials[0].set(step(p.hz[i]));
      dials[1].set(p.q[i]);
    });
    dials[0] = panel.slider("소리 높이", step(p.hz[0]), 0, 120, n -> BandBoard.name(hz(n)) + "Hz", n -> {
      p.hz[band[0]] = hz(n);
      apply.run();
    });
    dials[1] = panel.slider("좁히기", p.q[0], 3, 60, n -> String.format(Locale.ROOT, "%.1f", n / 10f), n -> {
      p.q[band[0]] = n;
      apply.run();
    });
    panel.note("숫자가 클수록 그 높이의 소리만 좁게 바꿉니다.");
    panel.onClose(redraw);
    panel.show();
  }

  /** 20 Hz to 20 kHz in 120 even steps for the ear. */
  static int hz(int step) {
    for (int standard : ToneProcessor.HZ) if (step(standard) == step) return standard;
    return (int) Math.round(20 * Math.pow(1000, step / 120.));
  }

  static int step(int hz) {
    return (int) Math.round(120 * Math.log(hz / 20.) / Math.log(1000));
  }

  /** What is playing, low sounds on the left. Costs nothing while paused or closed. */
  private final class Spectrum extends View {
    final ToneProcessor processor;
    final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
    final androidx.media3.common.Player.Listener playback = new androidx.media3.common.Player.Listener() {
      @Override public void onIsPlayingChanged(boolean playing) { display(playing); }
    };
    androidx.media3.common.Player observed;

    Spectrum(ToneProcessor processor) {
      super(a);
      this.processor = processor;
      setContentDescription(a.tr("지금 나오는 소리의 높낮이"));
    }

    @Override protected void onDraw(Canvas canvas) {
      brush.setColor(a.accent);
      float width = getWidth() / 10f, top = a.dp(10);
      for (int i = 0; i < 10; i++) {
        float height = (float) Math.min(1, Math.max(.035, 1 + Math.log10(Math.max(1e-5, processor.bars[i])) / 3))
            * (getHeight() - top);
        canvas.drawRoundRect(i * width + 4, getHeight() - height, (i + 1) * width - 4, getHeight(), 6, 6, brush);
      }
      if (a.player != null && a.player.isPlaying() && isShown()) postInvalidateDelayed(66);
    }

    void display(boolean playing) {
      processor.spectrum = playing;
      setVisibility(playing ? VISIBLE : GONE);
      if (playing) invalidate();
    }

    @Override protected void onAttachedToWindow() {
      super.onAttachedToWindow();
      observed = a.player;
      if (observed != null) observed.addListener(playback);
      display(observed != null && observed.isPlaying());
    }

    @Override protected void onDetachedFromWindow() {
      processor.spectrum = false;
      if (observed != null) observed.removeListener(playback);
      observed = null;
      super.onDetachedFromWindow();
    }
  }

  void mixes() {
    new Discovery(a.studio).show();
  }

  void report(int type) {
    if (type == 8) new StatsPage(a.studio).show();
    else new Discovery(a.studio).mix(type);
  }
}
