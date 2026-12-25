package com.coolplayer.android;

import android.content.*;
import android.media.*;
import java.util.*;

/** Sound that changes by itself with the hour, for every output or for one of them. */
final class SoundSchedule {
  private static final String ROOT = "studio.route.", LABEL = ROOT + "label.";

  /** Hours on one output that share a sound. {@code to} may pass midnight. */
  static final class Entry {
    final String device, config;
    final int from, to;

    Entry(String device, String config, int from, int to) {
      this.device = device;
      this.config = config;
      this.from = from;
      this.to = to;
    }

    int length() {
      return to > from ? to - from : to + 24 - from;
    }
  }

  /** The planned sound, or null when nothing is planned for this hour. */
  static String at(SharedPreferences p, String device, int hour) {
    String own = p.getString(ROOT + device + "." + hour, null);
    return own != null ? own : p.getString(ROOT + ToneProcessor.GLOBAL + "." + hour, null);
  }

  static List<Entry> list(Map<String, ?> all) {
    Map<String, String[]> days = new TreeMap<>();
    for (Map.Entry<String, ?> e : all.entrySet()) {
      String k = e.getKey();
      if (!k.startsWith(ROOT) || k.startsWith(LABEL) || !(e.getValue() instanceof String)) continue;
      int dot = k.lastIndexOf('.');
      String hour = k.substring(dot + 1);
      if (dot <= ROOT.length() || !hour.matches("1?\\d|2[0-3]")) continue;
      days.computeIfAbsent(k.substring(ROOT.length(), dot), d -> new String[24])
          [Integer.parseInt(hour)] = (String) e.getValue();
    }
    List<Entry> out = new ArrayList<>();
    for (Map.Entry<String, String[]> day : days.entrySet()) {
      String[] h = day.getValue();
      int first = 0;
      while (first < 24 && Objects.equals(h[first], h[(first + 23) % 24])) first++;
      if (first == 24) {
        if (h[0] != null) out.add(new Entry(day.getKey(), h[0], 0, 24));
        continue;
      }
      for (int i = 0; i < 24; ) {
        int at = (first + i) % 24, n = 1;
        while (i + n < 24 && Objects.equals(h[at], h[(at + n) % 24])) n++;
        if (h[at] != null) {
          int end = (at + n) % 24;
          out.add(new Entry(day.getKey(), h[at], at, end == 0 ? 24 : end));
        }
        i += n;
      }
    }
    return out;
  }

  static void write(SharedPreferences.Editor e, Entry entry, boolean on) {
    for (int i = 0; i < entry.length(); i++) {
      String k = ROOT + entry.device + "." + (entry.from + i) % 24;
      if (on) e.putString(k, entry.config);
      else e.remove(k);
    }
  }

  final Studio s;
  final MainActivity a;
  private SheetDialog sheet;

  SoundSchedule(Studio s) {
    this.s = s;
    a = s.a;
  }

