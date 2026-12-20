package com.coolplayer.android;

import android.content.*;
import android.net.*;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;

/** Separate foreground audition. Only user-selected same-origin progressive files are opened. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class RemoteMusic {
  final MainActivity a;
  final Studio s;
  final SharedPreferences config;

  static class Song {
    final URL url;
    final String title;

    Song(URL u, String t) {
      url = u;
      title = t;
    }
  }

  RemoteMusic(Studio studio) {
    s = studio;
    a = s.a;
    config = a.getSharedPreferences("music_servers", 0);
  }

  static URL address(String path) throws Exception {
    URL u = new java.net.URI(path).toURL();
    if (!u.getProtocol().equals("https")
        || u.getUserInfo() != null
        || u.getHost().isEmpty()
        || u.getRef() != null
        || u.getQuery() != null
        || path.contains("\\")) throw new IOException();
    return u;
  }

  static int port(URL u) {
    return u.getPort() == -1 ? 443 : u.getPort();
  }

  static List<Song> parse(URL base, String raw) throws IOException {
    List<Song> items = new ArrayList<>();
    String title = "";
    for (String part : raw.split("\n")) {
      String line = part.trim().replace("\ufeff", "");
      if (line.startsWith("#EXT-X-")) throw new IOException();
      if (line.startsWith("#EXTINF:")) title = line.substring(line.indexOf(',') + 1);
      if (line.isEmpty() || line.startsWith("#")) continue;
      try {
        URL u = address(new URL(base, line.replace(" ", "%20")).toString());
        if (u.getHost().equalsIgnoreCase(base.getHost())
            && port(u) == port(base)
            && u.getPath().matches("(?i).+\\.(mp3|flac|wav|ogg|opus|aac|m4a|alac)"))
          items.add(
              new Song(
                  u,
                  title.isEmpty()
                      ? Uri.decode(u.getPath().substring(u.getPath().lastIndexOf('/') + 1))
                      : title));
      } catch (Exception ignored) {
      }
      title = "";
      if (items.size() >= 5000) break;
    }
    return items;
  }

  boolean allowed() {
    if (!config.getBoolean("wifi", true)) return true;
    ConnectivityManager cm = a.getSystemService(ConnectivityManager.class);
    NetworkCapabilities n = cm.getNetworkCapabilities(cm.getActiveNetwork());
    return n != null && n.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
  }

  void show() {
    ArrayList<String> names =
        new ArrayList<>(
            Arrays.asList(
                "HTTPS M3U 서버 추가",
                "오프라인 보관함",
                "저장 한도 · 정리",
                config.getBoolean("wifi", true) ? "Wi-Fi 전용 해제" : "Wi-Fi 전용 켜기",
                "NAS 로그인 · SMB2 / WebDAV"));
    for (String key : config.getAll().keySet())
      if (key.startsWith("server.")) names.add(key.substring(7));
    s.menu(
        "네트워크 음악",
        names.toArray(new String[0]),
        i -> {
          if (i == 0)
            s.form(
                "HTTPS · 인증 정보 없는 주소",
                Studio.parts("서버 이름|목록 URL"),
                new String[] {"", "https://"},
                v -> {
                  try {
                    URL u = address(v[1]);
                    if (v[0].isEmpty()) throw new IOException();
                    config.edit().putString("server." + v[0], u.toString()).apply();
                    open(u);
                  } catch (Exception e) {
                    a.toast("HTTPS 목록 주소를 확인하세요");
                  }
                });
          else if (i == 1) offline();
          else if (i == 2)
            s.menu(
                "다운로드 한도 · 직접 저장한 곡은 유지",
                Studio.parts("1 GB|5 GB|10 GB|30 GB|미리 듣기 캐시 정리"),
                n -> {
                  if (n == 4) a.io.execute(() -> clean(0));
                  else config.edit().putInt("gb", new int[] {1, 5, 10, 30}[n]).apply();
                });
          else if (i == 3) {
            config.edit().putBoolean("wifi", !config.getBoolean("wifi", true)).apply();
            show();
          } else {
            if (i == 4) {
              new Nas(this).login();
              return;
            }
            String key = "server." + names.get(i);
            s.menu(
                names.get(i),
                Studio.parts("목록 열기|서버 등록 해제"),
                n -> {
                  if (n == 1) config.edit().remove(key).apply();
                  else
                    try {
                      open(address(config.getString(key, "")));
                    } catch (Exception e) {
                      a.toast("주소를 확인하세요");
                    }
                });
          }
        });
  }

  javax.net.ssl.SSLSocketFactory tls;

  HttpsURLConnection connection(URL url) throws Exception {
    if (!allowed()) throw new IOException();
    HttpsURLConnection c = (HttpsURLConnection) url.openConnection();
    c.setInstanceFollowRedirects(false);
    c.setConnectTimeout(8000);
    c.setReadTimeout(15000);
    if (tls != null) c.setSSLSocketFactory(tls);
    return c;
  }

  HttpsURLConnection connect(URL url) throws Exception {
    HttpsURLConnection c = connection(url);
    if (c.getResponseCode() != 200) {
      c.disconnect();
      throw new IOException();
    }
    return c;
  }

  void open(URL url) {
    if (!allowed()) {
      a.toast("Wi-Fi 연결을 확인하세요");
      return;
    }
    a.toast("목록을 읽고 있습니다");
    a.io.execute(
        () -> {
          try {
            HttpsURLConnection c = connect(url);
            List<Song> songs;
            try (InputStream in = c.getInputStream()) {
              songs =
                  parse(url, new String(Library.readBytes(in, 2_000_000), StandardCharsets.UTF_8));
            } finally {
              c.disconnect();
            }
            a.organizer.ui(
                () ->
                    s.menu(
                        url.getHost(),
                        songs.stream().map(song -> song.title).toArray(String[]::new),
                        i -> {
                          Song song = songs.get(i);
                          s.menu(
                              song.title,
                              Studio.parts("스트리밍 미리 듣기|서버 음원 저장|임시 캐시 저장"),
                              n -> {
                                if (n == 0) listen(song.title, Uri.parse(song.url.toString()));
                                else download(song, n == 1);
                              });
                        }));
          } catch (Exception e) {
            a.toast("같은 서버의 음악 주소가 있는 HTTPS M3U 목록을 확인하세요");
          }
        });
  }

  File folder(boolean pin) {
    return new File(pin ? a.getNoBackupFilesDir() : a.getCacheDir(), "studio_music");
  }

  List<File> files(boolean pin) {
    File[] list = folder(pin).listFiles(f -> f.isFile() && !f.getName().endsWith(".part"));
    return new ArrayList<>(Arrays.asList(list == null ? new File[0] : list));
  }

  long clean(long limit) {
    List<File> cache = files(false);
    long used = 0;
    for (File f : files(true)) used += f.length();
    for (File f : cache) used += f.length();
    cache.sort(Comparator.comparingLong(File::lastModified));
    for (File f : cache) {
      if (used <= limit) break;
      long len = f.length();
      if (f.delete()) {
        used -= len;
        config.edit().remove("file." + f.getName()).apply();
      }
    }
    return used;
  }

  void offline() {
    List<File> songs = files(true);
    songs.addAll(files(false));
    s.menu(
        "기기 저장 · 별표는 고정",
        songs.stream()
            .map(
                f ->
                    (f.getParentFile().equals(folder(true)) ? "★ " : "")
                        + config.getString("file." + f.getName(), f.getName()))
            .toArray(String[]::new),
        i -> {
          File f = songs.get(i);
          String title = config.getString("file." + f.getName(), f.getName());
          s.menu(
              title,
              Studio.parts("재생|저장본 삭제|음악 파일로 저장 · 보관함 추가"),
              w -> {
                if (w == 0) {
                  f.setLastModified(System.currentTimeMillis());
                  listen(title, Uri.fromFile(f));
                } else if (w == 2) {
                  String ext = f.getName().substring(f.getName().lastIndexOf('.'));
                  s.exportOffline = f;
                  a.startActivityForResult(
                      new Intent(Intent.ACTION_CREATE_DOCUMENT)
                          .addCategory(Intent.CATEGORY_OPENABLE)
                          .setType(
                              ext.equalsIgnoreCase(".mp3")
                                  ? "audio/mpeg"
                                  : ext.equalsIgnoreCase(".m4a")
                                      ? "audio/mp4"
                                      : "audio/" + ext.substring(1))
                          .putExtra(Intent.EXTRA_TITLE, title.endsWith(ext) ? title : title + ext),
                      309);
                } else
                  s.confirm(
                      "기기 저장본 삭제",
                      title,
                      () -> {
                        if (f.delete()) config.edit().remove("file." + f.getName()).apply();
                      });
              });
        });
  }

  void download(Song song, boolean pin) {
    TextView label = a.text("연결 중", 16, a.ink);
    AtomicBoolean stop = new AtomicBoolean();
    LinearLayout box = a.column();
    box.addView(label);
    ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    bar.setIndeterminate(true);
    box.addView(bar, new LinearLayout.LayoutParams(-1, a.dp(24)));
    SheetDialog d =
        new SheetDialog.Builder(a)
            .setTitle(song.title)
            .setView(box)
            .setNegativeButton("중지", (v, w) -> stop.set(true))
            .show();
    d.setOnCancelListener(x -> stop.set(true));
    a.io.execute(
        () -> {
          File tmp = null;
          try {
            File dir = folder(pin);
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException();
            long limit = config.getInt("gb", 5) * 1000000000L;
            HttpsURLConnection c = connect(song.url);
            try (InputStream in = c.getInputStream()) {
              long expected = c.getContentLengthLong();
              if (expected > limit) throw new IOException();
              tmp = File.createTempFile("music-", ".part", dir);
              long bytes = 0;
              try (FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) {
                  if (stop.get() || !allowed() || bytes + n > limit) throw new IOException();
                  out.write(buf, 0, n);
                  long received = bytes + n;
                  if (bytes == 0 || bytes / 262144 != received / 262144 || received == expected) {
                    a.organizer.ui(() -> {
                      if (!d.isShowing()) return;
                      String size = android.text.format.Formatter.formatShortFileSize(a, received);
                      if (expected > 0) {
                        bar.setIndeterminate(false);
                        bar.setProgress((int) (100d * received / expected));
                        size += " / " + android.text.format.Formatter.formatShortFileSize(a, expected);
                      }
                      label.setText(size);
                    });
                  }
                  bytes += n;
                }
              }
              if (bytes == 0
                  || expected >= 0 && bytes != expected
                  || clean(limit - bytes) + bytes > limit) throw new IOException();
              String path = song.url.getPath(),
                  name = UUID.randomUUID() + path.substring(path.lastIndexOf('.'));
              if (!tmp.renameTo(new File(dir, name))) throw new IOException();
              config.edit().putString("file." + name, song.title).apply();
              a.toast("기기에 저장했습니다");
            } finally {
              c.disconnect();
            }
          } catch (Exception e) {
            if (!stop.get()) a.toast("네트워크 또는 저장 한도를 확인하세요");
          } finally {
            if (tmp != null) tmp.delete();
            a.organizer.ui(d::dismiss);
          }
        });
  }

  void listen(String name, Uri uri) {
    boolean online = "https".equals(uri.getScheme());
    if (online && !allowed()) {
      a.toast("Wi-Fi 연결을 확인하세요");
      return;
    }
    if (a.player != null) a.player.pause();
    ExoPlayer.Builder builder = new ExoPlayer.Builder(a);
    if (online)
      builder.setMediaSourceFactory(
          new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(a)
              .setDataSourceFactory(() -> new Bridge.Stream(this, uri)));
    ExoPlayer p = builder.build();
    p.setAudioAttributes(AudioAttributes.DEFAULT, true);
    p.setHandleAudioBecomingNoisy(true);
    LinearLayout box = a.column();
    TextView status = a.text("준비 중", 16, a.ink);
    box.addView(status);
    box.addView(
        a.button(
            "재생 / 일시정지",
            () -> {
              if (p.isPlaying()) p.pause();
              else {
                if (p.getPlaybackState() == Player.STATE_ENDED) p.seekTo(0);
                p.play();
              }
            }));
    SheetDialog d =
        new SheetDialog.Builder(a).setTitle(name).setView(box).setPositiveButton("종료", null).show();
    d.setOnDismissListener(x -> p.release());
    p.setMediaItem(MediaItem.fromUri(uri));
    p.prepare();
    p.play();
    status.post(
        new Runnable() {
          public void run() {
            if (!d.isShowing()) return;
            if (!a.visibleScreen
                || online && !allowed()
                || a.player != null && a.player.isPlaying()) {
              d.dismiss();
              return;
            }
            status.setText(
                p.getPlayerError() != null ? "재생 실패" : Library.time(p.getCurrentPosition()));
            status.postDelayed(this, 500);
          }
        });
  }
}
