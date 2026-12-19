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
  public void onCreate(Bundle b) {
    super.onCreate(b);
    start();
  }

  public void onStart() {
    Bundle output = new Bundle();
    MainActivity host = null;
    SharedPreferences state = null;
    boolean wifi = true;
    boolean ok = false;
    File pair = new File(getTargetContext().getCacheDir(), "qa-pair.json");
    try {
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
