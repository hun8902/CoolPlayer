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

  static void settings(Studio s) {
    SharedPreferences p = prefs(s.a);
    if (!p.contains("pair")) {
      new Bridge(s).pair();
      return;
    }
    s.menu(
        p.getString("source", "") + " · " + p.getString("status", "대기 중"),
        Studio.parts("지금 동기화|연결 해제 · 받은 목록은 유지|다른 Mac 기능 열기"),
        i -> {
          if (i == 0)
            run(
                s.a,
                () -> {
                  s.a.toast(p.getString("status", "동기화 중"));
                  s.a.render();
                });
          if (i == 1) stop(s.a);
          if (i == 2) new Bridge(s).pair();
        });
  }

  static void enable(Studio s, String pair) {
    s.pickList(
        name ->
            s.confirm(
                "목록 자동 동기화",
                name
                    + " · Wi-Fi에서 앱 사용 중 20초마다, 백그라운드에서는 시스템 일정에 따라 제목·가수·길이를 교환합니다. 각 기기의 원본을 유지하고"
                    + " 상대 목록의 복사본을 갱신합니다.",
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
                  run(c, () -> s.a.toast(prefs(c).getString("status", "연결 확인 중")));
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
    String dest = p.getString("dest", ""), before = p.getString("before", "");
    if (ids.isEmpty() && items.length() > 0) {
      p.edit().putString("status", "일치하는 곡 없음 · 기존 목록 유지").apply();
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
            ids.size()
                + "/"
                + items.length()
                + "곡 일치 · "
                + android.text.format.DateFormat.format("HH:mm", System.currentTimeMillis()))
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
                      p.edit().putString("status", "형식 오류").apply();
                    }
                });
          } catch (Exception e) {
            if (key.equals(p.getString("key", "")))
              p.edit().putString("status", "Wi-Fi와 Mac 목록 연결 확인").apply();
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
