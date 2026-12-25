package com.coolplayer.android;

import android.app.job.*;
import android.content.*;
import android.net.*;
import android.os.*;
import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.*;
import org.json.*;

public final class PlaylistLink extends JobService {
  static final int ID = 31001;
  static final Handler main = new Handler(Looper.getMainLooper());
  static final AtomicBoolean busy = new AtomicBoolean();
  static final ExecutorService worker = Executors.newSingleThreadExecutor();

  static SharedPreferences prefs(Context c) {
    return c.getSharedPreferences("paired_playlist", 0);
  }

  static void stop(Context c) {
    prefs(c).edit().clear().apply();
    c.getSystemService(JobScheduler.class).cancel(ID);
  }

  /** The part of the Mac sheet that is about keeping one list the same on both sides. */
  static void rows(Studio s, Panel panel, String pair) {
    SharedPreferences p = prefs(s.a);
    panel.section("재생목록 자동 맞추기");
    if (!p.contains("pair")) {
      Bridge.row(panel, "playlist", "맞출 재생목록 고르기", "고른 목록이 바뀔 때마다 Mac의 복사본도 바뀝니다", () -> enable(s, pair));
      return;
    }
    panel.note(p.getString("source", "") + " · " + s.a.tr(p.getString("status", "곧 시작합니다")));
    Bridge.row(panel, "history", "지금 맞추기", "앱을 쓰는 동안에는 20초마다 저절로 맞춥니다", () -> run(s.a, () -> {
      s.a.toast(p.getString("status", "맞추는 중입니다"));
      s.a.render();
    }));
    Bridge.row(panel, "playlist", "다른 재생목록으로 바꾸기", p.getString("source", ""), () -> enable(s, pair));
    Bridge.row(panel, "close", "자동 맞추기 끄기", "받은 목록은 그대로 둡니다", () -> {
      stop(s.a);
      s.a.toast("자동 맞추기를 껐습니다");
    });
  }

  static void enable(Studio s, String pair) {
    s.pickList(
        name ->
            s.confirm(
                "재생목록 자동 맞추기",
                "‘" + name + "’ · " + s.a.tr("Wi-Fi에서 제목, 가수, 길이를 Mac과 주고받습니다. 양쪽의 원래 목록은 바꾸지 않고, 상대편 목록을 복사본으로 만들어 새로 고칩니다."),
                "시작",
                () -> {
                  Context c = s.a;
                  stop(c);
                  prefs(c)
                      .edit()
                      .putString("pair", pair)
                      .putString("source", name)
                      .putString("key", UUID.randomUUID().toString())
                      .apply();
                  c.getSystemService(JobScheduler.class)
                      .schedule(
                          new JobInfo.Builder(ID, new ComponentName(c, PlaylistLink.class))
                              .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                              .setPersisted(true)
                              .setPeriodic(900000)
                              .build());
                  run(c, () -> s.a.toast(prefs(c).getString("status", "Mac을 확인하는 중입니다")));
                }));
  }

  static byte[] transfer(URL u, SSLSocketFactory ssl, byte[] data) throws Exception {
    HttpsURLConnection c = (HttpsURLConnection) u.openConnection();
    try {
      c.setSSLSocketFactory(ssl);
      c.setConnectTimeout(5000);
      c.setReadTimeout(12000);
      c.setInstanceFollowRedirects(false);
      c.setUseCaches(false);
      if (data != null) {
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setFixedLengthStreamingMode(data.length);
        try (OutputStream out = c.getOutputStream()) {
          out.write(data);
        }
      }
      if (c.getResponseCode() != 200) throw new IOException();
      if (data != null) return null;
      try (InputStream in = c.getInputStream()) {
        return Library.readBytes(in, 2000000);
      }
    } finally {
      c.disconnect();
    }
  }

  static ArrayList<String> match(Library lib, JSONArray items) throws Exception {
    if (items.length() > 5000) throw new IOException();
    Map<String, List<Library.Track>> index = new HashMap<>();
    for (Library.Track t : lib.tracks)
      if (!t.missing)
        index.computeIfAbsent(Exchange.key(t.title, t.artist), k -> new ArrayList<>()).add(t);
    ArrayList<String> found = new ArrayList<>();
    for (int i = 0; i < items.length(); i++) {
      JSONObject e = items.getJSONObject(i);
      Library.Track t =
          Exchange.match(
              index.get(Exchange.key(e.getString("title"), e.getString("artist"))),
              e.getLong("ms"));
      if (t != null) found.add(t.id);
    }
    return found;
  }

