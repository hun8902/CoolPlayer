package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** The vault without a finger on the sensor: files, passwords, playback and removal of originals. */
public final class VaultRegression extends Instrumentation {
  int count;

  void check(boolean ok, String name) {
    if (!ok) throw new AssertionError(name);
    count++;
  }

  @Override public void onCreate(Bundle b) {
    super.onCreate(b);
    start();
  }

  @Override public void onStart() {
    Bundle b = new Bundle();
    Context c = getTargetContext();
    boolean ok = false;
    MainActivity a = null;
    File home = new File(c.getCacheDir(), "vault-regression"), original = null;
    String id = "vault-regression-" + UUID.randomUUID();
    try {
      home.mkdirs();
      VaultChecks.run(this::check, home);

      byte[] key = VaultChecks.song(5, 32), music = NetworkRegression.asset(c, "amazing-grace.mp3");
      File song = new File(home, UUID.randomUUID() + ".cpv");
      Vault.write(song, song.getName(), "Grace.mp3", key, new ByteArrayInputStream(music), () -> false);
      try {
        Vault.write(new File(home, "stopped.cpv"), "stopped.cpv", "x", key, new ByteArrayInputStream(music), () -> true);
        check(false, "a cancelled copy stops");
      } catch (InterruptedIOException expected) {
        check(true, "a cancelled copy stops");
      }
      MediaPlayer player = new MediaPlayer();
      try {
        player.setDataSource(new Vault.Source(song, key));
        player.setVolume(0, 0);
        player.prepare();
        int length = player.getDuration();
        CountDownLatch moved = new CountDownLatch(1);
        player.setOnSeekCompleteListener(p -> moved.countDown());
        player.start();
        player.seekTo(length / 2);
        check(moved.await(8, TimeUnit.SECONDS), "seek inside an encrypted song");
        Thread.sleep(700);
        check(player.isPlaying() && player.getCurrentPosition() >= length / 2 - 1000, "encrypted song plays from there");
      } finally {
        player.release();
      }

      a = (MainActivity) startActivitySync(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      MainActivity host = a;
      for (int i = 0; i < 150 && host.library == null; i++) Thread.sleep(100);
      check(host.library != null, "library ready");
      original = new File(RemoteSaver.root(c), "regression/original.mp3");
      original.getParentFile().mkdirs();
      try (OutputStream out = new FileOutputStream(original)) {
        out.write(music);
      }
      Uri uri = Uri.fromFile(original);
      runOnMainSync(() -> {
        Library.Track t = new Library.Track();
        t.id = id;
        t.uri = uri.toString();
        t.title = t.artist = t.album = "Vault regression";
        t.duration = 1000;
        host.library.append(t);
        host.library.save();
        VaultOriginals.remove(host, Collections.singletonList(uri));
      });
      AtomicBoolean gone = new AtomicBoolean();
      for (int i = 0; i < 100 && !gone.get(); i++) {
        Thread.sleep(100);
        runOnMainSync(() -> gone.set(host.library.own(id) == null));
      }
      check(gone.get() && !original.exists(), "original leaves the phone and the library");

      runOnMainSync(() -> {
        Vault locked = new Vault(host);
        locked.leave();
        check(locked.locked, "a vault that was never opened locks at once");
      });
      b.putString("stream", "PASS " + count + " vault checks\n");
      ok = true;
    } catch (Throwable e) {
      b.putString("stream", "FAIL after " + count + " " + android.util.Log.getStackTraceString(e));
    }
    try {
      if (original != null) VaultChecks.clear(original.getParentFile());
      VaultChecks.clear(home);
      if (a != null) {
        MainActivity host = a;
        runOnMainSync(() -> {
          for (SheetDialog d : new ArrayList<>(SheetDialog.open)) d.dismiss();
          if (host.library != null && host.library.tracks.removeIf(t -> t.id.equals(id))) host.library.save();
        });
      }
    } catch (Throwable e) {
      b.putString("stream", b.getString("stream") + "\nCleanup failed: " + e);
      ok = false;
    }
    finish(ok ? -1 : 0, b);
  }
}
