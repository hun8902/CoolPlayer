package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.os.Bundle;
import androidx.media3.common.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

public final class PlayerRegression extends Instrumentation {
  int count;

  void check(boolean ok, String msg) {
    if (!ok) throw new AssertionError(msg);
    count++;
  }

  @Override
  public void onCreate(Bundle args) {
    super.onCreate(args);
    start();
  }

  void await(BooleanSupplier b, String what) throws Exception {
    AtomicBoolean flag = new AtomicBoolean();
    for (int n = 0; n < 150; n++) {
      runOnMainSync(() -> flag.set(b.getAsBoolean()));
      if (flag.get()) {
        count++;
        return;
      }
      Thread.sleep(100);
    }
    throw new AssertionError(what);
  }

  @Override
  public void onStart() {
    Bundle report = new Bundle();
    try {
      MainActivity a =
          (MainActivity)
              startActivitySync(
                  new Intent(getTargetContext(), MainActivity.class)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      await(() -> a.library != null && a.player != null, "controller");
      runOnMainSync(
          () -> {
            a.player.setVolume(0);
            a.player.setRepeatMode(Player.REPEAT_MODE_OFF);
            a.player.setShuffleModeEnabled(false);
            // Keep the second demo last even when other tests added videos or chapters.
            a.play(
                java.util.Arrays.asList(
                    a.library.find("cool-player-welcome"),
                    a.library.find("cool-player-experience-morning-blue")),
                0);
            a.now = true;
            a.fullLyrics = true;
            a.render();
          });
      await(() -> a.player.isPlaying(), "playing");
      runOnMainSync(
          () -> {
            a.artworkTrackId = a.current().id;
            a.lyricTrackId = a.current().id;
            a.exportTrackId = a.current().id;
            Bundle b = new Bundle();
            callActivityOnSaveInstanceState(a, b);
            check(
                b.getString("exportTrackId").equals(a.current().id)
                    && b.getString("artworkTrackId").equals(a.current().id)
                    && b.getString("lyricTrackId").equals(a.current().id),
                "pending picker identity");
            check(a.timeline != null && a.lyricsPanel != null, "full lyrics");
            a.player.seekToNextMediaItem();
          });
      await(
          () ->
              a.current() != null
                  && a.current().id.equals("cool-player-experience-morning-blue")
                  && a.player.getDuration() > 1000
                  && a.player.isPlaying(),
          "next");
      runOnMainSync(() -> a.player.seekTo(a.player.getDuration() - 240));
      await(() -> a.player.getPlaybackState() == Player.STATE_ENDED, "track ended");
      runOnMainSync(a::toggle);
      await(
          () -> a.player.isPlaying() && a.player.getCurrentPosition() < 5000, "single tap restart");
      runOnMainSync(
          () -> {
            a.toggle();
            a.fullLyrics = false;
            a.render();
            a.now = false;
            a.render();
            check(a.mini != null, "mini controls");
            a.player.clearMediaItems();
            a.toggle();
          });
      await(
          () -> a.player.isPlaying() && a.player.getMediaItemCount() == a.library.tracks.size(),
          "empty queue restart");
      runOnMainSync(
          () -> {
            a.player.pause();
            a.finish();
          });
      report.putString(
          "stream",
          "PASS "
              + count
              + " checks; activity, picker, full lyrics, next, actual end/restart, empty queue\n");
      finish(-1, report);
    } catch (Throwable e) {
      report.putString(
          "stream", "FAIL after " + count + ": " + android.util.Log.getStackTraceString(e));
      finish(0, report);
    }
  }
}