  static void apply(Context c, Library lib, JSONObject result) throws Exception {
    if (!"coolplayer.exchange.1".equals(result.getString("schema"))) throw new IOException();
    JSONArray items = result.getJSONArray("items");
    ArrayList<String> ids = match(lib, items);
    SharedPreferences p = prefs(c);
    if (items.length() == 0 && result.optString("name").isEmpty()) {
      // The Mac has no list of its own to send; it only keeps a copy of this one.
      p.edit().putString("status", String.format(AppLanguage.text(c, "Mac으로 보냈습니다 · %s"),
          android.text.format.DateFormat.format("HH:mm", System.currentTimeMillis()))).apply();
      return;
    }
    String dest = p.getString("dest", ""), before = p.getString("before", "");
    if (ids.isEmpty() && items.length() > 0) {
      p.edit().putString("status", "같은 곡이 없어 목록을 그대로 두었습니다").apply();
      return;
    }
    if (dest.isEmpty()
        || !lib.playlists.containsKey(dest)
        || !new JSONArray(lib.playlists.get(dest)).toString().equals(before)) {
      String remote = result.optString("name", "Mac");
      dest = "Mac ↔ " + remote.substring(0, Math.min(80, remote.length()));
      String base = dest;
      for (int n = 2; lib.playlists.containsKey(dest); n++) dest = base + " " + n;
    }
    if (!ids.equals(lib.playlists.get(dest))) {
      lib.playlists.put(dest, ids);
      lib.save();
      p.edit().putString("dest", dest).putString("before", new JSONArray(ids).toString()).apply();
    }
    p.edit()
        .putString(
            "status",
            String.format(
                AppLanguage.text(c, "%1$d/%2$d곡 일치 · %3$s"),
                ids.size(), items.length(),
                android.text.format.DateFormat.format("HH:mm", System.currentTimeMillis())))
        .apply();
  }

  static void run(Context context, Runnable done) {
    Context c = context.getApplicationContext();
    SharedPreferences p = prefs(c);
    String pair = p.getString("pair", ""),
        key = p.getString("key", ""),
        name = p.getString("source", "");
    if (pair.isEmpty() || !busy.compareAndSet(false, true)) {
      done.run();
      return;
    }
    worker.execute(
        () -> {
          try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
              throw new IOException();
            LibraryStore store = LibraryStore.get(c);
            Library lib = store.editing();
            if (store.failure != null) throw new IOException();
            Library view = store.catalog();
            if (!view.playlists.containsKey(name)) throw new IOException();
            byte[] bytes =
                Exchange.encode(name, view.playlist(name), null, 0, false)
                    .getBytes(StandardCharsets.UTF_8);
            JSONObject config = new JSONObject(pair);
            URL url = new URL(RemoteMusic.address(config.getString("url")), "sync");
            SSLSocketFactory ssl = Bridge.trust(config.getString("certificate"));
            if (!key.equals(p.getString("key", ""))) throw new IOException();
            transfer(url, ssl, bytes);
            JSONObject result =
                new JSONObject(new String(transfer(url, ssl, null), StandardCharsets.UTF_8));
            main.post(
                () -> {
                  if (key.equals(p.getString("key", "")))
                    try {
                      apply(c, lib, result);
                    } catch (Exception e) {
                      p.edit().putString("status", "Mac이 보낸 목록을 읽을 수 없습니다").apply();
                    }
                });
          } catch (Exception e) {
            if (key.equals(p.getString("key", "")))
              p.edit().putString("status", "Mac을 찾지 못했습니다. 같은 Wi-Fi인지 확인하세요").apply();
          } finally {
            main.post(
                () -> {
                  busy.set(false);
                  done.run();
                });
          }
        });
  }

  public boolean onStartJob(JobParameters params) {
    run(this, () -> jobFinished(params, false));
    return true;
  }

  public boolean onStopJob(JobParameters params) {
    return false;
  }
}