  /** Outputs that have been planned for, are connected now, or are playing. */
  private Map<String, String> devices() {
    Map<String, String> out = new LinkedHashMap<>();
    out.put(ToneProcessor.GLOBAL, a.tr("모든 기기"));
    PlaybackTools tools = a.audioPanel.tools();
    if (tools != null && !tools.device.equals(ToneProcessor.GLOBAL)) out.put(tools.device, tools.label);
    AudioManager audio = a.getSystemService(AudioManager.class);
    for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
      int type = d.getType();
      if (type == AudioDeviceInfo.TYPE_TELEPHONY || type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
          || type == 24 /* TYPE_BUILTIN_SPEAKER_SAFE */ || type == AudioDeviceInfo.TYPE_REMOTE_SUBMIX) continue;
      String name = type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ? a.tr("휴대전화 스피커")
          : String.valueOf(d.getProductName());
      out.putIfAbsent(ToneProcessor.route(d), name);
    }
    for (Entry e : list(s.prefs().getAll())) out.putIfAbsent(e.device, name(e.device));
    return out;
  }

  private String name(String device) {
    if (device.equals(ToneProcessor.GLOBAL)) return a.tr("모든 기기");
    String kept = s.prefs().getString(LABEL + device, "");
    if (!kept.isEmpty()) return kept;
    PlaybackTools tools = a.audioPanel.tools();
    if (tools != null && tools.device.equals(device)) return tools.label;
    int colon = device.indexOf(':');
    String rest = device.substring(colon + 1);
    return rest.matches("([0-9A-Fa-fX]{2}:){5}.*") || rest.isEmpty() ? a.tr("다른 기기") : rest;
  }

  String hours(Entry e) {
    return e.length() == 24 ? a.tr("하루 종일")
        : String.format(a.tr("%1$d시부터 %2$d시까지"), e.from, e.to);
  }

  void show() {
    Panel panel = new Panel(a, "시간대별 소리");
    Runnable[] draw = new Runnable[1];
    draw[0] = () -> {
      panel.box.removeAllViews();
      panel.note("정한 시간이 되면 소리가 저절로 바뀝니다. 새 곡이 시작될 때 적용됩니다.");
      List<Entry> all = list(s.prefs().getAll());
      if (all.isEmpty()) panel.note("아직 정해 둔 시간이 없습니다.");
      for (Entry e : all) {
        android.widget.LinearLayout row = a.row();
        android.widget.LinearLayout card = a.pages.card();
        a.pages.row(card, "clock", hours(e), name(e.device) + "\n" + SoundLab.words(a, SoundLab.parse(e.config)),
            a.accent, () -> edit(e, draw[0]));
        row.addView(card, new android.widget.LinearLayout.LayoutParams(0, -2, 1));
        row.addView(a.icon("trash", hours(e) + " " + a.tr("삭제"), () -> {
          SharedPreferences.Editor edit = s.prefs().edit();
          write(edit, e, false);
          edit.apply();
          draw[0].run();
          SheetUndo.show(a, sheet, "시간대를 지웠습니다", () -> {
            SharedPreferences.Editor back = s.prefs().edit();
            write(back, e, true);
            back.apply();
            draw[0].run();
          });
        }));
        panel.view(row);
        panel.space(8);
      }
      panel.action("add", "시간대 추가", () -> edit(null, draw[0]));
    };
    draw[0].run();
    sheet = panel.show();
  }

  void edit(Entry old, Runnable done) {
    Map<String, String> devices = devices();
    List<String> keys = new ArrayList<>(devices.keySet());
    int[] pick = {old == null ? 0 : Math.max(0, keys.indexOf(old.device)), old == null ? 22 : old.from,
        old == null ? 6 : old.to, 0};
    List<String> names = new ArrayList<>(), sounds = new ArrayList<>();
    if (old != null) {
      names.add("저장된 소리 그대로");
      sounds.add(old.config);
    }
    names.add("지금 쓰는 소리");
    sounds.add(SoundLab.encode(SoundLab.parse(SoundLab.profile(s.prefs(), a.current()))));
    int[] night = SoundLab.parse("");
    night[2] = 70;
    names.add("밤 시간 모드");
    sounds.add(SoundLab.encode(night));
    for (int i = 0; i < SoundLab.CURVES.length; i++) {
      int[] v = SoundLab.parse("");
      int[] curve = SoundLab.spread(SoundLab.TEN[i]);
      System.arraycopy(curve, 0, v, 4, 31);
      System.arraycopy(curve, 0, v, 35, 31);
      names.add(SoundLab.CURVES[i]);
      sounds.add(SoundLab.encode(v));
    }
    Panel panel = new Panel(a, old == null ? "시간대 추가" : "시간대 바꾸기");
    panel.choice("소리가 나는 기기", devices.values().toArray(new String[0]), pick[0], i -> pick[0] = i);
    panel.section("시간");
    panel.slider("시작", pick[1], 0, 23, n -> String.format(a.tr("%d시"), n), n -> pick[1] = n);
    panel.slider("끝", pick[2], 1, 24, n -> String.format(a.tr("%d시"), n), n -> pick[2] = n);
    panel.choice("소리", names.toArray(new String[0]), 0, i -> pick[3] = i);
    panel.show("저장", () -> {
      if (pick[1] == pick[2]) return "시작과 끝을 다르게 정해 주세요";
      Entry next = new Entry(keys.get(pick[0]), sounds.get(pick[3]), pick[1], pick[2]);
      SharedPreferences.Editor e = s.prefs().edit();
      if (old != null) write(e, old, false);
      write(e, next, true);
      if (!next.device.equals(ToneProcessor.GLOBAL)) e.putString(LABEL + next.device, devices.get(next.device));
      e.apply();
      done.run();
      return null;
    });
  }
}
