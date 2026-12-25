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
      runOnMainSync(s::home);
      waitUntil("tools page laid out", () -> a.pages.inTools && a.body.getHeight() > 0);
      runOnMainSync(() -> {
        check(SheetDialog.open.isEmpty(), "tools uses the activity instead of a dialog");
        check(a.mini != null && a.player.isPlaying(), "tools keeps playback running");
        a.navigateBack();
        check(!a.pages.active() && a.current() == first, "back to library with same track");
      });
      dialog(() -> SongFinder.show(s, ""));
      Library.Track qaSong = first.copy();
      qaSong.genre = "Ballad";
      qaSong.year = "2009";
      qaSong.lyrics = "abc";
      qaSong.tags = "비 오는 날";
      qaSong.duration = 120000;
      Listening.Report data = new Listening.Report();
      Listening.Row row = data.get(qaSong.id);
      MusicQuery filter = new MusicQuery("2000년대 발라드 중 가사가 있는 곡만", 0);
      check(filter.matches(qaSong, row), "match ballad decade");
      qaSong.year = "2010";
      check(!filter.matches(qaSong, row), "end of decade");
      row.bpm = 85;
      MusicQuery rain = new MusicQuery("비 오는 날 조용한 곡 중 최근 한 달 동안 듣지 않은 곡", 40L * 86400000);
      check(rain.matches(qaSong, row), "calm with rain tag");
      row.last = 30L * 86400000;
      check(!rain.matches(qaSong, row), "recent track");
      MusicQuery car = new MusicQuery("운전하면서 자주 들었던 신나는 노래로 두 시간짜리 목록 만들어 줘", 0);
      check(!car.matches(qaSong, row), "no driving");
      row.drive = 2;
      row.bpm = 120;
      check(car.matches(qaSong, row) && car.limit == 7200000L, "driving tempo limit");
      Library.Track other = second.copy();
      other.duration = 180000;
      other.genre = "Rock";
      List<Library.Track> mix = new ArrayList<>(Arrays.asList(qaSong, other));
      check(
          new MusicQuery("3분짜리 목록", 0).select(mix, data) == 120000
              && mix.size() == 1
              && mix.get(0) == qaSong,
          "time budget");
      String[][] decades = {{"90년대", "1995"}, {"00년대 노래", "2003"}, {"1980년대", "1988"}, {"2010년대", "2010"}};
      for (String[] d : decades) {
        Library.Track old = qaSong.copy();
        old.year = d[1];
        check(new MusicQuery(d[0], 0).matches(old, row), "decade " + d[0]);
        old.year = "1971";
        check(!new MusicQuery(d[0], 0).matches(old, row), "other decade " + d[0]);
      }
      check(new MusicQuery("\"비 오는 날\"", 0).matches(qaSong, row), "quoted tag");
      Quality quality = new Quality();
      quality.open(48000, 2);
      java.nio.ByteBuffer pcm =
          java.nio.ByteBuffer.allocate(48000 * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
      for (int j = 0; j < 48000; j++) {
        int x = j < 48 || j >= 47952 ? 0 : j == 48 ? 32767 : j % 2 == 0 ? 16384 : -16384;
        pcm.putShort((short) x).putShort((short) -x);
      }
      pcm.flip();
      quality.samples(pcm);
      quality.finish();
      check(quality.frames == 48000 && quality.firstHot == 48 && quality.hot == 1, "hot frames");
      check(Math.abs(quality.rms() + 6.03) < .02 && quality.correlation() < -.999, "rms and phase");
      check(
          quality.report().contains("0.001 / 0.001") && quality.report().contains("모노"),
          "silence boundaries");
      Quality silent = new Quality();
      silent.open(44100, 1);
      silent.samples(java.nio.ByteBuffer.allocate(1024));
      silent.finish();
      check(!silent.report().contains("NaN") && silent.report().contains("전체 구간"), "mono silence");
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
      runOnMainSync(() -> {
        close();
        s.select(a.library.tracks);
        check(a.selection.active && SheetDialog.open.isEmpty(), "songs are picked in the list itself");
        a.selection.end();
      });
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
