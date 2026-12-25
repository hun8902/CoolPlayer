package com.coolplayer.android;

import android.app.PendingIntent;
import android.content.*;
import android.os.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.*;
import java.util.*;
import org.json.*;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public class PlaybackService extends MediaLibraryService {
  private static java.lang.ref.WeakReference<PlaybackService> service =
      new java.lang.ref.WeakReference<>(null);

  static PlaybackService active() {
    return service.get();
  }

  /** An alarm is ringing: nothing may leave it silent. */
  boolean waking;

  void wake(int fade) {
    endRise();
    waking = true;
    if (fade <= 0) return;
    wakeVolume = player.getVolume();
    wakeStart = SystemClock.elapsedRealtime();
    wakeLength = fade * 1000L;
    player.setVolume(wakeVolume * .01f);
    handler.postDelayed(rise, 150);
  }

  float wakeVolume = -1;
  long wakeStart, wakeLength;
  final Runnable rise =
      new Runnable() {
        public void run() {
          if (player == null || wakeVolume < 0) return;
          if (!player.getPlayWhenReady()
              || SystemClock.elapsedRealtime() - wakeStart >= wakeLength) {
            endRise();
            return;
          }
          player.setVolume(
              wakeVolume
                  * Math.max(
                      .01f, (SystemClock.elapsedRealtime() - wakeStart) / (float) wakeLength));
          handler.postDelayed(this, 150);
        }
      };

  void endRise() {
    handler.removeCallbacks(rise);
    if (player != null && wakeVolume >= 0) player.setVolume(wakeVolume);
    wakeVolume = -1;
  }

  PlaybackTools tools;
  boolean carActive;
  android.view.TextureView surface;

  void video(android.view.TextureView view) {
    if (player == null) return;
    if (surface != null && surface != view) player.clearVideoTextureView(surface);
    surface = view;
    if (view != null) player.setVideoTextureView(view);
    player.setTrackSelectionParameters(
        player
            .getTrackSelectionParameters()
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, view == null)
            .build());
  }

  /** Cars keep the lists they were given until they are told to ask again. */
  /** Brings the extra buttons up to date, and the heart on the open screen with them. */
  void keys() {
    if (session != null) session.setMediaButtonPreferences(SessionKeys.buttons(this, player));
  }

  static void libraryChanged() {
    PlaybackService live = active();
    if (live == null) return;
    live.handler.removeCallbacks(live.announce);
    live.handler.postDelayed(live.announce, 1500);
  }

  private final Runnable announce = () -> {
    if (this.session == null) return;
    keys();
    for (String parent : new String[] {AutoLibraryCallback.LIST, AutoLibraryCallback.ALBUM, AutoLibraryCallback.ARTIST,
        AutoLibraryCallback.SONGS, AutoLibraryCallback.FAV, AutoLibraryCallback.RECENT})
      this.session.notifyChildrenChanged(parent, Integer.MAX_VALUE, null);
  };

  static void libraryRestored() {
    PlaybackService live = active();
    if (live != null && !live.restored) live.restoreQueue();
  }

  ExoPlayer player;
  boolean queueDirty, restored;

  static void removeDeleted(Set<String> removed) {
    PlaybackService s = active();
    if (s == null || s.player == null)
      return; // restoreQueue also filters deleted IDs on cold start.
    for (int i = s.player.getMediaItemCount() - 1; i >= 0; i--)
      if (removed.contains(s.player.getMediaItemAt(i).mediaId)) s.player.removeMediaItem(i);
  }

  static long resumePosition(boolean found, String id, String savedId, long position) {
    return found && id.equals(savedId) ? Math.max(0, position) : 0;
  }

  static long remaining(long end, long now) {
    return Math.max(0, end - now);
  }

  float beforeFade = -1;

  void restoreFade() {
    handler.removeCallbacks(fader);
    if (beforeFade >= 0 && player != null) player.setVolume(beforeFade);
    beforeFade = -1;
  }

  final Runnable fader =
      new Runnable() {
        public void run() {
          if (player == null) return;
          long left =
              getSharedPreferences("settings", 0).getLong("sleepEnd", 0)
                  - System.currentTimeMillis();
          if (left <= 0) return;
          if (beforeFade < 0) beforeFade = player.getVolume();
          player.setVolume(beforeFade * Math.min(1f, left / 15000f));
          handler.postDelayed(this, 200);
        }
      };

  void syncTimer() {
    restoreFade();
    handler.removeCallbacks(sleep);
    long end = getSharedPreferences("settings", 0).getLong("sleepEnd", 0);
    if (end > 0) {
      long delay = remaining(end, System.currentTimeMillis());
      handler.postDelayed(sleep, delay);
      if (!"0".equals(getSharedPreferences("settings", 0).getString("studio.fade", "")))
        handler.postDelayed(fader, Math.max(0, delay - 15000));
    }
  }

  void scheduleProgress() {
    handler.removeCallbacks(persist);
    if (player.isPlaying()) handler.postDelayed(persist, 5000);
  }

  MediaLibrarySession session;
  final AppEqualizer equalizer = new AppEqualizer();
  final android.content.SharedPreferences.OnSharedPreferenceChangeListener eqListener =
      (prefs, key) -> {
        if (("eqPreset".equals(key) || "advancedEq".equals(key)) && player != null)
          applyEqualizer();
      };

  void applyEqualizer() {
    if (getSharedPreferences("settings", 0).getBoolean("advancedEq", false)) {
      equalizer.release();
      return;
    }
    boolean applied = equalizer.apply(this, player.getAudioSessionId());
    getSharedPreferences("playback", 0).edit().putBoolean("eqApplied", applied).apply();
    if (!applied && player.getAudioSessionId() > 0)
      android.widget.Toast.makeText(
              this,
              AppLanguage.text(this, "현재 오디오 출력에서 이퀄라이저를 사용할 수 없습니다"),
              android.widget.Toast.LENGTH_LONG)
          .show();
  }

  final Handler handler = new Handler(Looper.getMainLooper());
  static final String SLEEP = BuildConfig.APPLICATION_ID + ".SLEEP";
  final Runnable sleep =
      () -> {
        if (player != null) {
          player.pause();
          restoreFade();
          getSharedPreferences("settings", 0).edit().remove("sleepEnd").apply();
        }
      };
  final Runnable persist =
      new Runnable() {
        public void run() {
          if (player != null && player.isPlaying()) {
            tools.history.sync(player, -1, tools.driving());
            savePosition();
            scheduleProgress();
          }
        }
      };

  @Override
  public void onCreate() {
    super.onCreate();
    tools = new PlaybackTools(this);
    player =
        new ExoPlayer.Builder(this, tools.renderers())
            .setMediaSourceFactory(RemoteSource.media(this))
            .setAudioAttributes(
                new AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true)
            .setHandleAudioBecomingNoisy(
                getSharedPreferences("settings", 0).getBoolean("pauseDisconnect", true))
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build();
    video(null);
    SharedPreferences sound = getSharedPreferences("playback", 0);
    player.setPlaybackParameters(new PlaybackParameters(
        Math.max(.25f, Math.min(4, sound.getFloat("speed", 1))), Math.max(.25f, Math.min(4, sound.getFloat("pitch", 1)))));
    tools.attach(player);
    PendingIntent open =
        PendingIntent.getActivity(
            this,
            0,
            new Intent(this, MainActivity.class),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    session =
        new MediaLibrarySession.Builder(this, player, new AutoLibraryCallback(this))
            .setSessionActivity(open)
            .setMediaButtonPreferences(SessionKeys.buttons(this, player))
            .build();
    getSharedPreferences("settings", 0).registerOnSharedPreferenceChangeListener(eqListener);
    service = new java.lang.ref.WeakReference<>(this);
    restoreQueue();
    syncTimer();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onMediaItemTransition(MediaItem item, int reason) {
            keys();
            EndlessQueue.check(PlaybackService.this);
          }

          @Override
          public void onTimelineChanged(Timeline timeline, int reason) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) EndlessQueue.check(PlaybackService.this);
          }

          @Override
          public void onPlaybackParametersChanged(PlaybackParameters now) {
            // Practising a passage changes the speed only for as long as it lasts.
            if (tools.original == null)
              getSharedPreferences("playback", 0).edit().putFloat("speed", now.speed).putFloat("pitch", now.pitch).apply();
          }

          @Override
          public void onShuffleModeEnabledChanged(boolean enabled) {
            if (enabled) PlayQueue.mix(player);
            keys();
          }

          @Override
          public void onAudioSessionIdChanged(int id) {
            getSharedPreferences("playback", 0).edit().putInt("audioSession", id).apply();
            equalizer.release();
            applyEqualizer();
          }

          @Override
          public void onEvents(Player p, Player.Events events) {
            if (events.contains(Player.EVENT_TIMELINE_CHANGED)) queueDirty = true;
            if (events.containsAny(
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_MEDIA_METADATA_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED,
                Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                Player.EVENT_PLAYER_ERROR)) saveQueue();
            if (events.containsAny(
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_MEDIA_METADATA_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_PLAYER_ERROR)) PlayerWidget.updateAll(PlaybackService.this, p);
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) scheduleProgress();
            if (waking && events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) && !p.getPlayWhenReady()) {
              waking = false;
              MusicAlarm.quiet(PlaybackService.this);
            }
          }
        });
    scheduleProgress();
  }

  @Override
  public MediaLibrarySession onGetSession(MediaSession.ControllerInfo info) {
    return session;
  }

  /** Whether Android counts this service as a foreground one at this moment. */
  private boolean foreground() {
    if (Build.VERSION.SDK_INT >= 29) return getForegroundServiceType() != 0;
    for (android.app.ActivityManager.RunningServiceInfo running :
        getSystemService(android.app.ActivityManager.class).getRunningServices(Integer.MAX_VALUE))
      if (running.pid == android.os.Process.myPid() && getClass().getName().equals(running.service.getClassName()))
        return running.foreground;
    return false;
  }

  /** Shown for the moment between a start and the media notification that replaces it. */
  private android.app.Notification placeholder() {
    getSystemService(android.app.NotificationManager.class)
        .createNotificationChannel(
            new android.app.NotificationChannel(
                "widget_playback", "Cool Player", android.app.NotificationManager.IMPORTANCE_LOW));
    return new android.app.Notification.Builder(this, "widget_playback")
        .setSmallIcon(R.drawable.brand_mono)
        .setContentTitle("Cool Player")
        .setContentText(AppLanguage.text(this, "재생"))
        .setContentIntent(session == null ? null : session.getSessionActivity())
        .setOnlyAlertOnce(true)
        .build();
  }

  /**
   * Android stops the app for not responding when a service started with startForegroundService
   * never calls startForeground, and an intent does not say which kind of start brought it. Some
   * starts ask for nothing this service acts on: one Media3 sent while the previous service was
   * shutting down, a widget button older than the app's data, a headset button with nothing to
   * play, another app. Each of them is answered here, under a number of its own so that the media
   * notification is left alone.
   */
  private void answer() {
    if (foreground()) return;
    try {
      startForeground(ANSWER, placeholder());
      stopForeground(STOP_FOREGROUND_REMOVE);
    } catch (RuntimeException refused) {
      // Android refuses this from the background, and such a start was never a foreground one.
    }
  }

  private static final int ANSWER = 1003;

  /**
   * Ends the service. Media3 keeps a player that has just paused in the foreground for a while,
   * and each time it does it asks Android to start the service again. Asked while the service is
   * on its way out, that start reaches a new service which shows no notification. Media3's own
   * way out gives up the foreground for good before it pauses.
   */
  private void leave() {
    stopForeground(STOP_FOREGROUND_REMOVE);
    pauseAllPlayersAndStopSelf();
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int id) {
    // Widget PendingIntents deliver directly to the owner of the player. No transient
    // controller can disconnect before the command reaches the playback thread.
    String action = intent == null ? null : intent.getAction();
    String prefix = getPackageName() + ".widget.";
    boolean command = action != null && (action.startsWith(prefix) || SLEEP.equals(action));
    if (command && !PlaybackCommands.internal(this, intent)) {
      answer();
      return START_NOT_STICKY;
    }
    if (action != null) {
      // The media notification already there says more than the placeholder would.
      if (action.startsWith(prefix) && !foreground())
        startForeground(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, placeholder());
      if (action.startsWith(prefix) && !action.equals(prefix + "play")) endRise();
      long settle = 1000;
      if (action.equals(prefix + "playlist")) {
        Library library = Library.catalog(this);
        ArrayList<String> ids = library.playlists.get(intent.getStringExtra("playlist"));
        ArrayList<MediaItem> items = new ArrayList<>();
        if (ids != null)
          for (String trackId : ids) {
            Library.Track track = library.find(trackId);
            if (track != null) items.add(track.media());
          }
        if (!items.isEmpty())
          PlayQueue.start(player, items, 0,
              PlaybackContinuity.position(this, Library.catalog(this).find(items.get(0).mediaId)));
      } else if (action.equals(prefix + "wake")) MusicAlarm.wake(this, intent.getStringExtra("alarm"));
      else if (action.equals(prefix + "wake_stop")) MusicAlarm.answered(this, intent.getStringExtra("alarm"), false);
      else if (action.equals(prefix + "wake_again")) MusicAlarm.answered(this, intent.getStringExtra("alarm"), true);
      else if (action.equals(prefix + "connected")) {
        String device = intent.getStringExtra("device");
        settle = AutoStart.delay(this, device) + 1500;
        handler.postDelayed(() -> AutoStart.play(this, device), settle - 1500);
      } else if (action.equals(prefix + "previous")) player.seekToPreviousMediaItem();
      else if (action.equals(prefix + "next")) player.seekToNextMediaItem();
      else if (action.equals(prefix + "pause")) player.pause();
      else if (action.equals(prefix + "toggle")
          || action.equals(prefix + "play") && !PlaybackCommands.playing(player)) {
        PlaybackCommands.toggle(
            player,
            () -> {
              Library lib = Library.catalog(this);
              ArrayList<MediaItem> songs = new ArrayList<>();
              for (Library.Track t : lib.page(0, lib.tracks.size())) songs.add(t.media());
              if (!songs.isEmpty())
                PlayQueue.start(player, songs, 0,
                    PlaybackContinuity.position(this, Library.catalog(this).find(songs.get(0).mediaId)));
            });
      }
      if (action.startsWith(prefix)) {
        saveQueue();
        PlayerWidget.updateAll(this, player);
        handler.postDelayed(
            () -> {
              if (!player.getPlayWhenReady() || player.getMediaItemCount() == 0) leave();
            },
            settle);
      }
    }
    if (intent != null && SLEEP.equals(intent.getAction())) {
      handler.removeCallbacks(sleep);
      long minutes = intent.getLongExtra("minutes", 0);
      minutes = Math.min(1440, Math.max(0, minutes));
      getSharedPreferences("settings", 0)
          .edit()
          .putLong("sleepEnd", minutes > 0 ? System.currentTimeMillis() + minutes * 60_000 : 0)
          .apply();
      syncTimer();
    }
    int result = super.onStartCommand(intent, flags, id);
    if (intent != null && !command) answer();
    return result;
  }

  void savePosition() {
    if (!restored || player == null) return;
    if (player.getCurrentMediaItem() != null)
      PlaybackContinuity.save(
          this,
          player.getCurrentMediaItem().mediaId,
          player.getCurrentPosition(),
          player.getPlaybackState() == Player.STATE_ENDED);
    getSharedPreferences("playback_position", 0)
        .edit()
        .putString(
            "track",
            player.getCurrentMediaItem() == null ? "" : player.getCurrentMediaItem().mediaId)
        .putLong("position", Math.max(0, player.getCurrentPosition()))
        .apply();
  }

  void saveQueue() {
    if (player == null || !restored) return;
    savePosition();
    SharedPreferences.Editor edit = getSharedPreferences("playback", 0).edit();
    if (queueDirty) {
      JSONArray a = new JSONArray();
      for (int i = 0; i < player.getMediaItemCount(); i++) a.put(player.getMediaItemAt(i).mediaId);
      edit.putString("queue", a.toString());
      edit.putString("order", player.getShuffleModeEnabled() ? new JSONArray(PlayQueue.order(player)).toString() : "");
      queueDirty = false;
    }
    // A practice loop that speeds up by itself must not become the speed of everything.
    PlaybackParameters pace =
        tools.original != null ? tools.original : player.getPlaybackParameters();
    edit.putFloat("speed", pace.speed).putFloat("pitch", pace.pitch);
    edit.putInt("index", player.getCurrentMediaItemIndex())
        .putBoolean("shuffle", player.getShuffleModeEnabled())
        .putInt("repeat", player.getRepeatMode())
        .putString(
            "title",
            String.valueOf(
                player.getMediaMetadata().title == null
                    ? "Cool Player"
                    : player.getMediaMetadata().title))
        .putString(
            "artist",
            player.getMediaMetadata().artist == null
                ? ""
                : String.valueOf(player.getMediaMetadata().artist))
        .apply();
  }

  void restoreQueue() {
    try {
      SharedPreferences p = getSharedPreferences("playback", 0);
      JSONArray a = new JSONArray(p.getString("queue", "[]"));
      Library l = Library.catalog(this);
      if (LibraryStore.get(this).failure != null) return;
      restored = true;
      ArrayList<MediaItem> items = new ArrayList<>();
      boolean found = false;
      int old = p.getInt("index", 0), index = 0;
      for (int i = 0; i < a.length(); i++) {
        Library.Track t = l.find(a.getString(i));
        if (t != null) {
          if (i == old) {
            index = items.size();
            found = true;
          }
          items.add(t.media());
        }
      }
      if (!items.isEmpty()) {
        SharedPreferences resume = getSharedPreferences("playback_position", 0);
        long position = found ? p.getLong("position", 0) : 0;
        if (resume.contains("track"))
          position =
              resumePosition(
                  found,
                  items.get(index).mediaId,
                  resume.getString("track", ""),
                  resume.getLong("position", 0));
        player.setMediaItems(items, index, Math.max(0, position));
        // A server is contacted when the listener presses play, not whenever the service starts.
        if (!RemoteTracks.remote(items.get(index))) player.prepare();
      }
      player.setShuffleModeEnabled(p.getBoolean("shuffle", false));
      if (player.getShuffleModeEnabled() && items.size() == a.length()) {
        String text = p.getString("order", "");
        JSONArray saved = new JSONArray(text.isEmpty() ? "[]" : text);
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < saved.length(); i++) order.add(saved.getInt(i));
        if (order.size() == items.size() && new HashSet<>(order).size() == order.size()
            && Collections.min(order) == 0 && Collections.max(order) == order.size() - 1) PlayQueue.order(player, order);
      }
      player.setRepeatMode(p.getInt("repeat", Player.REPEAT_MODE_OFF));
      player.setPlaybackParameters(SoundLab.pace(p.getFloat("speed", 1), p.getFloat("pitch", 1)));
      queueDirty = items.size() != a.length();
    } catch (Exception error) {
      restored = true;
      android.util.Log.w("CoolPlayer", "Queue restore failed", error);
    }
  }

  @Override
  public void onTaskRemoved(Intent rootIntent) {
    if (player != null && player.isPlaying() && getSharedPreferences("settings", 0).getBoolean("keepPlaying", false)) return;
    // Removing the app from Recents ends playback unless the listener chose otherwise.
    handler.removeCallbacks(sleep);
    restoreFade();
    getSharedPreferences("settings", 0).edit().remove("sleepEnd").apply();
    leave();
    if (player != null) {
      saveQueue();
      PlayerWidget.updateAll(this, player);
    }
  }

  @Override
  public void onDestroy() {
    endRise();
    handler.removeCallbacksAndMessages(null);
    saveQueue();
    if (player != null) {
      player.pause();
      PlayerWidget.updateAll(this, player);
    }
    getSharedPreferences("settings", 0).unregisterOnSharedPreferenceChangeListener(eqListener);
    tools.shutdown();
    video(null);
    equalizer.release();
    if (session != null) session.release();
    if (player != null) player.release();
    if (active() == this) service.clear();
    player = null;
    handler.removeCallbacksAndMessages(null);
    super.onDestroy();
  }
}
