package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.media.MediaExtractor;
import android.net.Uri;
import android.os.Bundle;
import androidx.media3.common.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.json.*;

public final class MediaRegression extends Instrumentation {
  int count;
  String step;

  @Override
  public void onCreate(Bundle args) {
    super.onCreate(args);
    start();
  }

  void check(boolean ok, String label) {
    if (!ok) throw new AssertionError(label);
    count++;
  }

  void waitFor(String label, BooleanSupplier test) throws Exception {
    step = label;
    AtomicBoolean pass = new AtomicBoolean();
    for (int n = 0; n < 120; n++) {
      runOnMainSync(() -> pass.set(test.getAsBoolean()));
      if (pass.get()) {
        count++;
        return;
      }
      Thread.sleep(80);
    }
    throw new AssertionError(label);
  }

  static byte[] packet(Context c, Uri u, long from) throws Exception {
    MediaExtractor x = new MediaExtractor();
    try {
      AudioExport.select(c, u, x);
      if (from > 0) x.seekTo(from, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      while (x.getSampleTime() < from && x.advance()) {}
      ByteBuffer b = ByteBuffer.allocate(65536);
      int n = x.readSampleData(b, 0);
      byte[] bytes = new byte[n];
      b.get(bytes);
      return bytes;
    } finally {
      x.release();
    }
  }

  static double tone(ToneProcessor processor, double hz) throws Exception {
    processor.configure(
        new androidx.media3.common.audio.AudioProcessor.AudioFormat(
            48000, 2, C.ENCODING_PCM_16BIT));
    processor.flush();
    ByteBuffer b = ByteBuffer.allocateDirect(4800 * 4).order(ByteOrder.nativeOrder());
    for (int i = 0; i < 4800; i++) {
      short sample = (short) (Math.sin(2 * Math.PI * hz * i / 48000) * 3000);
      b.putShort(sample).putShort(sample);
    }
    b.flip();
    processor.queueInput(b);
    ByteBuffer out = processor.getOutput();
    double e = 0;
    while (out.hasRemaining()) {
      int x = out.getShort();
      e += x * x;
    }
    return Math.sqrt(e / 9600);
  }

  @Override
  public void onStart() {
    Bundle report = new Bundle();
    StringBuilder results = new StringBuilder();
    try {
      Context c = getTargetContext();
      c.getSharedPreferences("settings", 0).edit().putBoolean("spotlightGuideSeen", true).commit();
      step = "fixture";
      File source = new File(c.getCacheDir(), "QA16.mp4");
      try (InputStream in = getContext().getAssets().open("check16.mp4");
          FileOutputStream out = new FileOutputStream(source)) {
        out.write(Library.readBytes(in, 1000000));
      }
      Uri uri = Uri.fromFile(source);
      Library.Track original = Library.empty(c).add(uri);
      check(original.video && original.duration >= 11900, "recognize video");
      check(MediaPanel.frame(c, original).length > 500, "video thumbnail");
      original.searchText();
      ArrayList<Library.Track> clips =
          Chapters.parse(original, "00:00 Test - A\n[00:04.000] Test - B\n0:00:08 Test - C");
      Library.Track clip = clips.get(1);
      check(
          clips.size() == 3
              && clip.startMs == 4000
              && clip.endMs == 8000
              && clip.duration == 4000
              && clip.title.equals("B"),
          "chapters");
      check(!clip.searchText().equals(original.searchText()), "independent chapter search");
      check(clip.same(Library.checked(clip.json())), "round trip");
      for (String bad :
          new String[] {"00:99 X", "00:01 A\n00:01 B", "00:15 A", "02:00", "00:03 A\n00:01 B"}) {
        try {
          Chapters.parse(original, bad);
          throw new AssertionError(bad);
        } catch (IllegalArgumentException expected) {
          count++;
        }
      }
      List<Library.Track> all = new ArrayList<>(clips);
      all.add(original);
      MusicFiles.Plan plan =
          new MusicFiles.Plan(all, new HashSet<>(Arrays.asList(original.id, clip.id)));
      check(plan.targets.isEmpty(), "shared file protected");
      String cover =
          MediaPanel.coverUrl(
              new JSONArray(
                  "[{\"trackName\":\"wrong\",\"artistName\":\"Test\",\"artworkUrl100\":\"https://example.org/wrong\"},{\"trackName\":\"B\",\"artistName\":\"Test\",\"artworkUrl100\":\"https://example.org/100x100bb\"}]"),
              clip);
      check(cover.endsWith("600x600bb"), "artwork matching");
      AtomicBoolean stop = new AtomicBoolean();
      for (AudioExport.Mode mode : AudioExport.Mode.values()) {
        step = "encode " + mode;
        File output =
            new File(c.getCacheDir(), "QA16-" + mode + "." + AudioExport.extension(c, uri, mode));
        AudioExport.export(c, uri, 4000, 8000, mode, output, stop, p -> {});
        Library.Track converted = Library.empty(c).add(Uri.fromFile(output));
        check(
            !converted.video && Math.abs(converted.duration - 4000) < 200,
            mode + " duration " + converted.duration);
        if (mode == AudioExport.Mode.ORIGINAL)
          check(
              Arrays.equals(packet(c, uri, 4000000), packet(c, Uri.fromFile(output), 0)),
              "compressed copy");
        Signal signal = new Signal();
        AudioExport.decode(c, Uri.fromFile(output), 0, converted.duration, signal, stop, p -> {});
        Quality quality = new Quality();
        AudioExport.decode(c, Uri.fromFile(output), 0, converted.duration, quality, stop, p -> {});
        check(
            quality.frames == signal.frames
                && Math.abs(quality.signal.loudness - signal.loudness) < 0.01
                && quality.hot == 0
                && quality.rms() < -10
                && quality.rms() > -36,
            "quality report " + mode);
        check(
            signal.loudness > -30 && signal.loudness < -16, mode + " loudness " + signal.loudness);
        results.append(mode + " " + converted.duration + "ms " + signal.loudness + " LUFS\n");
      }
      File remux = new File(c.getCacheDir(), "QA-mixed.mp4");
      Replacement.render(c, original, original, 500, remux, stop, p -> {});
      Library.Track resultMovie = Library.empty(c).add(Uri.fromFile(remux));
      check(
          resultMovie.video && Math.abs(resultMovie.duration - original.duration) < 300,
          "replacement duration");
      File full = new File(c.getCacheDir(), "QA16-full.m4a");
      AudioExport.export(
          c, uri, 0, original.duration, AudioExport.Mode.ORIGINAL, full, stop, p -> {});
      check(
          Math.abs(Library.empty(c).add(Uri.fromFile(full)).duration - original.duration) < 100,
          "full copy with negative priming timestamp");
      try {
        AudioExport.export(
            c,
            uri,
            0,
            8000,
            AudioExport.Mode.AAC,
            new File(c.getCacheDir(), "QA16-stop.m4a"),
            stop,
            p -> stop.set(true));
        throw new AssertionError("cancel");
      } catch (InterruptedIOException expected) {
        count++;
      }
      step = "analysis";
      stop.set(false);
      Signal.analyze(c, clip, stop, p -> {});
      SharedPreferences s = c.getSharedPreferences("settings", 0);
      s.edit().putBoolean("normalize", true).putInt("targetLufs", -18).apply();
      check(Signal.gain(c, clip) > 0 && Signal.gain(c, clip) < 10, "gain");
      ToneProcessor dsp = new ToneProcessor();
      ToneProcessor.Profile eq = new ToneProcessor.Profile();
      eq.db[5] = 6;
      check(new ToneProcessor.Profile(eq.save()).db[5] == 6, "eq round trip");
      double flat = tone(dsp, 1000);
      dsp.next = new ToneProcessor.Settings(new ToneProcessor.Profile(), Signal.gain(c, clip));
      double level = tone(dsp, 1000);
      check(Math.abs(20 * Math.log10(level / flat) - Signal.gain(c, clip)) < 0.05, "gain in PCM");
      dsp.next = new ToneProcessor.Settings(eq, 0);
      check(
          tone(dsp, 1000) > flat * 1.9 && tone(dsp, 100) < flat * 1.1, "frequency selective audio");
      s.edit()
          .putString("tone.default", eq.save())
          .putString("tone.test", new ToneProcessor.Profile().save())
          .apply();
      check(
          ToneProcessor.profile(s, "test").db[5] == 0
              && ToneProcessor.profile(s, "other").db[5] == 6,
          "device fallback");
      Signal tempo = new Signal();
      tempo.open(48000, 1);
      ByteBuffer beats = ByteBuffer.allocate(48000 * 8 * 2).order(ByteOrder.nativeOrder());
      for (int i = 0; i < 8 * 48000; i++) beats.putShort((short) (i % 24000 < 960 ? 12000 : 0));
      beats.flip();
      tempo.samples(beats);
      tempo.finish();
      check(tempo.bpm == 120, "tempo " + tempo.bpm);
      step = "mixes";
      long now = System.currentTimeMillis();
      Listening.io.submit(() -> Listening.write(c, clip.id, 2, 1, 1, 6789, now, true)).get();
      Listening.Report stats = Listening.io.submit(() -> Listening.read(c, all, now)).get();
      check(stats.get(clip.id).drive == 2 && stats.get(clip.id).ms == 6789, "history");
      for (int i : new int[] {0, 1, 3, 4, 5, 6, 7, 8})
        check(!stats.mix(all, i, clips.get(0), now).isEmpty(), "mix " + i);
      stats.get(clip.id).last = now - 16L * 86400000;
      check(stats.mix(all, 2, null, now).contains(clip), "rediscovery");
      step = "service";
      s.edit()
          .putBoolean("advancedEq", false)
          .putBoolean("skipSilence", false)
          .putBoolean("limitGain", true)
          .commit();
      MainActivity a =
          (MainActivity)
              startActivitySync(
                  new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      waitFor(
          "controller",
          () -> a.player != null && a.library != null && PlaybackService.active() != null);
      AtomicBoolean stored = new AtomicBoolean();
      runOnMainSync(
          () -> {
            a.player.setVolume(0);
            a.player.setRepeatMode(Player.REPEAT_MODE_OFF);
            a.player.setShuffleModeEnabled(false);
            HashSet<String> fixture = new HashSet<>();
            for (Library.Track track : a.library.tracks)
              if (track.uri.equals(uri.toString())) fixture.add(track.id);
            a.library
                .playlists
                .entrySet()
                .removeIf(
                    e ->
                        e.getKey().equals(original.title)
                            && !e.getValue().isEmpty()
                            && fixture.containsAll(e.getValue()));
            for (ArrayList<String> ids : a.library.playlists.values())
              ids.removeIf(fixture::contains);
            a.library.tracks.removeIf(t -> fixture.contains(t.id));
            a.library.reindex();
            for (Library.Track t : all) a.library.append(t);
            a.library.save(null, stored::set);
          });
      waitFor("stored", stored::get);
      if (android.os.Build.VERSION.SDK_INT >= 29) {
        ContentValues cv = new ContentValues();
        cv.put(
            android.provider.MediaStore.MediaColumns.DISPLAY_NAME,
            "QA16-" + UUID.randomUUID() + ".m4a");
        cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "audio/mp4");
        cv.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);
        Uri destination =
            c.getContentResolver()
                .insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv);
        check(destination != null, "new pending document");
        try {
          File staging = File.createTempFile("audio-", ".m4a", c.getCacheDir());
          java.nio.file.Files.copy(
              full.toPath(), staging.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
          c.getSharedPreferences("pending_audio", 0)
              .edit()
              .putString("file", staging.getName())
              .putString("source", original.id)
              .putBoolean("full", true)
              .commit();
          runOnMainSync(() -> a.media.result(destination));
          waitFor("export added", () -> a.library.byDocument(destination.toString()) != null);
          waitFor(
              "export stored",
              () ->
                  Library.catalog(a).byDocument(destination.toString()) != null
                      && !staging.exists());
          check(
              Arrays.equals(packet(c, Uri.fromFile(full), 0), packet(c, destination, 0)),
              "saved document packet");
          stored.set(false);
          runOnMainSync(
              () -> {
                for (SheetDialog d : new ArrayList<>(SheetDialog.open)) d.dismiss();
                a.library.tracks.removeIf(t -> t.uri.equals(destination.toString()));
                a.library.reindex();
                a.library.save(null, stored::set);
              });
          waitFor("export fixture removed", stored::get);
        } finally {
          c.getContentResolver().delete(destination, null, null);
        }
      }
      runOnMainSync(
          () -> {
            a.play(clips, 1);
            a.now = true;
            a.render();
          });
      waitFor(
          "service clip",
          () ->
              a.player.isPlaying()
                  && a.current() == clip
                  && Math.abs(a.player.getDuration() - 4000) < 100);
      PlaybackService service = PlaybackService.active();
      runOnMainSync(
          () -> {
            a.media.match(new ArrayList<>(Collections.singletonList(clip)), false, true);
          });
      waitFor("offline video artwork", () -> !clip.art.isEmpty() && new File(clip.art).isFile());
      waitFor("art stored", () -> Library.catalog(a).find(clip.id).art.equals(clip.art));
      runOnMainSync(
          () -> {
            service.player.pause();
            service.player.seekTo(1, 600);
            s.edit().putBoolean("skipSilence", true).putBoolean("advancedEq", true).apply();
          });
      waitFor(
          "silence and EQ",
          () ->
              service.player.getSkipSilenceEnabled() && service.tools.tone.next.profile.db[5] == 6);
      waitFor(
          "seek settled",
          () ->
              !a.player.isPlaying()
                  && a.current() == clip
                  && Math.abs(a.player.getCurrentPosition() - 600) < 100);
      runOnMainSync(() -> a.media.toggle());
      waitFor("video attached", () -> service.surface != null && a.player.getVideoSize().width > 0);
      runOnMainSync(
          () -> {
            check(Math.abs(a.player.getCurrentPosition() - 600) < 200, "position");
            a.studio.put("alt." + clip.id, "cool-player-welcome");
            a.media.lab.attach();
          });
      waitFor(
          "alternate ready muted",
          () ->
              a.media.lab.second != null
                  && a.media.lab.second.getPlaybackState() == Player.STATE_READY
                  && a.media.lab.second.getVolume() == 0);
      runOnMainSync(
          () -> {
            a.studio.put("alt." + clip.id, "");
            a.vehicleChanged(true);
          });
      waitFor(
          "car video disabled",
          () ->
              !a.media.video
                  && service.surface == null
                  && a.media.lab.second == null
                  && !service
                      .player
                      .getTrackSelectionParameters()
                      .disabledTrackTypes
                      .contains(C.TRACK_TYPE_AUDIO)
                  && service
                      .player
                      .getTrackSelectionParameters()
                      .disabledTrackTypes
                      .contains(C.TRACK_TYPE_VIDEO));
      runOnMainSync(
          () -> {
            a.vehicleChanged(false);
            service.player.seekTo(400);
            service.tools.markA();
            service.player.seekTo(1400);
            check(service.tools.markB(), "loop B");
            service.player.play();
          });
      Thread.sleep(2350);
      runOnMainSync(
          () -> {
            long pos = service.player.getCurrentPosition();
            check(pos >= 250 && pos < 1500, "loop pos " + pos);
            service.tools.clearLoop();
            service.player.seekToNextMediaItem();
          });
      waitFor("next chapter", () -> a.current() == clips.get(2));
      runOnMainSync(
          () -> {
            a.player.pause();
            a.media.commit(
                original,
                Chapters.parse(original, "00:00 Test - A\n00:04 Test - B\n00:08 Test - C"));
          });
      waitFor(
          "deduplicate clips",
          () ->
              a.library.playlists.containsKey(original.title)
                  && a.library.playlists.get(original.title).get(1).equals(clip.id));
      runOnMainSync(
          () -> {
            a.player.pause();
            a.now = false;
            a.tab = "목록";
            a.render();
            a.audioPanel.equalizer();
            a.media.range(clip);
            a.media.split(original, "");
            a.audioPanel.normalize();
            for (SheetDialog d : new ArrayList<>(SheetDialog.open)) d.dismiss();
            s.edit()
                .putBoolean("skipSilence", false)
                .putBoolean("normalize", false)
                .putBoolean("advancedEq", false)
                .remove("tone.default")
                .remove("tone.test")
                .apply();
            a.finish();
          });
      results.append("PASS " + count + " checks\n");
      report.putString("stream", results.toString());
      finish(-1, report);
    } catch (Throwable e) {
      report.putString(
          "stream",
          results
              + "FAIL "
              + step
              + " after "
              + count
              + "\n"
              + android.util.Log.getStackTraceString(e));
      finish(0, report);
    }
  }
}
