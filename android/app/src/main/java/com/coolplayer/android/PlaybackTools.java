package com.coolplayer.android;

import android.content.*;
import android.media.AudioDeviceInfo;
import android.media.AudioTrack;
import android.os.*;
import androidx.media3.common.*;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.exoplayer.*;
import androidx.media3.exoplayer.audio.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PlaybackTools implements Player.Listener {
  final PlaybackService owner;
  final ToneProcessor tone = new ToneProcessor();
  final Listening history;
  final SharedPreferences settings, analysis;
  final Handler handler = new Handler(Looper.getMainLooper());
  ExoPlayer player;
  volatile AudioTrack output;
  boolean closed;
  String device = ToneProcessor.GLOBAL, label = "기본 출력", loopId = "";
  long a = -1, b = -1;
  final ExecutorService scanner = Executors.newSingleThreadExecutor();
  AtomicBoolean stop = new AtomicBoolean();
  String scanning = "";
  final android.media.AudioRouting.OnRoutingChangedListener listener =
      router -> {
        if (router == output) routed(router.getRoutedDevice());
      };
  private final Runnable refresh = this::update;
  final SharedPreferences.OnSharedPreferenceChangeListener changed = this::changed;

  void changed(SharedPreferences prefs, String k) {
    if (closed || player == null) return;
    if (prefs == analysis) {
      if (k == null || k.equals("l" + id())) update();
      else if (k.startsWith("l") && albumMode()) {
        handler.removeCallbacks(refresh);
        handler.postDelayed(refresh, 1000);
      }
    } else if (k == null
        || k.startsWith("tone.")
        || k.equals("skipSilence")
        || k.equals("albumGain")
        || k.equals("normalize")
        || k.equals("targetLufs")
        || k.equals("advancedEq")
        || k.equals("limitGain")) update();
  }

  PlaybackTools(PlaybackService service) {
    owner = service;
    settings = service.getSharedPreferences("settings", 0);
    analysis = service.getSharedPreferences("analysis", 0);
    history = new Listening(service);
  }

  DefaultRenderersFactory renderers() {
    return new DefaultRenderersFactory(owner) {
      @Override
      protected AudioSink buildAudioSink(
          Context context, boolean enableFloat, boolean playbackParams) {
        return new DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(false)
            .setAudioProcessors(new AudioProcessor[] {tone})
            .setAudioTrackProvider(
                (config, attributes, session, ctx) -> {
                  AudioTrack at =
                      DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(
                          config, attributes, session, ctx);
                  handler.post(() -> observe(at));
                  return at;
                })
            .build();
      }
    };
  }

  boolean albumMode() {
    return settings.getBoolean("albumGain", false);
  }

  void observe(AudioTrack at) {
    if (closed) return;
    if (output != null) output.removeOnRoutingChangedListener(listener);
    output = at;
    at.addOnRoutingChangedListener(listener, handler);
    routed(at.getRoutedDevice());
  }

  void routed(AudioDeviceInfo d) {
    if (d == null) return;
    String key = ToneProcessor.route(d);
    if (device.equals(key)) return;
    device = key;
    label = String.valueOf(d.getProductName());
    update();
  }

  boolean driving() {
    String address = settings.getString("carBluetoothAddress", "");
    return owner.carActive || (!address.isEmpty() && device.endsWith(":" + address));
  }

  void attach(ExoPlayer p) {
    player = p;
    player.addListener(this);
    settings.registerOnSharedPreferenceChangeListener(changed);
    analysis.registerOnSharedPreferenceChangeListener(changed);
    update();
  }

  String id() {
    return player.getCurrentMediaItem() == null ? "" : player.getCurrentMediaItem().mediaId;
  }

  void update() {
    if (closed || player == null) return;
    Library.Track t = Library.catalog(owner).find(id());
    ToneProcessor.Profile profile =
        settings.getBoolean("advancedEq", false)
            ? ToneProcessor.profile(settings, device)
            : new ToneProcessor.Profile();
    tone.next = new ToneProcessor.Settings(profile, Signal.gain(owner, t));
    boolean skip = settings.getBoolean("skipSilence", false);
    if (player.getSkipSilenceEnabled() != skip) player.setSkipSilenceEnabled(skip);
    boolean need =
        t != null && settings.getBoolean("normalize", false) && !analysis.contains("l" + t.id);
    if (!need || !id().equals(scanning)) {
      stop.set(true);
      scanning = "";
      if (need) {
        scanning = t.id;
        AtomicBoolean token = stop = new AtomicBoolean();
        scanner.execute(
            () -> {
              if (token.get()) return;
              try {
                Signal.analyze(owner, t, token, n -> {});
              } catch (Exception ignored) {
              }
            });
      }
    }
  }

  void clearLoop() {
    a = b = -1;
    loopId = "";
    handler.removeCallbacks(loop);
  }

  void markA() {
    clearLoop();
    loopId = id();
    a = player.getCurrentPosition();
  }

  boolean markB() {
    long end = player.getCurrentPosition();
    if (a < 0 || !id().equals(loopId) || end < a + 250) return false;
    b = end;
    player.seekTo(a);
    schedule();
    return true;
  }

  final Runnable loop = this::schedule;

  void schedule() {
    handler.removeCallbacks(loop);
    if (closed || b < 0 || !player.isPlaying() || !loopId.equals(id())) return;
    long pos = player.getCurrentPosition();
    if (pos >= b - 15 || pos < a - 100) {
      player.seekTo(a);
      pos = a;
    }
    handler.postDelayed(
        loop,
        Math.max(8, Math.min(500, (long) ((b - pos - 12) / player.getPlaybackParameters().speed))));
  }

  @Override
  public void onMediaItemTransition(MediaItem item, int reason) {
    if (!id().equals(loopId) || reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
      clearLoop();
    history.sync(player, reason, driving());
    update();
  }

  @Override
  public void onEvents(Player p, Player.Events events) {
    if (events.containsAny(
        Player.EVENT_PLAYBACK_STATE_CHANGED,
        Player.EVENT_IS_PLAYING_CHANGED,
        Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
        Player.EVENT_POSITION_DISCONTINUITY)) {
      history.sync(p, -1, driving());
      schedule();
      if (p.isPlaying() && output != null) routed(output.getRoutedDevice());
    }
  }

  void shutdown() {
    closed = true;
    stop.set(true);
    scanner.shutdownNow();
    handler.removeCallbacksAndMessages(null);
    settings.unregisterOnSharedPreferenceChangeListener(changed);
    analysis.unregisterOnSharedPreferenceChangeListener(changed);
    if (output != null) output.removeOnRoutingChangedListener(listener);
    player.removeListener(this);
    history.sync(player, -1, driving());
  }
}
