package com.coolplayer.android;

import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;

/** Opt-in local audio overlap. The session player owns focus, queue and all transport. */
final class Overlap implements Runnable {
  final PlaybackTools tools;
  ExoPlayer incoming;
  int index = -1;
  String id = "";
  float volume;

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
    String key = tools.settings.getString("studio.overlap", "");
    if (!key.matches("[2358]")) {
      reset();
      return;
    }
    long length = Integer.parseInt(key) * 1000L, left = p.getDuration() - p.getCurrentPosition();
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
        incoming = new ExoPlayer.Builder(tools.owner).build();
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
      float fraction = Math.max(0, Math.min(1, 1 - left / (float) length));
      p.setVolume(volume * (1 - fraction));
      incoming.setVolume(volume * fraction);
    }
    tools.handler.postDelayed(this, 40);
  }
}
