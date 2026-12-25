package com.coolplayer.android;

import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;

/** Opt-in local audio overlap. The session player owns focus, queue and all transport. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class Overlap implements Runnable {
  final PlaybackTools tools;
  ExoPlayer incoming;
  int index = -1;
  String id = "";
  float volume;
  final ToneProcessor tone = new ToneProcessor();

  /** Whole seconds, 1 to 12. Zero means songs follow each other without mixing. */
  static int seconds(String saved) {
    return saved.matches("[1-9]|1[0-2]") ? Integer.parseInt(saved) : 0;
  }

  /** Equal power, so the middle of the change is as loud as its ends. */
  static float level(float fraction, boolean rising) {
    double turn = Math.max(0, Math.min(1, fraction)) * Math.PI / 2;
    return (float) (rising ? Math.sin(turn) : Math.cos(turn));
  }

  Overlap(PlaybackTools tools) {
    this.tools = tools;
  }

  void reset() {
    tools.handler.removeCallbacks(this);
    if (incoming == null) return;
    incoming.release();
    incoming = null;
    tools.player.setVolume(volume);
  }

  void change(int reason) {
    long heard =
        incoming != null
                && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                && tools.player.getCurrentMediaItemIndex() == index
                && tools.id().equals(id)
            ? incoming.getCurrentPosition()
            : 0;
    reset();
    if (heard > 0) tools.player.seekTo(heard);
    schedule();
  }

  void schedule() {
    tools.handler.removeCallbacks(this);
    if (!tools.closed && tools.player.isPlaying() && tools.settings.contains("studio.overlap"))
      tools.handler.post(this);
    else reset();
  }

  public void run() {
    ExoPlayer p = tools.player;
    if (tools.closed || !p.isPlaying()) {
      reset();
      return;
    }
    int seconds = seconds(tools.settings.getString("studio.overlap", ""));
    if (seconds == 0) {
      reset();
      return;
    }
    long length = seconds * 1000L, left = p.getDuration() - p.getCurrentPosition();
    int next = p.getNextMediaItemIndex();
    if (next < 0
        || p.getRepeatMode() == Player.REPEAT_MODE_ONE
        || tools.b >= 0
        || p.getDuration() < 2 * length
        || left > length
        || tools.settings.contains("studio.stop")
        || tools.settings.getLong("sleepEnd", 0) > 0
        || tools.driving()) {
      reset();
      tools.handler.postDelayed(this, left > length ? Math.min(1000, left - length) : 500);
      return;
    }
    MediaItem item = p.getMediaItemAt(next);
    if (incoming != null && (next != index || !item.mediaId.equals(id))) reset();
    if (incoming == null) {
      Library lib = Library.catalog(tools.owner);
      Library.Track song = lib.find(item.mediaId), current = lib.find(tools.id());
      if (song == null
          || current == null
          || song.video
          || current.video
          || song.duration < length * 2
          || song.missing
          || song.id.equals(current.id)) return;
      volume = p.getVolume();
      index = next;
      id = song.id;
      try {
        // The next song already has its own loudness, equalizer and effects while it fades in.
        SoundPath.tune(tone, tools.owner, song, tools.device);
        incoming = new ExoPlayer.Builder(tools.owner,
            SoundPath.renderers(tools.owner, tone, track -> {})).setMediaSourceFactory(RemoteSource.media(tools.owner)).build();
        incoming.setAudioSessionId(p.getAudioSessionId());
        incoming.setAudioAttributes(p.getAudioAttributes(), false);
        incoming.setMediaItem(song.media());
        incoming.setVolume(0);
        incoming.setPlaybackParameters(p.getPlaybackParameters());
        incoming.prepare();
        incoming.play();
      } catch (RuntimeException e) {
        reset();
        return;
      }
    }
    if (incoming.getPlayerError() != null) {
      reset();
      return;
    }
    if (incoming.isPlaying()) {
      float fraction = 1 - left / (float) length;
      p.setVolume(volume * level(fraction, false));
      incoming.setVolume(volume * level(fraction, true));
    }
    tools.handler.postDelayed(this, 40);
  }
}
