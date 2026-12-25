package com.coolplayer.android;

import android.os.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import com.coolplayer.android.Library.Track;
import java.util.*;

/** Goes on with songs like the last one when the queue is about to run out. Off until it is asked for. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class EndlessQueue {
  static final String PREF = "endlessQueue";
  private static final int MORE = 10;
  private static boolean looking;

  static boolean on(android.content.Context c) { return c.getSharedPreferences("settings", 0).getBoolean(PREF, false); }

  static void turn(android.content.Context c, boolean on) {
    c.getSharedPreferences("settings", 0).edit().putBoolean(PREF, on).apply();
    if (on && PlaybackService.active() != null) check(PlaybackService.active());
  }

  static void check(PlaybackService service) {
    ExoPlayer p = service.player;
    if (looking || !on(service) || p.getMediaItemCount() == 0
        || p.getRepeatMode() != Player.REPEAT_MODE_OFF || p.hasNextMediaItem() || p.getCurrentMediaItem() == null) return;
    Library lib = Library.catalog(service);
    Track last = lib.find(p.getCurrentMediaItem().mediaId);
    if (last == null) return;
    Set<String> heard = new HashSet<>();
    for (int i = 0; i < p.getMediaItemCount(); i++) heard.add(p.getMediaItemAt(i).mediaId);
    looking = true;
    Listening.io.execute(() -> {
      List<Track> more = new ArrayList<>();
      try {
        List<Track> songs = lib.page(0, lib.tracks.size());
        more = pick(songs, Listening.read(service, songs, System.currentTimeMillis()), last, heard, System.currentTimeMillis());
      } catch (RuntimeException e) {
        android.util.Log.w("CoolPlayer", "No similar songs", e);
      }
      List<Track> found = more;
      new Handler(Looper.getMainLooper()).post(() -> {
        looking = false;
        // Something else may have been chosen while looking.
        if (found.isEmpty() || PlaybackService.active() != service || p.hasNextMediaItem() || p.getCurrentMediaItem() == null
            || !p.getCurrentMediaItem().mediaId.equals(last.id)) return;
        PlayQueue.append(p, PlayQueue.media(found));
      });
    });
  }

  static List<Track> pick(List<Track> songs, Listening.Report report, Track last, Set<String> heard, long now) {
    List<Track> open = new ArrayList<>();
    for (Track t : songs) if (!t.missing && !t.video && !heard.contains(t.id)) open.add(t);
    List<Track> out = new ArrayList<>(report.mix(open, 6, last, now));
    out.removeIf(t -> heard.contains(t.id) || Studio.version(t).equals(Studio.version(last)));
    // Nothing alike: any unheard song is better than silence.
    if (out.isEmpty()) {
      out.addAll(open);
      Collections.shuffle(out);
    }
    return new ArrayList<>(out.subList(0, Math.min(MORE, out.size())));
  }
}
