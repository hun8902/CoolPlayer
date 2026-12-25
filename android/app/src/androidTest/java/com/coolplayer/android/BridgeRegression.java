package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import androidx.media3.datasource.DataSpec;
import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/** Synthetic localhost fixture, paired with an adb reverse port. No user library or LAN access. */
public final class BridgeRegression extends Instrumentation {
  private String code;

  public void onCreate(Bundle b) {
    super.onCreate(b);
    code = b.getString("code");
    start();
  }

  private static String read(HttpsURLConnection c) throws Exception {
    try (InputStream in = c.getInputStream()) {
      return new String(Library.readBytes(in, 2000000), StandardCharsets.UTF_8);
    } finally {
      c.disconnect();
    }
  }

  private static void need(boolean ok, String what) throws IOException {
    if (!ok) throw new IOException(what);
  }

  /** The connection the Mac app makes by itself, starting from the text of its QR code. */
  private String app(MainActivity host) throws Exception {
    Uri link = Uri.parse(code);
    JSONObject pair = MacPair.check(MacPair.fetch(link));
    need(pair.getBoolean("app") && pair.getBoolean("sync"), "kind of link");
    boolean refused = false;
    try {
      MacPair.fetch(Uri.parse(code.replaceFirst("f=....", "f=AAAA")));
    } catch (Exception e) {
      refused = true;
    }
    need(refused, "another certificate is refused");
    URL index = MacPair.address(pair.getString("url"));
    RemoteMusic music = new RemoteMusic(host.studio);
    music.tls = Bridge.trust(pair.getString("certificate"));
    List<RemoteMusic.Song> songs = RemoteMusic.parse(index, read(music.connect(index)));
    need(!songs.isEmpty(), "songs");
    Uri uri = Uri.parse(songs.get(0).url.toString());
    Bridge.Stream stream = new Bridge.Stream(music, uri);
    try {
      long length = stream.open(new DataSpec.Builder().setUri(uri).setPosition(8).build());
      byte[] header = new byte[4];
      for (int count = 0; count < 4; ) {
        int n = stream.read(header, count, 4 - count);
        if (n <= 0) throw new EOFException();
        count += n;
      }
      need("WAVE".equals(new String(header, StandardCharsets.US_ASCII)) && length > 4, "range");
    } finally {
      stream.close();
    }
    org.json.JSONArray lists = new JSONObject(read(music.connect(new URL(index, "lists")))).getJSONArray("lists");
    need(lists.length() > 0, "lists");
    String id = lists.getJSONObject(lists.length() - 1).getString("id");
    JSONObject list = new JSONObject(read(music.connect(new URL(index, "exchange?list=" + Uri.encode(id)))));
    need(list.getJSONArray("items").length() == lists.getJSONObject(lists.length() - 1).getInt("count"), "one list");
    URL sync = new URL(index, "sync");
    list.put("name", "Phone list");
    PlaylistLink.transfer(sync, music.tls, list.toString().getBytes(StandardCharsets.UTF_8));
    JSONObject back = new JSONObject(new String(PlaylistLink.transfer(sync, music.tls, null), StandardCharsets.UTF_8));
    need(back.getString("name").isEmpty() && back.getJSONArray("items").length() == 0, "nothing to mirror here");
    return "PASS QR link · certificate · " + songs.size() + " songs · range · playlists both ways\n";
  }

  public void onStart() {
    Bundle output = new Bundle();
    MainActivity host = null;
    SharedPreferences state = null;
    boolean wifi = true;
    boolean ok = false;
    File pair = new File(getTargetContext().getCacheDir(), "qa-pair.json");
    try {
      if (code != null) {
        host = (MainActivity) startActivitySync(
            new Intent(getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        state = new RemoteMusic(host.studio).config;
        wifi = state.getBoolean("wifi", true);
        state.edit().putBoolean("wifi", false).apply();
        output.putString("stream", app(host));
        ok = true;
        return;
      }
      JSONObject json;
      try (InputStream in = new FileInputStream(pair)) {
        json = new JSONObject(new String(Library.readBytes(in, 16384), StandardCharsets.UTF_8));
      }
      URL index = RemoteMusic.address(json.getString("url"));
      if (!index.getHost().equals("127.0.0.1")) throw new IOException("localhost only");
      host =
          (MainActivity)
              startActivitySync(
                  new Intent(getTargetContext(), MainActivity.class)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      RemoteMusic music = new RemoteMusic(host.studio);
      state = music.config;
      wifi = state.getBoolean("wifi", true);
      state.edit().putBoolean("wifi", false).apply();
      music.tls = Bridge.trust(json.getString("certificate"));
      if (json.optBoolean("sync")) {
        URL endpoint = new URL(index, "sync");
        JSONObject snapshot =
            new JSONObject()
                .put("schema", "coolplayer.exchange.1")
                .put("name", "Android")
                .put("items", new org.json.JSONArray());
        PlaylistLink.transfer(
            endpoint, music.tls, snapshot.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject back =
            new JSONObject(
                new String(
                    PlaylistLink.transfer(endpoint, music.tls, null), StandardCharsets.UTF_8));
        if (!"Mac".equals(back.getString("name"))) throw new IOException();
        output.putString("stream", "PASS TLS playlist snapshots both directions\n");
        ok = true;
        return;
      }
      HttpsURLConnection c = music.connect(index);
      List<RemoteMusic.Song> list;
      try (InputStream in = c.getInputStream()) {
        list =
            RemoteMusic.parse(
                index, new String(Library.readBytes(in, 2000000), StandardCharsets.UTF_8));
      } finally {
        c.disconnect();
      }
      if (list.size() != 5) throw new IOException("stem count");
      Uri uri = Uri.parse(list.get(0).url.toString());
      Bridge.Stream stream = new Bridge.Stream(music, uri);
      try {
        stream.open(new DataSpec.Builder().setUri(uri).setPosition(8).build());
        byte[] header = new byte[4];
        int count = 0;
        while (count < header.length) {
          int n = stream.read(header, count, 4 - count);
          if (n <= 0) throw new EOFException();
          count += n;
        }
        if (!"WAVE".equals(new String(header, StandardCharsets.US_ASCII)))
          throw new IOException("range");
      } finally {
        stream.close();
      }
      HttpsURLConnection report = music.connect(new URL(index, "studio"));
      JSONObject data;
      try (InputStream in = report.getInputStream()) {
        data = new JSONObject(new String(Library.readBytes(in, 2000000), StandardCharsets.UTF_8));
      } finally {
        report.disconnect();
      }
      if (!data.getString("schema").equals("coolplayer.studio.1")
          || data.getJSONArray("words").length() == 0
          || data.getJSONArray("spectrum").length() == 0) throw new IOException("report");
      output.putString("stream", "PASS TLS · 5 stems · WAVE range · words and spectrum\n");
      ok = true;
    } catch (Throwable e) {
      output.putString("stream", "FAIL " + android.util.Log.getStackTraceString(e));
    } finally {
      if (state != null) state.edit().putBoolean("wifi", wifi).apply();
      if (host != null) runOnMainSync(host::finish);
      pair.delete();
      finish(ok ? -1 : 0, output);
    }
  }
}
