package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import androidx.media3.common.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Music servers, against a server inside the test. Real NAS devices are not covered. */
public final class NetworkRegression extends Instrumentation {
  int count;

  void check(boolean ok, String name) {
    if (!ok) throw new AssertionError(name);
    count++;
  }

  @Override public void onCreate(Bundle b) {
    super.onCreate(b);
    start();
  }

  void waitUntil(String name, int seconds, BooleanSupplier cond) throws Exception {
    AtomicBoolean ok = new AtomicBoolean();
    for (int i = 0; i < seconds * 10; i++) {
      runOnMainSync(() -> ok.set(cond.getAsBoolean()));
      if (ok.get()) {
        count++;
        return;
      }
      Thread.sleep(100);
    }
    throw new AssertionError(name);
  }

  @Override public void onStart() {
    Bundle b = new Bundle();
    Context c = getTargetContext();
    boolean ok = false;
    MainActivity a = null;
    List<RemoteLogins.Login> made = new ArrayList<>();
    Set<String> added = new HashSet<>();
    File scratch = new File(c.getCacheDir(), "network-check");
    try {
      NetworkChecks.Check check = this::check;
      NetworkChecks.addresses(check);
      NetworkChecks.names(check, scratch);
      NetworkChecks.lists(check);
      NetworkChecks.smb(check);
      UsbChecks.run(check);
      NetworkChecks.Door door = (r, u, p) -> new RemoteWeb(r, u, p, null, null);
      NetworkChecks.unreachable(check, door);
      try (TestServer server = TestServer.plain()) {
        NetworkChecks.transfers(check, server, "http", door);
      }

      a = (MainActivity) startActivitySync(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      MainActivity host = a;
      waitUntil("connected", 15, () -> host.player != null && host.library != null);
      try (TestServer server = TestServer.plain()) {
        byte[] first = asset(c, "amazing-grace.mp3"), second = asset(c, "morning-blue.mp3");
        server.files.put("/dav/Album/01%20First.mp3", first);
        server.files.put("/dav/Album/02%20Second.mp3", second);
        server.files.put("/dav/Album/01%20First.lrc", "[00:01.00]line".getBytes(StandardCharsets.UTF_8));

        RemoteLogins.Login l = new RemoteLogins.Login(RemoteLogins.fresh());
        l.name = "Regression";
        l.address = "http://127.0.0.1:" + server.port() + "/dav/";
        l.user = "listener";
        made.add(l);
        check(problem(() -> RemoteLogins.make(l, "correct horse")) == RemoteFiles.Problem.PLAIN, "plain HTTP needs the warning first");
        l.plain = true;
        check(RemoteLogins.save(c, l, "correct horse"), "login saved");
        String stored = new String(Files.readAllBytes(new File(c.getNoBackupFilesDir(), "servers.json").toPath()), StandardCharsets.UTF_8);
        check(stored.contains(l.id) && !stored.contains("correct horse") && !l.toString().contains("horse"), "password is not readable on the phone");
        check(!l.sealed.isEmpty() && !RemoteLogins.needsPassword(l), "password kept encrypted");
        RemoteLogins.remove(c, l);
        check(RemoteLogins.find(c, l.id) == null, "login removed");
        RemoteLogins.restore(c, l);
        check(RemoteLogins.find(c, l.id) == l && !RemoteLogins.needsPassword(l), "undo keeps the password");

        RemoteLogins.Login ask = new RemoteLogins.Login(RemoteLogins.fresh());
        ask.name = "Regression asks";
        ask.address = l.address;
        ask.user = "listener";
        ask.ask = ask.plain = true;
        made.add(ask);
        check(RemoteLogins.save(c, ask, null) && ask.sealed.isEmpty() && RemoteLogins.needsPassword(ask), "asks each time");
        check(problem(() -> RemoteLogins.open(c, ask)) == RemoteFiles.Problem.PASSWORD, "no connection without a password");
        RemoteLogins.enter(ask, "wrong");
        check(problem(() -> RemoteLogins.open(c, ask).list(ask.root())) == RemoteFiles.Problem.LOGIN, "wrong password is named");
        RemoteLogins.enter(ask, "correct horse");
        check(RemoteLogins.open(c, ask).list(ask.root()).size() == 1 && ask.sealed.isEmpty(), "typed password works and is not kept");

        List<RemoteFiles.Entry> songs = RemoteLogins.open(c, l).list(l.root().resolve("Album/"));
        List<Library.Track> tracks = RemoteTracks.put(c, l, songs, songs);
        check(tracks.size() == 2 && RemoteTracks.is(tracks.get(0).id) && RemoteTracks.valid(tracks.get(0).uri), "songs for the queue");
        check(host.library.find(tracks.get(0).id) != null && host.library.own(tracks.get(0).id) == null, "found without joining the library");
        check(!RemoteTracks.valid("coolnas://" + l.id + "/dav/%2e%2e/x.mp3") && !RemoteTracks.valid("coolnas://../x.mp3"), "tampered address refused");

        runOnMainSync(() -> {
          host.player.setVolume(0);
          host.player.setRepeatMode(Player.REPEAT_MODE_OFF);
          host.player.setShuffleModeEnabled(false);
          host.play(tracks, 0);
        });
        waitUntil("server song plays in the main player", 20, () -> host.player.isPlaying() && host.player.getCurrentPosition() > 300);
        check(server.requests.stream().anyMatch(r -> r.startsWith("GET /dav/Album/01%20First.mp3")), "read from the server");
        runOnMainSync(() -> host.player.seekTo(host.player.getDuration() * 3 / 4));
        waitUntil("seek", 15, () -> host.player.isPlaying() && host.player.getCurrentPosition() > host.player.getDuration() / 2);
        runOnMainSync(() -> host.player.seekToNextMediaItem());
        waitUntil("next song", 15, () -> host.player.isPlaying() && host.player.getCurrentMediaItemIndex() == 1);

        server.files.remove("/dav/Album/01%20First.mp3");
        runOnMainSync(() -> host.player.seekTo(0, 0));
        waitUntil("a missing song does not hang the player", 20, () -> host.player.getPlayerError() != null
            || host.player.getCurrentMediaItemIndex() == 1);
        server.files.put("/dav/Album/01%20First.mp3", first);
        runOnMainSync(() -> {
          host.player.stop();
          host.player.clearMediaItems();
        });

        List<RemoteSaver.Item> items = RemoteSaver.items(l, songs, songs);
        for (RemoteSaver.Item i : items) added.add(RemoteTracks.id(i.uri()));
        server.drops.set(1);
        runOnMainSync(() -> RemoteSaver.begin(host, items));
        waitUntil("saving ends", 40, () -> !RemoteSaver.running());
        check(RemoteSaver.progress.done == 2 && RemoteSaver.progress.failed == 0, "both saved after a dropped connection");
        waitUntil("saved songs are in the library", 10, () -> added.stream().allMatch(id -> host.library.own(id) != null));
        Library.Track kept = host.library.own(tracks.get(0).id);
        check(Arrays.equals(Files.readAllBytes(new File(Uri.parse(kept.uri).getPath()).toPath()), first), "saved file is complete");
        check(kept.mediaDocument.contains("/Album/"), "folder kept as a group");
        check(RemoteSaver.unfinished(c).isEmpty(), "nothing left to resume");
      }
      b.putString("stream", "PASS " + count + " network checks\n");
      ok = true;
    } catch (Throwable e) {
      b.putString("stream", "FAIL after " + count + " " + android.util.Log.getStackTraceString(e));
    }
    try {
      if (a != null) {
        MainActivity host = a;
        runOnMainSync(() -> {
          for (SheetDialog d : new ArrayList<>(SheetDialog.open)) d.dismiss();
          if (host.library == null) return;
          for (Library.Track t : host.library.tracks)
            if (added.contains(t.id) && t.uri.startsWith("file:")) new File(Uri.parse(t.uri).getPath()).delete();
          if (host.library.tracks.removeIf(t -> added.contains(t.id))) host.library.save();
          host.render();
        });
      }
      for (RemoteLogins.Login l : made) {
        RemoteLogins.remove(c, l);
        VaultChecks.clear(new File(RemoteSaver.root(c), l.id));
      }
      VaultChecks.clear(scratch);
    } catch (Throwable e) {
      b.putString("stream", b.getString("stream") + "\nCleanup failed: " + e);
      ok = false;
    }
    finish(ok ? -1 : 0, b);
  }

  static byte[] asset(Context c, String name) throws IOException {
    try (InputStream in = c.getAssets().open(name)) {
      return Library.readBytes(in, 40_000_000);
    }
  }

  static RemoteFiles.Problem problem(NetworkChecks.Work w) { return NetworkChecks.problem(w); }
}
