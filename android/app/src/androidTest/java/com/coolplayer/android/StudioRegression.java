package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import androidx.media3.common.Player;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

public final class StudioRegression extends Instrumentation {
  int assertions;
  MainActivity a;

  public void onCreate(Bundle b) {
    super.onCreate(b);
    start();
  }

  void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
    assertions++;
  }

  void waitUntil(String name, BooleanSupplier cond) throws Exception {
    AtomicBoolean ok = new AtomicBoolean();
    for (int i = 0; i < 120; i++) {
      runOnMainSync(() -> ok.set(cond.getAsBoolean()));
      if (ok.get()) {
        assertions++;
        return;
      }
      Thread.sleep(100);
    }
    throw new AssertionError(name);
  }

  void close() {
    for (SheetDialog d : new ArrayList<>(SheetDialog.open)) d.dismiss();
  }

  void dialog(Runnable render) throws Exception {
    runOnMainSync(
        () -> {
          close();
          render.run();
        });
    waitForIdleSync();
    runOnMainSync(
        () -> {
          check(SheetDialog.open.size() == 1, "window");
          SheetDialog d = SheetDialog.open.iterator().next();
          check(d.getWindow().getDecorView().getHeight() > 0, "height");
          close();
        });
  }

  public void onStart() {
    Bundle result = new Bundle();
    try {
      a =
          (MainActivity)
              startActivitySync(
                  new Intent(getTargetContext(), MainActivity.class)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      waitUntil("connected", () -> a.player != null && a.library != null);
      Studio s = a.studio;
      Library.Track first = a.library.find("cool-player-welcome"),
          second = a.library.find("cool-player-experience-morning-blue");
      runOnMainSync(
          () -> {
            a.player.setVolume(0);
            a.player.setRepeatMode(Player.REPEAT_MODE_OFF);
            a.player.setShuffleModeEnabled(false);
            s.put("private", "1");
            a.play(Arrays.asList(first, second), 0);
          });
      waitUntil("playing", () -> a.player.isPlaying() && a.current() == first);
      runOnMainSync(
          () -> {
            PlaybackService srv = PlaybackService.active();
            try {
              s.put("watch", "");
              check(
                  WatchCommands.run(a, srv, "next").has("status")
                      && srv.player.getCurrentMediaItemIndex() == 0,
                  "watch disabled");
              s.put("watch", "1");
              check(
                  WatchCommands.run(a, srv, "status").getString("title").equals("Cool Player"),
                  "private title");
              check(WatchCommands.run(a, srv, "unrecognized").has("status"), "unknown command");
              WatchCommands.run(a, srv, "toggle");
              check(!srv.player.getPlayWhenReady(), "remote pause");
              WatchCommands.run(a, srv, "toggle");
              check(srv.player.getPlayWhenReady(), "remote play");
            } catch (Exception e) {
              throw new AssertionError(e);
            } finally {
              s.put("watch", "");
            }
          });
      dialog(s::home);
      dialog(() -> s.track(first));
      dialog(s::appearance);
      dialog(() -> new Discovery(s).show());
      dialog(() -> new Practice(s).show(first));
      dialog(() -> s.rehearsal.show(first));
      dialog(() -> new SoundLab(s).show());
      dialog(() -> new SoundLab(s).meter());
      dialog(() -> new Social(s).show());
      dialog(() -> new RemoteMusic(s).show());
      dialog(() -> s.preview("QA", a.library.tracks));
      dialog(() -> s.select(a.library.tracks));
      dialog(() -> s.reorder("Test", new ArrayList<>(a.library.tracks)));
      dialog(
          () ->
              StudioResult.open(
                  s,
                  first,
                  "{\"schema\":\"coolplayer.studio.1\",\"title\":\"test\",\"durationMs\":999}"));
      runOnMainSync(
          () -> {
            check(PlaybackService.active().tools.history.started < 0, "statistics paused");
            check(new Practice(s).range(first, 500, 1450, 2, 5), "range");
          });
      waitUntil(
          "limited repeat", () -> !a.player.isPlaying() && PlaybackService.active().tools.b < 0);
      runOnMainSync(
          () -> {
            check(Math.abs(a.player.getPlaybackParameters().speed - 1) < .01, "speed restored");
            s.put("overlap", "2");
            a.player.seekTo(Math.max(0, a.player.getDuration() - 2600));
            a.player.play();
          });
      waitUntil("secondary active", () -> PlaybackService.active().tools.overlap.incoming != null);
      waitUntil(
          "handoff",
          () ->
              a.current() == second
                  && a.player.isPlaying()
                  && PlaybackService.active().tools.overlap.incoming == null);
      runOnMainSync(
          () -> {
            check(a.player.getVolume() == 0, "mute preserved");
            a.player.pause();
            s.put("overlap", "");
            s.put("private", "");
            a.finish();
          });
      result.putString("stream", "PASS " + assertions + " studio checks\n");
      finish(-1, result);
    } catch (Throwable e) {
      if (a != null)
        runOnMainSync(
            () -> {
              a.studio.put("overlap", "");
              a.studio.put("private", "");
              if (a.player != null) a.player.pause();
              close();
              a.finish();
            });
      result.putString("stream", "FAIL " + assertions + " " + Log.getStackTraceString(e));
      finish(0, result);
    }
  }
}
