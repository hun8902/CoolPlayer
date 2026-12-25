package com.coolplayer.android;

import android.content.*;
import android.graphics.Color;
import android.net.*;
import android.text.format.Formatter;
import android.view.*;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import com.coolplayer.android.RemoteLogins.Login;
import java.io.*;
import java.net.URL;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;

/** The list of music servers, their options, and the songs kept on the phone. */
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
    return n != null && RemoteLogins.local(n);
  }

  /** A row with its own menu, for things that can be changed or removed. */
  private void line(LinearLayout parent, String symbol, String title, String detail, Runnable open, Runnable more) {
    LinearLayout row = a.row();
    row.setPadding(a.dp(8), a.dp(8), a.dp(2), a.dp(8));
    row.setMinimumHeight(a.dp(60));
    row.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x337D98C4), null, a.shape(Color.WHITE, 14)));
    ImageView icon = new ImageView(a);
    icon.setImageDrawable(new PlayerGlyph(symbol, a.accent, a.dp(22)));
    icon.setScaleType(ImageView.ScaleType.CENTER);
    icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    row.addView(icon, new LinearLayout.LayoutParams(a.dp(36), a.dp(36)));
    LinearLayout labels = a.column();
    labels.setPadding(a.dp(10), 0, a.dp(6), 0);
    TextView name = a.text("", 15, a.ink), info = a.text("", 12, a.muted);
    name.setText(title);
    name.setMaxLines(2);
    info.setText(detail);
    info.setMaxLines(2);
    info.setPadding(0, a.dp(4), 0, 0);
    labels.addView(name);
    labels.addView(info);
    row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
    row.setClickable(true);
    row.setFocusable(true);
    row.setOnClickListener(v -> open.run());
    row.addView(a.icon("more", title + " " + a.tr("메뉴"), more));
    parent.addView(row);
  }

  void show() {
    LinearLayout box = a.column();
    SheetDialog[] sheet = new SheetDialog[1];
    Nas nas = new Nas(this);
    List<Login> logins = RemoteLogins.all(a);
    if (RemoteSaver.running()) {
      RemoteSaver.Progress p = RemoteSaver.progress;
      a.pages.row(box, "download", "기기에 저장하는 중", (p.done + p.failed) + " / " + p.total, a.accent, () -> Nas.saving(a));
      a.space(box, 12);
    }
    if (logins.isEmpty()) {
      TextView hint = a.text("집에 있는 NAS나 음악 서버를 추가하면 그 안의 곡을 이 앱에서 바로 듣고, 기기에 저장할 수 있습니다.", 14, a.muted);
      hint.setLineSpacing(a.dp(3), 1);
      hint.setPadding(a.dp(4), 0, a.dp(4), a.dp(14));
      box.addView(hint);
    }
    for (Login l : logins)
      line(box, "link", l.name, l.kind() + " · " + Nas.readable(l.address), () -> {
        sheet[0].dismiss();
        new RemoteBrowser(nas, l).show();
      }, () -> s.menu(l.name, Studio.parts("열기|연결 정보 편집|서버 삭제"), Studio.parts("folder|edit|trash"), i -> {
        sheet[0].dismiss();
        if (i == 0) new RemoteBrowser(nas, l).show();
        else if (i == 1) nas.edit(l, null, null);
        else {
          RemoteLogins.remove(a, l);
          a.undo.show(String.format(a.tr("%s 서버를 지웠습니다"), l.name), () -> RemoteLogins.restore(a, l));
        }
      }));
    a.space(box, 6);
    LinearLayout more = a.pages.card();
    a.pages.row(more, "add", "서버 추가", "NAS, WebDAV, 음악 목록", a.accent, () -> {
      sheet[0].dismiss();
      nas.login();
    });
    a.pages.row(more, "download", "기기에 저장한 곡", "네트워크 없이 들을 수 있는 곡", a.accent, () -> {
      sheet[0].dismiss();
      offline();
    });
    List<RemoteSaver.Item> left = RemoteSaver.running() ? Collections.emptyList() : RemoteSaver.unfinished(a);
    if (!left.isEmpty())
      a.pages.row(more, "history", "중단된 저장 이어받기", String.format(a.tr("노래 %d곡"), left.size()), a.accent, () ->
          s.menu("중단된 저장 이어받기", Studio.parts("이어받기|남은 저장 목록 비우기"), Studio.parts("download|trash"), i -> {
            sheet[0].dismiss();
            if (i == 0) RemoteSaver.begin(a, left);
            else RemoteLogins.work.execute(() -> RemoteSaver.forget(a));
          }));
    a.pages.row(more, "settings", "연결 설정", config.getBoolean("wifi", true) ? "Wi-Fi에서만 연결" : "모든 네트워크에서 연결",
        a.accent, this::options);
    box.addView(more);
    sheet[0] = new SheetDialog.Builder(a).setTitle("음악 서버").setView(box).show();
  }

  void options() {
    int[] sizes = {1, 5, 10, 30, 100};
    int now = config.getInt("gb", 5), at = 1;
    for (int i = 0; i < sizes.length; i++) if (sizes[i] == now) at = i;
    new Panel(a, "연결 설정")
        .toggle("Wi-Fi에서만 연결", config.getBoolean("wifi", true), on -> config.edit().putBoolean("wifi", on).apply())
        .note("끄면 모바일 데이터로도 재생하고 저장합니다. 데이터 요금이 나올 수 있습니다.")
        .choice("기기에 저장할 수 있는 크기", Studio.parts("1 GB|5 GB|10 GB|30 GB|100 GB"), at,
            i -> config.edit().putInt("gb", sizes[i]).apply())
        .show();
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

  /** A list from a paired Mac. Its certificate is used for this visit only. */
  void open(URL url) {
    RemoteLogins.SSLSocketFactoryPair trust = null;
    if (tls != null)
      try {
        javax.net.ssl.TrustManagerFactory f = javax.net.ssl.TrustManagerFactory.getInstance(
            javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
        f.init((java.security.KeyStore) null);
        // The socket factory decides what is trusted. OkHttp wants a manager for sorting chains.
        trust = new RemoteLogins.SSLSocketFactoryPair(tls, (javax.net.ssl.X509TrustManager) f.getTrustManagers()[0]);
      } catch (java.security.GeneralSecurityException e) {
        a.toast(RemoteFiles.Problem.CERTIFICATE.words);
        return;
      }
    new RemoteBrowser(new Nas(this), RemoteLogins.temporary(a, a.tr("Mac 음악"), url.toString(), trust)).show();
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

  private static void collect(File at, List<File> out) {
    File[] list = at.listFiles();
    if (list == null) return;
    for (File f : list)
      if (f.isDirectory()) collect(f, out);
      else if (!f.getName().endsWith(".part")) out.add(f);
  }

  private String title(File f, Track t) {
    return t != null ? t.title : RemoteTracks.stem(config.getString("file." + f.getName(), f.getName()));
  }

  /** Everything saved from a server, whether or not the library still lists it. */
  void offline() {
    RemoteLogins.work.execute(() -> {
      List<File> songs = new ArrayList<>();
      collect(folder(true), songs);
      songs.addAll(files(false));
      long bytes = RemoteSaver.used(folder(true));
      a.organizer.ui(() -> offline(songs, bytes));
    });
  }

  private void offline(List<File> songs, long bytes) {
    LinearLayout box = a.column();
    SheetDialog[] sheet = new SheetDialog[1];
    Map<File, Track> known = new HashMap<>();
    List<File> outside = new ArrayList<>(), shown = new ArrayList<>(songs);
    for (File f : songs) {
      Track t = a.library.byDocument(Uri.fromFile(f).toString());
      if (t == null) outside.add(f);
      else known.put(f, t);
    }
    songs.sort((x, y) -> RemoteFiles.natural(title(x, known.get(x)), title(y, known.get(y))));
    shown.clear();
    shown.addAll(songs);
    TextView count = a.text("", 13, a.muted);
    count.setText(String.format(a.tr("노래 %d곡"), songs.size()) + " · " + Formatter.formatShortFileSize(a, bytes)
        + " / " + config.getInt("gb", 5) + " GB");
    count.setPadding(a.dp(4), 0, a.dp(4), a.dp(10));
    if (songs.isEmpty()) {
      TextView empty = a.text("저장한 곡이 없습니다. 서버의 폴더를 열고 ‘저장’을 누르면 여기에 모입니다.", 14, a.muted);
      empty.setLineSpacing(a.dp(3), 1);
      box.addView(empty);
      new SheetDialog.Builder(a).setTitle("기기에 저장한 곡").setView(box).show();
      return;
    }
    box.addView(count);
    if (!outside.isEmpty()) {
      TextView add = a.button("보관함에 없는 곡 모두 추가", () -> {
        sheet[0].dismiss();
        RemoteSaver.adopt(a, outside, this::offline);
      });
      box.addView(add, new LinearLayout.LayoutParams(-1, -2));
      a.space(box, 10);
    }
    BaseAdapter rows = new BaseAdapter() {
      @Override public int getCount() { return shown.size(); }
      @Override public File getItem(int i) { return shown.get(i); }
      @Override public long getItemId(int i) { return i; }
      @Override public View getView(int i, View old, ViewGroup parent) {
        File f = shown.get(i);
        Track t = known.get(f);
        LinearLayout holder = a.column();
        line(holder, "music", title(f, t), (t == null ? a.tr("보관함에 없음") : t.artist) + " · "
            + Formatter.formatShortFileSize(a, f.length()), () -> {
              if (t != null) a.play(Collections.singletonList(t), 0);
              else saved(f, null, sheet[0]);
            }, () -> saved(f, t, sheet[0]));
        return holder;
      }
    };
    a.pages.search(box, "저장한 곡 검색", "", value -> {
      String term = Studio.compact(value);
      shown.clear();
      for (File f : songs) {
        Track t = known.get(f);
        if (Studio.compact(title(f, t) + (t == null ? "" : t.artist + t.album)).contains(term)) shown.add(f);
      }
      rows.notifyDataSetChanged();
    });
    a.space(box, 8);
    ListView list = new ListView(a);
    list.setDivider(null);
    list.setItemsCanFocus(true);
    list.setAdapter(rows);
    box.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    sheet[0] = new SheetDialog.Builder(a).setTitle("기기에 저장한 곡").setFlexibleView(box).show();
  }

  private void saved(File f, Track t, SheetDialog sheet) {
    String title = title(f, t);
    s.menu(title, Studio.parts(t == null ? "보관함에 추가|파일로 내보내기|저장한 파일 삭제" : "재생|파일로 내보내기|저장한 파일 삭제"),
        Studio.parts((t == null ? "add" : "play") + "|export|trash"), i -> {
      if (i == 0 && t != null) a.play(Collections.singletonList(t), 0);
      else if (i == 0) {
        sheet.dismiss();
        RemoteSaver.adopt(a, Collections.singletonList(f), this::offline);
      } else if (i == 1) export(f, title);
      else s.confirm("저장한 파일 삭제", title + "\n\n" + a.tr("기기에서 지우고 보관함에서도 뺍니다. 서버의 원본은 그대로 있습니다."), "삭제", () -> {
        sheet.dismiss();
        delete(f, t);
      });
    });
  }

  private void export(File f, String title) {
    String ext = f.getName().substring(Math.max(0, f.getName().lastIndexOf('.')));
    s.exportOffline = f;
    a.startActivityForResult(
        new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(ext.equalsIgnoreCase(".mp3") ? "audio/mpeg"
                : ext.equalsIgnoreCase(".m4a") ? "audio/mp4" : "audio/" + ext.replace(".", ""))
            .putExtra(Intent.EXTRA_TITLE, title.endsWith(ext) ? title : title + ext),
        309);
  }

  private void delete(File f, Track t) {
    if (!f.delete()) {
      a.toast("파일을 지우지 못했습니다");
      return;
    }
    config.edit().remove("file." + f.getName()).apply();
    if (t != null) {
      Set<String> gone = Collections.singleton(t.id);
      a.library.tracks.removeIf(x -> x.id.equals(t.id));
      for (List<String> ids : a.library.playlists.values()) ids.removeAll(gone);
      PlaybackService.removeDeleted(gone);
      LibraryStore.get(a).irreversible();
      a.library.save();
      a.render();
    }
    a.toast("저장한 파일을 지웠습니다");
    offline();
  }
}
