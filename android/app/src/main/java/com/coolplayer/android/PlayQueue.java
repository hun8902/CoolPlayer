package com.coolplayer.android;

import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.ShuffleOrder;
import java.util.*;

/** What plays next. The order shown, saved and changed here is always the order that is heard. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PlayQueue {
  /** Marks songs the user asked to hear next, so that several taps play in the order tapped. */
  private static final Object NEXT = new Object();

  /** The service runs in this process; its own player accepts an exact order while shuffled. */
  static ExoPlayer player() {
    PlaybackService s = PlaybackService.active();
    return s == null ? null : s.player;
  }

  static List<Integer> order(Player p) {
    Timeline line = p.getCurrentTimeline();
    int count = p.getMediaItemCount();
    boolean mixed = p.getShuffleModeEnabled();
    List<Integer> out = new ArrayList<>(count);
    if (mixed && line.getWindowCount() == count)
      for (int i = line.getFirstWindowIndex(true); i != C.INDEX_UNSET && out.size() < count;
          i = line.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)) out.add(i);
    if (out.size() != count) {
      out.clear();
      for (int i = 0; i < count; i++) out.add(i);
    }
    return out;
  }

  static void order(ExoPlayer p, List<Integer> order) {
    if (order.size() != p.getMediaItemCount()) return;
    int[] rows = new int[order.size()];
    for (int i = 0; i < rows.length; i++) rows[i] = order.get(i);
    p.setShuffleOrder(new ShuffleOrder.DefaultShuffleOrder(rows, System.nanoTime()));
  }

  /** Shuffles around the song being heard, so that every other song is still to come. */
  static void mix(ExoPlayer p) {
    int count = p.getMediaItemCount(), now = p.getCurrentMediaItemIndex();
    List<Integer> rows = new ArrayList<>(count);
    for (int i = 0; i < count; i++) if (i != now) rows.add(i);
    Collections.shuffle(rows);
    if (count > 0) rows.add(0, now);
    order(p, rows);
  }

  static void start(ExoPlayer p, List<MediaItem> items, int index, long position) {
    p.setMediaItems(items, index, Math.max(0, position));
    if (p.getShuffleModeEnabled()) mix(p);
    p.prepare();
    p.play();
  }

  static List<MediaItem> media(List<Library.Track> songs) {
    List<MediaItem> items = new ArrayList<>(songs.size());
    for (Library.Track t : songs) items.add(t.media());
    return items;
  }

  private static boolean asked(MediaItem item) {
    return item.localConfiguration != null && item.localConfiguration.tag == NEXT;
  }

  /** @return where in the playing order the first song landed. */
  static int next(ExoPlayer p, List<MediaItem> items) {
    if (p.getMediaItemCount() == 0) {
      p.setMediaItems(items);
      p.prepare();
      return 0;
    }
    List<Integer> order = order(p);
    int last = order.indexOf(p.getCurrentMediaItemIndex());
    while (last + 1 < order.size() && asked(p.getMediaItemAt(order.get(last + 1)))) last++;
    List<MediaItem> marked = new ArrayList<>();
    for (MediaItem item : items) marked.add(item.buildUpon().setTag(NEXT).build());
    insert(p, marked, order, last + 1);
    return last + 1;
  }

  static void append(ExoPlayer p, List<MediaItem> items) {
    if (p.getMediaItemCount() == 0) {
      p.setMediaItems(items);
      p.prepare();
      return;
    }
    List<Integer> order = order(p);
    insert(p, items, order, order.size());
  }

  private static void insert(ExoPlayer p, List<MediaItem> items, List<Integer> order, int place) {
    int at = place == 0 ? 0 : place >= order.size() && !p.getShuffleModeEnabled()
        ? p.getMediaItemCount() : order.get(place - 1) + 1;
    p.addMediaItems(at, items);
    if (!p.getShuffleModeEnabled()) return;
    for (int i = 0; i < order.size(); i++) if (order.get(i) >= at) order.set(i, order.get(i) + items.size());
    for (int i = 0; i < items.size(); i++) order.add(place + i, at + i);
    order(p, order);
  }

  /** Both places count in the order that is heard. */
  static void move(ExoPlayer p, int from, int to) {
    if (from == to || from < 0 || to < 0 || from >= p.getMediaItemCount() || to >= p.getMediaItemCount()) return;
    if (!p.getShuffleModeEnabled()) {
      p.moveMediaItem(from, to);
      return;
    }
    List<Integer> order = order(p);
    order.add(to, order.remove(from));
    order(p, order);
  }

  /** @return puts the song back where it was. */
  static Runnable remove(ExoPlayer p, int place) {
    List<Integer> order = order(p);
    if (place < 0 || place >= order.size()) return () -> {};
    int index = order.get(place);
    MediaItem item = p.getMediaItemAt(index);
    int count = order.size();
    p.removeMediaItem(index);
    return () -> {
      ExoPlayer live = player();
      if (live == null) return;
      live.addMediaItem(Math.min(index, live.getMediaItemCount()), item);
      if (live.getShuffleModeEnabled() && live.getMediaItemCount() == count) order(live, order);
      if (live.getPlaybackState() == Player.STATE_IDLE) live.prepare();
    };
  }

  /** Leaves the song being heard. */
  static Runnable clear(ExoPlayer p) {
    int now = p.getCurrentMediaItemIndex(), count = p.getMediaItemCount();
    List<Integer> order = order(p);
    List<MediaItem> before = new ArrayList<>(), after = new ArrayList<>();
    for (int i = 0; i < count; i++) if (i != now) (i < now ? before : after).add(p.getMediaItemAt(i));
    String kept = p.getCurrentMediaItem() == null ? "" : p.getCurrentMediaItem().mediaId;
    if (now + 1 < count) p.removeMediaItems(now + 1, count);
    if (now > 0) p.removeMediaItems(0, now);
    return () -> {
      ExoPlayer live = player();
      if (live == null || live.getMediaItemCount() != 1 || !live.getMediaItemAt(0).mediaId.equals(kept)) return;
      live.addMediaItems(after);
      live.addMediaItems(0, before);
      if (live.getShuffleModeEnabled()) order(live, order);
    };
  }

  /** Goes to a moment in a song without throwing away what was queued. */
  static void jump(ExoPlayer p, MediaItem item, long position) {
    int index = -1;
    if (p.getCurrentMediaItem() != null && p.getCurrentMediaItem().mediaId.equals(item.mediaId))
      index = p.getCurrentMediaItemIndex();
    for (int i = 0; index < 0 && i < p.getMediaItemCount(); i++)
      if (p.getMediaItemAt(i).mediaId.equals(item.mediaId)) index = i;
    if (index < 0) {
      if (p.getMediaItemCount() == 0) p.setMediaItem(item);
      else {
        List<Integer> order = order(p);
        insert(p, Collections.singletonList(item), order, order.indexOf(p.getCurrentMediaItemIndex()) + 1);
        index = p.getCurrentMediaItemIndex() + 1;
      }
    }
    p.seekTo(Math.max(0, index), Math.max(0, position));
    p.prepare();
    p.play();
  }
}
