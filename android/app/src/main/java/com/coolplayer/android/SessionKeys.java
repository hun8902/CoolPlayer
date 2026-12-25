package com.coolplayer.android;

import android.content.Context;
import android.os.Bundle;
import androidx.media3.common.*;
import androidx.media3.session.*;
import com.google.common.collect.ImmutableList;

/** The extra buttons in the notification, on the lock screen and in the car. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class SessionKeys {
  static final SessionCommand FAVORITE = new SessionCommand("com.coolplayer.FAVORITE", Bundle.EMPTY),
      SHUFFLE = new SessionCommand("com.coolplayer.SHUFFLE", Bundle.EMPTY),
      BACK = new SessionCommand("com.coolplayer.BACK10", Bundle.EMPTY),
      AHEAD = new SessionCommand("com.coolplayer.AHEAD10", Bundle.EMPTY);
  static final SessionCommand[] ALL = {FAVORITE, SHUFFLE, BACK, AHEAD};
  static final String PREF = "sessionKeys";
  static final String[] NAMES = {"즐겨찾기와 셔플", "10초 뒤로와 앞으로"};

  static ImmutableList<CommandButton> buttons(Context c, Player p) {
    if (c.getSharedPreferences("settings", 0).getInt(PREF, 0) == 1)
      return ImmutableList.of(key(c, CommandButton.ICON_SKIP_BACK_10, BACK, "10초 뒤로"),
          key(c, CommandButton.ICON_SKIP_FORWARD_10, AHEAD, "10초 앞으로"));
    MediaItem item = p.getCurrentMediaItem();
    Library.Track t = item == null ? null : Library.catalog(c).find(item.mediaId);
    boolean liked = t != null && t.favorite;
    return ImmutableList.of(
        key(c, liked ? CommandButton.ICON_HEART_FILLED : CommandButton.ICON_HEART_UNFILLED, FAVORITE, liked ? "즐겨찾기 해제" : "즐겨찾기"),
        key(c, p.getShuffleModeEnabled() ? CommandButton.ICON_SHUFFLE_ON : CommandButton.ICON_SHUFFLE_OFF, SHUFFLE,
            p.getShuffleModeEnabled() ? "셔플 끄기" : "셔플 켜기"));
  }

  private static CommandButton key(Context c, int icon, SessionCommand command, String name) {
    return new CommandButton.Builder(icon).setSessionCommand(command).setDisplayName(AppLanguage.text(c, name))
        .setSlots(command == FAVORITE || command == BACK ? CommandButton.SLOT_BACK_SECONDARY : CommandButton.SLOT_FORWARD_SECONDARY,
            CommandButton.SLOT_OVERFLOW).build();
  }

  /** @return false when the command is not one of ours */
  static boolean run(PlaybackService service, SessionCommand command) {
    Player p = service.player;
    if (command.equals(SHUFFLE)) p.setShuffleModeEnabled(!p.getShuffleModeEnabled());
    else if (command.equals(BACK)) p.seekTo(Math.max(0, p.getCurrentPosition() - 10_000));
    else if (command.equals(AHEAD)) {
      long end = p.getDuration();
      p.seekTo(end == C.TIME_UNSET ? p.getCurrentPosition() + 10_000 : Math.min(end, p.getCurrentPosition() + 10_000));
    } else if (command.equals(FAVORITE)) {
      MediaItem item = p.getCurrentMediaItem();
      LibraryStore store = LibraryStore.get(service);
      Library lib = store.editing();
      Library.Track t = item == null ? null : lib.own(item.mediaId);
      if (t == null) return true;
      t.favorite = !t.favorite;
      lib.save(t);
      service.keys();
      MainActivity a = LyricJob.screen == null ? null : LyricJob.screen.get();
      if (a != null && !a.destroyed && a.visibleScreen) a.render();
    } else return false;
    return true;
  }
}
