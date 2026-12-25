package com.coolplayer.android;

import android.content.*;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.SystemClock;
import android.widget.LinearLayout;
import androidx.media3.common.*;

/** Resume only a pause initiated by an output disconnect, on the same track and output. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PlaybackContinuity extends AudioDeviceCallback implements Player.Listener {
  final PlaybackTools tools;
  final AudioManager audio;
  String lastOutput = "", pausedTrack = "";
  long deadline;
  boolean suspended;

  PlaybackContinuity(PlaybackTools tools) {
    this.tools = tools;
    audio = tools.owner.getSystemService(AudioManager.class);
  }

  void start() {
    audio.registerAudioDeviceCallback(this, tools.handler);
    tools.player.addListener(this);
  }

  void stop() {
    audio.unregisterAudioDeviceCallback(this);
    tools.player.removeListener(this);
    deadline = 0;
  }

  static boolean headphones(AudioDeviceInfo d) {
    int t = d.getType();
    return t == AudioDeviceInfo.TYPE_WIRED_HEADSET
        || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        || t == AudioDeviceInfo.TYPE_USB_HEADSET
        || android.os.Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET;
  }

  void arm(String device) {
    if (!tools.settings.getBoolean("resumeConnect", false)
        || !tools.settings.getBoolean("pauseDisconnect", true)) return;
    lastOutput = device;
    pausedTrack = tools.id();
    deadline = SystemClock.elapsedRealtime() + 120000;
  }

  @Override
  public void onPlayWhenReadyChanged(boolean ready, int reason) {
    deadline = 0;
    if (!ready && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
      arm(tools.device);
  }

  @Override
  public void onAudioDevicesRemoved(AudioDeviceInfo[] devices) {
    if (tools.closed || !tools.settings.getBoolean("pauseDisconnect", true)) return;
    for (AudioDeviceInfo d : devices)
      if (d.isSink()
          && headphones(d)
          && ToneProcessor.route(d).equals(tools.device)
          && tools.player.getPlayWhenReady()) {
        tools.player.pause();
        arm(tools.device);
      }
  }

  @Override
  public void onAudioDevicesAdded(AudioDeviceInfo[] devices) {
    if (tools.closed || deadline <= SystemClock.elapsedRealtime()) return;
    for (AudioDeviceInfo d : devices)
      if (d.isSink() && headphones(d) && ToneProcessor.route(d).equals(lastOutput)) {
        tools.handler.postDelayed(
            () -> {
              if (tools.closed
                  || deadline <= SystemClock.elapsedRealtime()
                  || !tools.id().equals(pausedTrack)
                  || !tools.settings.getBoolean("resumeConnect", false)
                  || !tools.settings.getBoolean("pauseDisconnect", true)) return;
              for (AudioDeviceInfo connected : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
                if (connected.getId() == d.getId()) {
                  deadline = 0;
                  tools.player.play();
                  return;
                }
            },
            750);
        return;
      }
  }

  static boolean eligible(Context c, Library.Track t) {
    return t != null
        && (t.video || t.duration >= 600000)
        && c.getSharedPreferences("settings", 0).getBoolean("rememberLong", true);
  }

  static void save(Context c, String id, long ms, boolean end) {
    Library.Track t = Library.catalog(c).find(id);
    if (!eligible(c, t)) return;
    SharedPreferences.Editor p = c.getSharedPreferences("positions", 0).edit();
    if (end || ms < 5000 || ms >= t.duration - 5000) p.remove(id);
    else p.putLong(id, ms);
    p.apply();
  }

  static long position(Context c, Library.Track t) {
    if (!eligible(c, t)) return 0;
    long pos = c.getSharedPreferences("positions", 0).getLong(t.id, 0);
    return pos < 5000 || pos >= t.duration - 5000 ? 0 : pos;
  }

  @Override
  public void onPositionDiscontinuity(
      Player.PositionInfo old, Player.PositionInfo next, int reason) {
    if (suspended || old.mediaItem == null) return;
    if (next.mediaItem == null
        || !old.mediaItem.mediaId.equals(next.mediaItem.mediaId)
        || reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
      deadline = 0;
      save(
          tools.owner,
          old.mediaItem.mediaId,
          old.positionMs,
          reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    }
  }

  static void settings(MainActivity a, LinearLayout group) {
    SharedPreferences p = a.getSharedPreferences("settings", 0);
    a.settingSwitch(
        group,
        "영상과 10분 이상 곡 이어 듣기",
        p.getBoolean("rememberLong", true),
        b -> p.edit().putBoolean("rememberLong", b).apply());
    a.settingSwitch(
        group,
        "앱을 닫아도 계속 재생",
        p.getBoolean("keepPlaying", false),
        b -> p.edit().putBoolean("keepPlaying", b).apply());
    a.settingSwitch(
        group,
        "이어폰 분리 시 일시 정지",
        p.getBoolean("pauseDisconnect", true),
        b -> p.edit().putBoolean("pauseDisconnect", b).apply());
    a.settingSwitch(
        group,
        "같은 이어폰 2분 내 재연결 시 재생",
        p.getBoolean("resumeConnect", false),
        b -> p.edit().putBoolean("resumeConnect", b).apply());
    a.settingSwitch(group, "대기열이 끝나면 비슷한 곡 이어 듣기", EndlessQueue.on(a), on -> EndlessQueue.turn(a, on));
    int keys = p.getInt(SessionKeys.PREF, 0);
    a.settingRow(group, "queue", "알림과 잠금화면 버튼", SessionKeys.NAMES[keys], () -> {
      Panel panel = new Panel(a, "알림과 잠금화면 버튼");
      panel.choice("이전 · 다음 곡 버튼 옆에", SessionKeys.NAMES, keys, i -> {
        p.edit().putInt(SessionKeys.PREF, i).apply();
        if (PlaybackService.active() != null) PlaybackService.active().keys();
      });
      panel.onClose(a::render).show();
    });
    a.settingRow(group, "play", "블루투스 자동 재생", "차 · 이어폰", () -> AutoStart.show(a));
    a.settingSwitch(group, "워치에서 조작", a.studio.on("watch"), on -> {
      a.studio.put("watch", on ? "1" : "");
      Social.watch(a, a.player);
      if (!on) return;
      if (!Tour.allowed(a)) Tour.ask(a);
      a.toast("워치에 Cool Player 앱을 설치하거나 알림 공유를 켜세요");
    });
  }
}
