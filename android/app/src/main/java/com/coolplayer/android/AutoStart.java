package com.coolplayer.android;

import android.Manifest;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
import android.widget.*;
import androidx.media3.common.Player;
import java.util.*;
import org.json.*;

/** What happens when a car or earphones connect: carry on listening, a playlist, or another sound setting. */
public final class AutoStart extends BroadcastReceiver {
  static final int PERMISSION = 307;
  static final int NOTHING = 0, RESUME = 1, LIST = 2;
  private static final String ANY = "any", BEFORE = "before";
  private static final int WAIT = 3;

  static SharedPreferences prefs(Context c) { return c.getSharedPreferences("auto_start", 0); }

  static JSONObject read(Context c, String device) {
    try {
      return new JSONObject(prefs(c).getString(device, ""));
    } catch (JSONException e) {
      return null;
    }
  }

  /** Only what was chosen for this device, or else the choice made for all of them. */
  static JSONObject rule(Context c, String device) {
    JSONObject own = read(c, device);
    if (own != null) return own;
    JSONObject all = read(c, ANY);
    return all == null ? new JSONObject() : all;
  }

  static void renamed(Context c, String old, String now) {
    for (String device : new ArrayList<>(prefs(c).getAll().keySet())) {
      JSONObject rule = read(c, device);
      if (rule == null || !old.equals(rule.optString("list"))) continue;
      try {
        prefs(c).edit().putString(device, rule.put("list", now).toString()).apply();
      } catch (JSONException ignored) {
      }
    }
  }

  @Override public void onReceive(Context c, Intent in) {
    if (!BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(in.getAction())) return;
    @SuppressWarnings("deprecation") BluetoothDevice device = in.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    int state = in.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
    if (device == null) return;
    if (state == BluetoothProfile.STATE_CONNECTED) connected(c, device.getAddress());
    else if (state == BluetoothProfile.STATE_DISCONNECTED) disconnected(c, device.getAddress());
  }

  static void connected(Context c, String device) {
    JSONObject rule = rule(c, device);
    equalizer(c, device, rule);
    if (rule.optInt("action") == NOTHING || c.getSystemService(AudioManager.class).isMusicActive()) return;
    try {
      c.startForegroundService(PlaybackCommands.command(c, c.getPackageName() + ".widget.connected").putExtra("device", device));
    } catch (RuntimeException e) {
      android.util.Log.w("CoolPlayer", "Playback on connection refused", e);
    }
  }

  private static void equalizer(Context c, String device, JSONObject rule) {
    int eq = rule.optInt("eq", -1);
    SharedPreferences settings = c.getSharedPreferences("settings", 0);
    if (eq < 0 || prefs(c).contains(BEFORE)) return;
    try {
      prefs(c).edit().putString(BEFORE, new JSONObject().put("device", device).put("eq", settings.getInt("eqPreset", 0))
          .put("advanced", settings.getBoolean("advancedEq", false)).put("set", eq).toString()).apply();
    } catch (JSONException e) {
      return;
    }
    settings.edit().putInt("eqPreset", eq).putBoolean("advancedEq", false).apply();
  }

  /** Gives back the sound that was set before, unless it was changed on the way. */
  static void disconnected(Context c, String device) {
    JSONObject before = read(c, BEFORE);
    if (before == null || !device.equals(before.optString("device"))) return;
    prefs(c).edit().remove(BEFORE).apply();
    SharedPreferences settings = c.getSharedPreferences("settings", 0);
    if (settings.getInt("eqPreset", 0) == before.optInt("set") && !settings.getBoolean("advancedEq", false))
      settings.edit().putInt("eqPreset", before.optInt("eq")).putBoolean("advancedEq", before.optBoolean("advanced")).apply();
  }

  static long delay(Context c, String device) { return rule(c, device).optInt("wait", WAIT) * 1000L; }

  /** Runs in the service once the device has had time to get its sound ready. */
  static void play(PlaybackService service, String device) {
    JSONObject rule = rule(service, device);
    androidx.media3.exoplayer.ExoPlayer p = service.player;
    if (p == null || PlaybackCommands.playing(p) || service.getSystemService(AudioManager.class).isMusicActive()) return;
    List<Library.Track> songs = rule.optInt("action") == LIST
        ? Library.catalog(service).playlist(rule.optString("list")) : new ArrayList<>();
    if (!songs.isEmpty()) {
      boolean mix = rule.optBoolean("mix");
      p.setShuffleModeEnabled(mix);
      PlayQueue.start(p, PlayQueue.media(songs), mix ? new Random().nextInt(songs.size()) : 0, 0);
    } else if (p.getMediaItemCount() > 0) {
      if (p.getPlaybackState() == Player.STATE_ENDED) p.seekToDefaultPosition(0);
      p.prepare();
      p.play();
    }
  }

  // Screens

  static boolean allowed(Context c) {
    return Build.VERSION.SDK_INT < 31
        || c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
  }

