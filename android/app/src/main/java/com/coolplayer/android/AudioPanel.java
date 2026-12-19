package com.coolplayer.android;

import android.content.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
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
    return PlaybackService.active == null ? null : PlaybackService.active.tools;
  }

  void settings(LinearLayout group) {
    SharedPreferences s = prefs();
    a.settingRow(
        group, "eq", "고급 이퀄라이저", s.getBoolean("advancedEq", false) ? "켜짐" : "끔", this::equalizer);
    a.settingRow(
        group,
        "settings",
        "음량 평준화",
        s.getBoolean("normalize", false) ? s.getInt("targetLufs", -14) + " LUFS" : "끔",
        this::normalize);
    a.settingSwitch(
        group,
        "무음 구간 건너뛰기",
        s.getBoolean("skipSilence", false),
        v -> s.edit().putBoolean("skipSilence", v).apply());
    a.settingRow(group, "repeat", "A–B 구간 반복", "", this::loop);
    a.settingRow(group, "queue", "스마트 재생목록", "", this::mixes);
    a.settingRow(group, "settings", "청취 통계", "", () -> report(8));
  }

  void loop() {
    PlaybackTools t = tools();
    if (t == null || a.current() == null) {
      a.toast("먼저 곡을 재생해 주세요.");
      return;
    }
    String id = a.current().id;
    String status =
        t.a < 0
            ? "재생 중 시작 지점 A를 지정하세요."
            : "A  "
                + Chapters.time(t.a)
                + (t.b < 0 ? "  ·  종료 지점 B를 지정하세요." : "    B  " + Chapters.time(t.b));
    new SheetDialog.Builder(a)
        .setTitle("A–B 구간 반복")
        .setMessage(status)
        .setItems(
            new String[] {"현재 위치를 A로 지정", "현재 위치를 B로 지정하고 반복", "구간 반복 해제"},
            (d, w) -> {
              if (tools() != t || !t.id().equals(id)) return;
              if (w == 0) {
                t.markA();
                a.toast("A  " + Chapters.time(t.a));
              }
              if (w == 1) {
                if (!t.markB()) {
                  a.toast("B는 A보다 0.25초 이상 뒤여야 합니다.");
                  return;
                }
                a.toast("A–B 반복 시작");
              }
              if (w == 2) {
                t.clearLoop();
                a.toast("구간 반복 해제");
              }
              a.updatePlayback();
            })
        .show();
  }

  void normalize() {
    SharedPreferences s = prefs();
    LinearLayout box = a.column();
    a.settingSwitch(
        box,
        "음량 자동 평준화",
        s.getBoolean("normalize", false),
        v -> s.edit().putBoolean("normalize", v).apply());
    int target = s.getInt("targetLufs", -14);
    String[] options = {"조용하게  −18 LUFS", "표준  −14 LUFS", "크게  −11 LUFS"};
    TextView targetValue = a.text(a.tr("기준 음량") + "   " + target + " LUFS  ›", 15, a.accent);
    targetValue.setPadding(a.dp(16), a.dp(14), a.dp(12), a.dp(14));
    box.addView(targetValue);
    targetValue.setOnClickListener(
        v ->
            new SheetDialog.Builder(a)
                .setTitle("기준 음량")
                .setSingleChoiceItems(
                    options,
                    s.getInt("targetLufs", -14) == -18
                        ? 0
                        : s.getInt("targetLufs", -14) == -14 ? 1 : 2,
                    (d, i) -> {
                      int value = new int[] {-18, -14, -11}[i];
                      s.edit().putInt("targetLufs", value).apply();
                      d.dismiss();
                      targetValue.setText(
                          String.format(
                              Locale.getDefault(), "%s   %d LUFS  ›", a.tr("기준 음량"), value));
                    })
                .show());
    a.settingSwitch(
        box,
        "클리핑 방지 · 피크 여유 1 dB",
        s.getBoolean("limitGain", true),
        v -> s.edit().putBoolean("limitGain", v).apply());
    a.settingSwitch(
        box,
        "앨범 내 음량 차이 유지",
        s.getBoolean("albumGain", false),
        v -> s.edit().putBoolean("albumGain", v).apply());
    Library.Track t = a.current();
    SharedPreferences db = a.getSharedPreferences("analysis", 0);
    if (t != null && db.contains("l" + t.id))
      box.addView(
          a.text(
              String.format(
                  Locale.getDefault(),
                  "%s\n%.1f LUFS  ·  %.1f dB  ·  %s",
                  t.title,
                  db.getFloat("l" + t.id, 0),
                  Signal.gain(a, t),
                  db.getInt("b" + t.id, 0) > 0 ? db.getInt("b" + t.id, 0) + " BPM" : "템포 미확인"),
              13,
              a.muted));
    SheetDialog d =
        new SheetDialog.Builder(a)
            .setTitle("음량 평준화")
            .setView(box)
            .setMessage(
                "재생한 곡을 기기에서 분석해 다음 재생에도 적용합니다. 전체 분석은 오래 걸릴 수 있습니다. 앨범 모드는 같은 아티스트와 앨범의 분석된 곡을"
                    + " 기준으로 합니다.")
            .setPositiveButton("전체 음량 · BPM 분석", (dialog, w) -> analyze())
            .setNegativeButton("닫기", null)
            .create();
    d.setOnDismissListener(
        x -> {
          if (!a.destroyed) a.render();
        });
    d.show();
  }

  void analyze() {
    ArrayList<Library.Track> tracks = new ArrayList<>(a.library.tracks);
    AtomicBoolean stop = new AtomicBoolean();
    TextView label = a.text("분석 준비 중…", 14, a.ink);
    SheetDialog dialog =
        new SheetDialog.Builder(a)
            .setTitle("음량 · BPM 분석")
            .setView(label)
            .setNegativeButton("취소", (d, w) -> stop.set(true))
            .create();
    dialog.setOnDismissListener(d -> stop.set(true));
    dialog.show();
    a.media.jobs.execute(
        () -> {
          int n = 0, failed = 0;
          for (Library.Track t : tracks) {
            if (stop.get() || a.destroyed) return;
            int index = ++n;
            try {
              int[] last = {-1};
              Signal.analyze(
                  a,
                  t,
                  stop,
                  v -> {
                    if (v != last[0]) {
                      last[0] = v;
                      a.runOnUiThread(
                          () ->
                              label.setText(
                                  String.format(
                                      Locale.getDefault(),
                                      "%d / %d  ·  %d%%\n%s",
                                      index,
                                      tracks.size(),
                                      v,
                                      t.title)));
                    }
                  });
            } catch (Exception e) {
              failed++;
            }
          }
          int errors = failed;
          a.runOnUiThread(
              () -> {
                if (!a.destroyed && !stop.get()) {
                  dialog.dismiss();
                  a.toast("분석 완료 " + (tracks.size() - errors) + "곡 · 실패 " + errors + "곡");
                }
              });
        });
  }

  void equalizer() {
    SharedPreferences s = prefs();
    PlaybackTools tools = tools();
    String device = tools == null ? ToneProcessor.GLOBAL : tools.device;
    String label = tools == null ? a.tr("기본 출력") : tools.label;
    LinearLayout box = a.column();
    a.settingSwitch(
        box,
        "고급 EQ 사용",
        s.getBoolean("advancedEq", false),
        v -> s.edit().putBoolean("advancedEq", v).apply());
    ToneProcessor processor = tools == null ? null : tools.tone;
    if (processor != null) {
      View meter =
          new View(a) {
            final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);

            protected void onDraw(Canvas canvas) {
              brush.setColor(a.accent);
              float width = getWidth() / 10f;
              for (int i = 0; i < 10; i++) {
                float height =
                    (float)
                            Math.min(
                                1,
                                Math.max(
                                    .035, 1 + Math.log10(Math.max(1e-5, processor.bars[i])) / 3))
                        * getHeight();
                canvas.drawRoundRect(
                    i * width + 4,
                    getHeight() - height,
                    (i + 1) * width - 4,
                    getHeight(),
                    6,
                    6,
                    brush);
              }
              postInvalidateDelayed(66);
            }

            protected void onAttachedToWindow() {
              super.onAttachedToWindow();
              processor.spectrum = true;
            }

            protected void onDetachedFromWindow() {
              processor.spectrum = false;
              super.onDetachedFromWindow();
            }
          };
      meter.setContentDescription("실시간 주파수 스펙트럼");
      box.addView(meter, new LinearLayout.LayoutParams(-1, a.dp(76)));
    }
    ArrayList<String> items = new ArrayList<>();
    items.add("공통 EQ 편집");
    if (!device.equals(ToneProcessor.GLOBAL)) {
      items.add("현재 기기 전용 EQ 편집");
      items.add("현재 기기 설정 해제");
    }
    items.add("저장한 프리셋");
    SheetDialog dialog =
        new SheetDialog.Builder(a)
            .setTitle("고급 이퀄라이저")
            .setView(box)
            .setMessage(
                a.tr("현재 출력")
                    + "  ·  "
                    + label
                    + "\n"
                    + a.tr(
                        s.contains("tone." + device) && !device.equals(ToneProcessor.GLOBAL)
                            ? "기기 전용 설정 적용"
                            : "공통 설정 적용")
                    + "\n"
                    + a.tr("재생 중 출력 장치가 바뀌면 해당 설정을 불러옵니다."))
            .setItems(
                items.toArray(new String[0]),
                (d, w) -> {
                  if (w == 0)
                    edit(ToneProcessor.GLOBAL, ToneProcessor.profile(s, ToneProcessor.GLOBAL));
                  else if (w == items.size() - 1) presets(device);
                  else if (w == 1) edit(device, ToneProcessor.profile(s, device));
                  else {
                    s.edit().remove("tone." + device).apply();
                    equalizer();
                  }
                })
            .setNegativeButton("닫기", null)
            .create();
    dialog.setOnDismissListener(
        d -> {
          if (!a.destroyed && !a.now) a.render();
        });
    dialog.show();
  }

  void presets(String device) {
    SharedPreferences s = prefs();
    ArrayList<String> names = new ArrayList<>();
    for (String k : s.getAll().keySet()) if (k.startsWith("preset.")) names.add(k.substring(7));
    if (names.isEmpty()) {
      a.toast("EQ 편집에서 이름을 지정해 저장하세요.");
      return;
    }
    Collections.sort(names);
    new SheetDialog.Builder(a)
        .setTitle("저장한 프리셋")
        .setItems(
            names.toArray(new String[0]),
            (d, i) -> {
              String k = "preset." + names.get(i);
              new SheetDialog.Builder(a)
                  .setTitle(names.get(i))
                  .setItems(
                      new String[] {"공통 EQ로 사용", "현재 출력에 사용", "프리셋 삭제"},
                      (dd, w) -> {
                        if (w == 2) s.edit().remove(k).apply();
                        else
                          edit(
                              w == 0 ? ToneProcessor.GLOBAL : device,
                              new ToneProcessor.Profile(s.getString(k, "")));
                      })
                  .show();
            })
        .show();
  }

  void slider(LinearLayout box, String name, int value, int min, int max, IntConsumer changed) {
    LinearLayout row = a.row();
    TextView title = a.text(a.tr(name), 13, a.ink),
        amount = a.text(String.valueOf(value), 13, a.muted);
    row.addView(title, new LinearLayout.LayoutParams(a.dp(76), -2));
    SeekBar bar = new SeekBar(a);
    bar.setMax(max - min);
    bar.setProgress(value - min);
    bar.setContentDescription(name);
    row.addView(bar, new LinearLayout.LayoutParams(0, a.dp(44), 1));
    row.addView(amount, new LinearLayout.LayoutParams(a.dp(38), -2));
    bar.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onProgressChanged(SeekBar b, int v, boolean user) {
            amount.setText(String.valueOf(v + min));
            if (user) changed.accept(v + min);
          }

          public void onStartTrackingTouch(SeekBar b) {}

          public void onStopTrackingTouch(SeekBar b) {}
        });
    box.addView(row);
  }

  void edit(String key, ToneProcessor.Profile p) {
    LinearLayout box = a.column();
    SharedPreferences s = prefs();
    Runnable apply =
        () -> s.edit().putString("tone." + key, p.save()).putBoolean("advancedEq", true).apply();
    box.addView(a.text(a.tr("조절하면 즉시 저장됩니다. 대역을 눌러 중심 주파수와 Q를 설정하세요."), 13, a.muted));
    slider(
        box,
        "프리앰프",
        p.preamp,
        -15,
        6,
        v -> {
          p.preamp = v;
          apply.run();
        });
    slider(
        box,
        "좌 ↔ 우",
        p.balance,
        -100,
        100,
        v -> {
          p.balance = v;
          apply.run();
        });
    SheetDialog dialog =
        new SheetDialog.Builder(a)
            .setTitle(key.equals(ToneProcessor.GLOBAL) ? "공통 EQ · dB" : "기기 전용 EQ · dB")
            .setView(box)
            .setPositiveButton(
                "적용",
                (d, w) -> {
                  apply.run();
                  a.render();
                })
            .setNegativeButton(
                "이름 저장",
                (d, w) ->
                    a.prompt(
                        "프리셋 이름",
                        "",
                        name -> {
                          if (!name.trim().isEmpty())
                            s.edit().putString("preset." + name.trim(), p.save()).apply();
                        }))
            .create();
    for (int i = 0; i < 10; i++) {
      int k = i;
      slider(
          box,
          p.hz[i] + " Hz",
          p.db[i],
          -12,
          12,
          v -> {
            p.db[k] = v;
            apply.run();
          });
      TextView band =
          (TextView) ((LinearLayout) box.getChildAt(box.getChildCount() - 1)).getChildAt(0);
      band.setTextColor(a.accent);
      band.setOnClickListener(
          v -> {
            LinearLayout controls = a.column();
            EditText hz = new EditText(a);
            hz.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            hz.setText(String.valueOf(p.hz[k]));
            hz.setHint("20–20000 Hz");
            controls.addView(hz);
            int[] q = {p.q[k]};
            slider(controls, "Q × 10", q[0], 3, 60, value -> q[0] = value);
            new SheetDialog.Builder(a)
                .setTitle("중심 주파수 · 대역폭")
                .setView(controls)
                .setPositiveButton(
                    "적용",
                    (d, w) -> {
                      try {
                        int f = Integer.parseInt(hz.getText().toString());
                        if (f < 20 || f > 20000) throw new NumberFormatException();
                        p.hz[k] = f;
                        p.q[k] = q[0];
                        band.setText(String.format(Locale.getDefault(), "%d Hz", f));
                        apply.run();
                      } catch (NumberFormatException e) {
                        a.toast("20~20000 Hz 범위로 입력하세요.");
                      }
                    })
                .show();
          });
    }
    box.addView(
        a.button(
            "플랫 · 저음 강조 · 보컬 강조",
            () ->
                new SheetDialog.Builder(a)
                    .setTitle("기본 음색 선택")
                    .setItems(
                        new String[] {"플랫", "저음 강조", "보컬 강조"},
                        (d, w) -> {
                          ToneProcessor.Profile fresh = new ToneProcessor.Profile();
                          if (w == 1) fresh.db = new int[] {5, 5, 4, 2, 0, 0, 0, 0, 0, 0};
                          if (w == 2) fresh.db = new int[] {-2, -2, -1, 0, 1, 3, 4, 2, 0, 0};
                          fresh.preamp = w == 0 ? 0 : -5;
                          dialog.dismiss();
                          edit(key, fresh);
                        })
                    .show()));
    dialog.show();
  }

  void mixes() {
    new SheetDialog.Builder(a)
        .setTitle("스마트 재생목록")
        .setMessage("들을 때마다 기기 안의 청취 기록으로 최대 50곡을 고릅니다.")
        .setItems(Listening.MIXES, (d, i) -> report(i))
        .show();
  }

  void report(int type) {
    PlaybackTools tools = tools();
    if (tools != null) tools.history.sync(tools.player, -1, tools.driving());
    Library.Track current = a.current();
    ArrayList<Library.Track> songs = new ArrayList<>(a.library.tracks);
    Listening.io.execute(
        () -> {
          try {
            long now = System.currentTimeMillis();
            Listening.Report r = Listening.read(a, songs, now);
            ArrayList<Library.Track> list = r.mix(songs, type, current, now);
            a.runOnUiThread(
                () -> {
                  if (a.destroyed) return;
                  list.removeIf(t -> a.library.find(t.id) == null);
                  boolean stats = type == 8;
                  if (!stats && list.isEmpty()) {
                    a.toast(
                        type == 6
                            ? "재생 중인 곡과 비슷한 곡이 없습니다. 음량 · BPM 분석을 실행해 보세요."
                            : "조건에 맞는 곡이 아직 없습니다.");
                    return;
                  }
                  String title = a.tr(stats ? "청취 통계" : Listening.MIXES[type]);
                  SheetDialog.Builder builder = new SheetDialog.Builder(a).setTitle(title);
                  if (stats) {
                    int peak = 0;
                    for (int i = 1; i < 8; i++) if (r.hours[i] > r.hours[peak]) peak = i;
                    builder.setMessage(
                        "오늘 "
                            + Library.time(r.today)
                            + "  ·  누적 "
                            + Library.time(r.total)
                            + "\n재생 "
                            + r.plays
                            + "회  ·  완곡 "
                            + r.complete
                            + "회  ·  건너뜀 "
                            + r.skips
                            + "회"
                            + (r.total > 0
                                ? "\n주 청취 시간  " + peak * 3 + "~" + (peak + 1) * 3 + "시"
                                : "")
                            + "\n\n가장 오래 들은 곡");
                    builder.setNegativeButton(
                        "기록 초기화",
                        (d, w) ->
                            new SheetDialog.Builder(a)
                                .setTitle("청취 기록만 삭제할까요?")
                                .setNegativeButton("취소", null)
                                .setPositiveButton(
                                    "삭제",
                                    (dd, ww) ->
                                        Listening.io.execute(
                                            () -> {
                                              try {
                                                Listening.clear(a);
                                                a.toast("청취 기록을 삭제했습니다.");
                                              } catch (Exception e) {
                                                a.toast("삭제 실패");
                                              }
                                            }))
                                .show());
                  } else {
                    builder
                        .setPositiveButton("전체 재생", (d, w) -> a.play(list, 0))
                        .setNegativeButton(
                            "목록 저장",
                            (d, w) ->
                                a.prompt(
                                    "재생목록 이름",
                                    title,
                                    name -> {
                                      String key = name.trim();
                                      if (key.isEmpty() || a.library.playlists.containsKey(key)) {
                                        a.toast("다른 이름을 입력하세요.");
                                        return;
                                      }
                                      ArrayList<String> ids = new ArrayList<>();
                                      for (Library.Track t : list) ids.add(t.id);
                                      a.library.playlists.put(key, ids);
                                      a.library.save();
                                      a.render();
                                    }));
                  }
                  String[] rows = new String[list.size()];
                  for (int i = 0; i < rows.length; i++) {
                    Library.Track t = list.get(i);
                    Listening.Row row = r.get(t.id);
                    rows[i] =
                        t.title
                            + "\n"
                            + t.artist
                            + (stats ? "  ·  " + row.plays + "회  ·  " + Library.time(row.ms) : "")
                            + (row.bpm == 0 ? "" : "  ·  " + row.bpm + " BPM");
                  }
                  builder.setItems(rows, (d, w) -> a.play(list, w)).show();
                });
          } catch (Exception e) {
            a.toast("청취 기록을 열 수 없습니다.");
          }
        });
  }
}
