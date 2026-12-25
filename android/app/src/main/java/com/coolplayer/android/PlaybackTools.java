package com.coolplayer.android;

import android.content.*;
import android.media.AudioDeviceInfo;
import android.media.AudioTrack;
import android.os.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PlaybackTools implements Player.Listener {
  final PlaybackService owner;
  final Overlap overlap = new Overlap(this);
  final PlaybackContinuity continuity;
  final ToneProcessor tone = new ToneProcessor();
  final Listening history;
  final SharedPreferences settings;
  final Handler handler = new Handler(Looper.getMainLooper());
  ExoPlayer player;
  RemoteGuard remote;
  volatile AudioTrack output;
  boolean closed;
  String device = ToneProcessor.GLOBAL, label = "기본 출력", loopId = "";
  long a = -1, b = -1;
  final CarBluetooth car;
  final androidx.lifecycle.LiveData<Integer> projection;
  final androidx.lifecycle.Observer<Integer> carChanged =
      type ->
          vehicle(
              type != null
                  && (type == androidx.car.app.connection.CarConnection.CONNECTION_TYPE_PROJECTION
                      || type == androidx.car.app.connection.CarConnection.CONNECTION_TYPE_NATIVE));

  void vehicle(boolean active) {
    owner.carActive = active;
    vehicleSync();
  }

  void vehicleSync() {
    if (player != null && !closed) history.sync(player, -1, driving());
  }

  void refreshSoon() {
    handler.removeCallbacks(refresh);
    handler.postDelayed(refresh, 200);
  }

  AtomicBoolean stop = new AtomicBoolean();
  String scanning = "";
  final android.media.AudioRouting.OnRoutingChangedListener listener =
      router -> {
        if (router == output) routed(router.getRoutedDevice());
      };
  private final Runnable refresh = this::update;
  final SharedPreferences.OnSharedPreferenceChangeListener changed = this::changed;

  void changed(SharedPreferences prefs, String k) {
    if (!closed && player != null && "pauseDisconnect".equals(k))
      player.setHandleAudioBecomingNoisy(settings.getBoolean(k, true));
    if (closed || player == null) return;
    if ("studio.overlap".equals(k)) overlap.schedule();
    if ("studio.private".equals(k)) {
      history.sync(player, -1, driving());
      Social.watch(owner, player);
    }
    if ("studio.fade".equals(k)) owner.syncTimer();
    if (k == null
        || k.startsWith("studio.sound.")
        || k.startsWith("studio.route.")
        || k.startsWith("tone.")
        || k.equals("skipSilence")
        || k.equals("albumGain")
        || k.equals("normalize")
        || k.equals("targetLufs")
        || k.equals("advancedEq")
        || k.equals("limitGain")) {
      handler.removeCallbacks(refresh);
      handler.postDelayed(refresh, 35);
    }
  }

  PlaybackTools(PlaybackService service) {
    owner = service;
    continuity = new PlaybackContinuity(this);
    settings = service.getSharedPreferences("settings", 0);
    car = new CarBluetooth(service);
    projection = new androidx.car.app.connection.CarConnection(service).getType();
    history = new Listening(service);
  }

  DefaultRenderersFactory renderers() {
    return SoundPath.renderers(owner, tone, at -> handler.post(() -> observe(at)));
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
    return owner.carActive
        || car.connected()
        || (!address.isEmpty() && device.endsWith(":" + address));
  }

  void attach(ExoPlayer p) {
    player = p;
    continuity.start();
    player.addListener(this);
    remote = new RemoteGuard(owner, p);
    settings.registerOnSharedPreferenceChangeListener(changed);
    car.start(this::vehicleSync);
    projection.observeForever(carChanged);
    AnalysisStore.work.execute(
        () -> {
          try {
            AnalysisStore.open(owner);
            AnalysisStore.notifyPlayer();
          } catch (RuntimeException e) {
            android.util.Log.w("CoolPlayer", "Analysis cache unavailable", e);
          }
        });
    update();
  }

  String id() {
    return player.getCurrentMediaItem() == null ? "" : player.getCurrentMediaItem().mediaId;
  }

  void update() {
    if (closed || player == null) return;
    Library.Track t = Library.catalog(owner).find(id());
    SoundPath.tune(tone, owner, t, device);
    boolean skip = settings.getBoolean("skipSilence", false);
    if (player.getSkipSilenceEnabled() != skip) player.setSkipSilenceEnabled(skip);
    boolean need = t != null && settings.getBoolean("normalize", false);
    if (!need || !id().equals(scanning)) {
      stop.set(true);
      scanning = "";
      if (need) {
        scanning = t.id;
        AtomicBoolean token = stop = new AtomicBoolean();
        AnalysisStore.work.execute(
            () -> {
              if (token.get()) return;
              try {
                AnalysisStore.analyze(owner, t, token);
                AnalysisStore.notifyPlayer();
              } catch (Exception ignored) {
              }
            });
      }
    }
  }

  int repeats, step;
  PlaybackParameters original;

  void clearLoop() {
    repeats = step = 0;
    PlaybackParameters restore = original;
    original = null;
    a = b = -1;
    loopId = "";
    handler.removeCallbacks(loop);
    if (restore != null && !closed) player.setPlaybackParameters(restore);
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
      boolean advance = pos >= b - 15;
      if (advance && repeats > 0 && --repeats == 0) {
        clearLoop();
        player.pause();
        return;
      }
      player.seekTo(a);
      if (advance && step > 0)
        player.setPlaybackSpeed(Math.min(2f, player.getPlaybackParameters().speed + step / 100f));
      pos = a;
    }
    handler.postDelayed(
        loop,
        Math.max(8, Math.min(500, (long) ((b - pos - 12) / player.getPlaybackParameters().speed))));
  }

  /** Without a connection every song would fail in turn, so only broken songs are passed over. */
  static boolean skips(SharedPreferences settings, PlaybackException error) {
    return !"0".equals(settings.getString("studio.skipError", ""))
        && !RemoteGuard.stops(error)
        && error.errorCode != PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        && error.errorCode != PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT;
  }

  String previousAlbum = "";
  int consecutiveErrors;

  @Override
  public void onPlayerError(PlaybackException error) {
    boolean last = !player.hasNextMediaItem() || ++consecutiveErrors >= player.getMediaItemCount();
    if (owner.waking && last) {
      // Nothing in the list can be played, but the alarm still has to be heard.
      handler.post(() -> {
        if (closed || !owner.waking || MusicAlarm.SOUND.equals(id())) return;
        consecutiveErrors = 0;
        MusicAlarm.fallback(player);
      });
      return;
    }
    if (last || !owner.waking && !skips(settings, error)) return;
    handler.post(
        () -> {
          if (!closed && player.getPlayerError() == error && player.hasNextMediaItem()) {
            MainActivity screen = LyricJob.screen.get();
            if (screen != null) screen.skipped(id(), error);
            player.seekToNextMediaItem();
            player.prepare();
          }
        });
  }

  @Override
  public void onIsPlayingChanged(boolean playing) {
    overlap.schedule();
    if (playing) consecutiveErrors = 0;
  }

  @Override
  public void onMediaItemTransition(MediaItem item, int reason) {
    overlap.change(reason);
    if (!id().equals(loopId) || reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
      clearLoop();
    String stop = settings.getString("studio.stop", "");
    {
      Library catalog = Library.catalog(owner);
      catalog.shelve();
      Library.Track song = item == null ? null : catalog.find(item.mediaId);
      String album = song == null ? "" : song.albumLabel();
      boolean same = !previousAlbum.isEmpty() && previousAlbum.equals(album);
      previousAlbum = album;
      if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
        int left = QuickSheets.songs(stop);
        if (left == 1 || "2".equals(stop) && !same) {
          player.pause();
          settings.edit().remove("studio.stop").apply();
        } else if (left > 1) settings.edit().putString("studio.stop", "n" + (left - 1)).apply();
      }
    }
    scanning = "";
    history.sync(player, reason, driving());
    update();
  }

  @Override
  public void onEvents(Player p, Player.Events events) {
    if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)
        && !events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
      overlap.reset();
      overlap.schedule();
    }
    if (p.getPlaybackState() == Player.STATE_ENDED && settings.contains("studio.stop"))
      settings.edit().remove("studio.stop").apply();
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
    Social.watch(owner, null);
    overlap.reset();
    closed = true;
    continuity.stop();
    stop.set(true);

    handler.removeCallbacksAndMessages(null);
    settings.unregisterOnSharedPreferenceChangeListener(changed);
    projection.removeObserver(carChanged);
    car.stop();
    if (output != null) output.removeOnRoutingChangedListener(listener);
    player.removeListener(this);
    remote.close();
    history.sync(player, -1, driving());
  }
}
