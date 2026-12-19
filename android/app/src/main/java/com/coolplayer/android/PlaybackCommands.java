package com.coolplayer.android;

import android.content.*;
import androidx.media3.common.Player;
import java.util.UUID;

/** Identical transport semantics for the activity and both widgets. */
final class PlaybackCommands {
  static boolean playing(Player p) {
    return p.getMediaItemCount() > 0
        && p.getPlayWhenReady()
        && p.getPlaybackState() != Player.STATE_ENDED
        && p.getPlayerError() == null;
  }

  static void toggle(Player p, Runnable startLibrary) {
    if (p.getMediaItemCount() == 0) {
      startLibrary.run();
      return;
    }
    if (p.getPlaybackState() == Player.STATE_ENDED) {
      p.seekToDefaultPosition(p.getCurrentMediaItemIndex());
    } else if (playing(p)) {
      p.pause();
      return;
    }
    if (p.getPlaybackState() == Player.STATE_IDLE) p.prepare();
    p.play();
  }

  // Only PendingIntents created by this app carry the private command marker.
  private static synchronized String marker(Context c) {
    SharedPreferences prefs = c.getSharedPreferences("private_commands", 0);
    String id = prefs.getString("id", null);
    if (id == null) {
      id = UUID.randomUUID().toString();
      prefs.edit().putString("id", id).apply();
    }
    return id;
  }

  static Intent command(Context c, String action) {
    return new Intent(c, PlaybackService.class).setAction(action).putExtra("source", marker(c));
  }

  static boolean internal(Context c, Intent in) {
    return marker(c).equals(in.getStringExtra("source"));
  }
}
