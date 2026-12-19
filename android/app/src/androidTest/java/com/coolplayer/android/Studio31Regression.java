package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

public final class Studio31Regression extends Instrumentation {
  int count;

  void check(boolean b, String name) {
    if (!b) throw new AssertionError(name);
    count++;
  }

  public void onCreate(Bundle b) {
    super.onCreate(b);
    start();
  }

  public void onStart() {
    Bundle b = new Bundle();
    Context c = getTargetContext();
    boolean ok = false;
    try {
      Calendar date = new GregorianCalendar(2026, 0, 5, 7, 0, 0);
      check(MusicAlarm.next(date, 7, 0, "1") == date.getTimeInMillis() + 604800000, "weekly");
      check(MusicAlarm.next(date, 7, 1, "") == date.getTimeInMillis() + 60000, "same day");
      check(MusicAlarm.next(date, 6, 30, "") == date.getTimeInMillis() + 84600000, "next day");
      check(
          !Tasker.accept("", "", "play")
              && !Tasker.accept("a", "b", "next")
              && !Tasker.accept("a", "a", "open"),
          "reject");
      check(Tasker.accept("a", "a", "playlist"), "playlist");
      URI base = Nas.address("https://music.example.com/dav");
      check(Nas.child(base, "https://other.example.com/dav/test.mp3", false) == null, "origin");
      check(Nas.child(base, "/dav/%2e%2e/a.mp3", false) == null, "outside");
      check(Nas.child(base, "track.mp3?token=1", false) == null, "query");
      check(Nas.child(Nas.address("smb://nas/share/"), "a%20b.flac", false) != null, "smb path");
      String xml =
          "<d:multistatus"
              + " xmlns:d='DAV:'><d:response><d:href>/dav/</d:href></d:response><d:response><d:href>/dav/Disc%201</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response><d:response><d:href>/dav/Test.mp3</d:href></d:response></d:multistatus>";
      List<URI> items =
          Nas.parse(base, new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
      check(items.size() == 2 && items.get(0).getPath().endsWith("1/"), "DAV");
      Properties props = new Properties();
      props.setProperty("jcifs.smb.client.minVersion", "SMB202");
      props.setProperty("jcifs.smb.client.signingEnforced", "true");
      jcifs.CIFSContext ctx =
          new jcifs.context.BaseContext(new jcifs.config.PropertyConfiguration(props))
              .withCredentials(new jcifs.smb.NtlmPasswordAuthenticator("", "test", "test"));
      try (jcifs.smb.SmbFile f = new jcifs.smb.SmbFile("smb://localhost/share/test.mp3", ctx)) {
        check(f.getName().equals("test.mp3") && ctx.getConfig().isSigningEnforced(), "SMB client");
      } finally {
        ctx.close();
      }
      Library lib = Library.empty(c);
      List<Library.Track> songs = new ArrayList<>();
      for (int i = 0; i < 7; i++) {
        Library.Track t = new Library.Track();
        t.id = "item" + i;
        t.uri = "file:///qa" + i;
        t.title = "Song " + i;
        t.artist = "Test";
        t.album = "Test";
        t.duration = 15000;
        songs.add(t);
        lib.append(t);
      }
      JSONArray tracks =
          new JSONObject(Exchange.encode("QA", songs, null, 0, false)).getJSONArray("items");
      check(PlaylistLink.match(lib, tracks).size() == 7, "link");
      Library.Track copy = songs.get(1).copy();
      copy.id = "duplicate";
      copy.uri = "file:///duplicate";
      lib.append(copy);
      check(PlaylistLink.match(lib, tracks).size() == 6, "ambiguous");
      LiveParty party = new LiveParty(null, songs, true);
      for (int i = 0; i < 7; i++) party.vote("guest", i);
      check(party.counts()[4] == 1 && party.counts()[5] == 0, "limit");
      party.vote("guest", 1);
      party.vote("guest2", 2);
      check(party.counts()[1] == 0 && party.counts()[2] == 2, "toggle");
      party.html = "Cool Player";
      party.server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
      new Thread(party::accept).start();
      try {
        check(fetch(party, false).startsWith("HTTP/1.1 403"), "private");
        check(fetch(party, true).contains("Song 0"), "guest");
      } finally {
        party.close();
      }
      File vault = File.createTempFile("fixture", ".cpv", c.getCacheDir());
      byte[] secret = new byte[32], source = new byte[140000];
      new Random(19).nextBytes(source);
      try {
        Vault.write(
            vault, vault.getName(), "곡 이름", secret, new ByteArrayInputStream(source), () -> false);
        try (Vault.Source reader = new Vault.Source(vault, secret)) {
          byte[] target = new byte[source.length];
          for (int pos = 0; pos < source.length; )
            pos += reader.readAt(pos, target, pos, source.length - pos);
          check(reader.title.equals("곡 이름") && Arrays.equals(target, source), "vault read");
          check(
              reader.readAt(65537, target, 0, 1) == 1 && target[0] == source[65537], "vault seek");
        }
        try (RandomAccessFile data = new RandomAccessFile(vault, "rw")) {
          data.seek(800);
          int old = data.read();
          data.seek(800);
          data.write(old ^ 1);
        }
        try (Vault.Source reader = new Vault.Source(vault, secret)) {
          boolean bad = false;
          try {
            reader.readAt(0, source, 0, 1);
          } catch (IOException e) {
            bad = true;
          }
          check(bad, "tampered data rejected");
        }
      } finally {
        vault.delete();
      }
      Melody m = new Melody(3);
      m.count = m.pcm.length;
      for (int i = 0; i < m.count; i++)
        m.pcm[i] = (short) (Math.sin(2 * Math.PI * 440 * i / 16000) * 16000);
      check(Math.abs(Melody.pitch(m.pcm, 0) - 440) < 2, "pitch");
      check(Melody.pitch(new short[640], 0) == 0, "silence");
      check(Melody.distance(new int[] {2, 1, -3}, new int[] {-2, -4, 2, 1, -3, 1}) == 0, "contour");
      check(Melody.distance(new int[] {2, 1, -3}, new int[] {-3, -3, 4}) > .6, "different");
      check(Mixdown.mix(30000, 30000, 80, 90) == 32767, "clamp");
      File wav = File.createTempFile("mix", ".wav", c.getCacheDir());
      try {
        String csv = Mixdown.render(wav, m, m, 0, 40, 60, new AtomicBoolean());
        check(wav.length() == 96044 && csv.contains(",440,440,0"), "mix");
        Melody again = Melody.decode(c, Uri.fromFile(wav), 0, 3, new AtomicBoolean());
        check(again.count > 47000 && Math.abs(Melody.pitch(again.pcm, 0) - 440) < 2, "decode");
      } finally {
        wav.delete();
      }
      SoundTags model = new SoundTags(c, m, new AtomicBoolean());
      double total = 0;
      for (double value : model.score) total += value;
      check(
          model.windows > 0
              && total > 0
              && Double.isFinite(total)
              && model.labels[148].equals("Piano"),
          "inference");
      b.putString(
          "stream",
          "PASS " + count + " Studio 3.1 checks · YAMNet " + model.windows + " windows\n");
      ok = true;
    } catch (Throwable e) {
      b.putString("stream", "FAIL " + count + " " + android.util.Log.getStackTraceString(e));
    }
    finish(ok ? -1 : 0, b);
  }

  static String fetch(LiveParty p, boolean auth) throws Exception {
    try (Socket client = new Socket("127.0.0.1", p.server.getLocalPort())) {
      client.setSoTimeout(4000);
      client
          .getOutputStream()
          .write(
              ("GET /state HTTP/1.1\r\nX-Party: " + (auth ? p.token : "") + "\r\n\r\n")
                  .getBytes(StandardCharsets.UTF_8));
      return new String(Library.readBytes(client.getInputStream(), 60000), StandardCharsets.UTF_8);
    }
  }
}