  static void show(MainActivity a) {
    if (!allowed(a)) {
      a.studio.confirm("블루투스 권한", "어떤 기기가 연결됐는지 알려면 ‘근처 기기’ 권한이 필요합니다. 위치는 확인하지 않습니다.", "계속",
          () -> a.requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT}, PERMISSION));
      return;
    }
    Panel panel = new Panel(a, "블루투스 자동 재생");
    JSONObject all = read(a, ANY);
    panel.toggle("연결하면 이어서 재생", all != null && all.optInt("action") == RESUME, on -> {
      if (!on) prefs(a).edit().remove(ANY).apply();
      else prefs(a).edit().putString(ANY, "{\"action\":" + RESUME + "}").apply();
    });
    panel.note("이미 소리가 나고 있으면 시작하지 않습니다. 유선 이어폰에는 적용되지 않습니다.");
    List<BluetoothDevice> devices = devices(a);
    if (devices.isEmpty()) panel.note("휴대폰에 등록된 블루투스 기기가 없습니다.");
    else panel.section("기기마다 다르게");
    for (BluetoothDevice d : devices) {
      String name = name(d);
      LinearLayout row = a.column();
      row.setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(12));
      row.setMinimumHeight(a.dp(56));
      row.setBackground(a.pages.ripple(14));
      row.addView(a.text(name, 15, a.ink));
      row.addView(a.text(summary(a, read(a, d.getAddress())), 13, a.muted));
      row.setOnClickListener(v -> { panel.dismiss(); edit(a, d.getAddress(), name); });
      panel.view(row);
    }
    panel.show();
  }

  static void granted(MainActivity a) {
    if (allowed(a)) show(a);
    else a.toast("근처 기기 권한이 없어 자동 재생을 켤 수 없습니다");
  }

  @android.annotation.SuppressLint("MissingPermission")
  private static List<BluetoothDevice> devices(Context c) {
    BluetoothManager manager = c.getSystemService(BluetoothManager.class);
    BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
    List<BluetoothDevice> out = new ArrayList<>();
    try {
      if (adapter != null) for (BluetoothDevice d : adapter.getBondedDevices()) {
        BluetoothClass type = d.getBluetoothClass();
        int kind = type == null ? BluetoothClass.Device.Major.UNCATEGORIZED : type.getMajorDeviceClass();
        if (kind == BluetoothClass.Device.Major.AUDIO_VIDEO || kind == BluetoothClass.Device.Major.UNCATEGORIZED
            || read(c, d.getAddress()) != null) out.add(d);
      }
      out.sort(Comparator.comparing(AutoStart::name, String.CASE_INSENSITIVE_ORDER));
    } catch (SecurityException e) {
      out.clear();
    }
    return out;
  }

  @android.annotation.SuppressLint("MissingPermission")
  private static String name(BluetoothDevice d) {
    String name = d.getName();
    return name == null || name.isEmpty() ? d.getAddress() : name;
  }

  static String summary(MainActivity a, JSONObject rule) {
    if (rule == null) return a.tr("위 설정을 따릅니다");
    int action = rule.optInt("action"), eq = rule.optInt("eq", -1);
    String what = action == LIST ? rule.optString("list") : a.tr(action == RESUME ? "이어서 재생" : "자동으로 재생하지 않음");
    return eq < 0 || eq >= AppEqualizer.NAMES.length ? what : what + " · " + a.tr("음색") + " " + a.tr(AppEqualizer.NAMES[eq]);
  }

  private static void edit(MainActivity a, String device, String name) {
    JSONObject saved = read(a, device);
    JSONObject rule = saved == null ? new JSONObject() : saved;
    int[] action = {saved == null ? RESUME : rule.optInt("action")}, eq = {rule.optInt("eq", -1)};
    String[] list = {rule.optString("list")};
    boolean[] mix = {rule.optBoolean("mix")};
    Panel panel = new Panel(a, name);
    LinearLayout music = a.column();
    TextView[] pick = {null};
    pick[0] = a.pages.link("playlist", list[0].isEmpty() ? "재생목록 고르기" : list[0], () ->
        a.studio.pickList(chosen -> { list[0] = chosen; pick[0].setText(chosen); }));
    PlayerGlyph.centerStartIcon(pick[0]);
    music.addView(pick[0]);
    a.settingSwitch(music, "섞어서 재생", mix[0], on -> mix[0] = on);
    music.setVisibility(action[0] == LIST ? android.view.View.VISIBLE : android.view.View.GONE);
    panel.choice("연결되면", new String[] {"그대로 두기", "이어서 재생", "재생목록 재생"}, action[0], i -> {
      action[0] = i;
      music.setVisibility(i == LIST ? android.view.View.VISIBLE : android.view.View.GONE);
    });
    panel.view(music);
    panel.section("연결된 동안 음색");
    String[] tones = new String[AppEqualizer.NAMES.length + 1];
    tones[0] = a.tr("바꾸지 않음");
    System.arraycopy(AppEqualizer.NAMES, 0, tones, 1, AppEqualizer.NAMES.length);
    TextView[] tone = {null};
    tone[0] = a.pages.link("eq", tones[Math.min(tones.length - 1, eq[0] + 1)], () ->
        a.studio.menu("연결된 동안 음색", tones, i -> { eq[0] = i - 1; tone[0].setText(a.tr(tones[i])); }));
    PlayerGlyph.centerStartIcon(tone[0]);
    panel.view(tone[0]);
    panel.note("연결이 끊기면 원래 음색으로 돌아갑니다.");
    Panel.Dial wait = panel.slider("시작하기 전에 기다리기", rule.optInt("wait", WAIT), 0, 15, v -> String.format(a.tr("%d초"), v), v -> {});
    panel.note("차에서 첫 소절이 잘리면 시간을 늘려 보세요.");
    if (saved != null) panel.also("이 기기 설정 지우기", () -> {
      prefs(a).edit().remove(device).apply();
      show(a);
    });
    panel.show("저장", () -> {
      if (action[0] == LIST && a.library.playlist(list[0]).isEmpty()) return "재생할 목록을 골라 주세요";
      try {
        prefs(a).edit().putString(device, rule.put("name", name).put("action", action[0]).put("list", list[0])
            .put("mix", mix[0]).put("eq", eq[0]).put("wait", wait.value()).toString()).apply();
      } catch (JSONException e) {
        return "설정을 저장하지 못했습니다";
      }
      a.handler.post(() -> show(a));
      return null;
    });
  }
}
