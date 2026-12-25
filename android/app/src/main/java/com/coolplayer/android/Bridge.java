package com.coolplayer.android;

import android.net.Uri;
import androidx.media3.common.*;
import androidx.media3.datasource.*;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.*;
import javax.net.ssl.*;
import org.json.*;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class Bridge {
  final Studio s;

  Bridge(Studio studio) {
    s = studio;
  }

  /** Whether this phone has been linked with a Mac; its menus stay away until then. */
  static boolean paired(android.content.Context c) {
    return PlaylistLink.prefs(c).contains("pair") || !MacPair.saved(c).isEmpty();
  }

  static SSLSocketFactory trust(String pem) throws Exception {
    KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
    store.load(null, null);
    store.setCertificateEntry(
        "session",
        CertificateFactory.getInstance("X.509")
            .generateCertificate(
                new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII))));
    TrustManagerFactory f =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    f.init(store);
    SSLContext ctx = SSLContext.getInstance("TLS");
    ctx.init(null, f.getTrustManagers(), null);
    return ctx.getSocketFactory();
  }

  /** Everything a linked Mac can do. */
  void show(String raw) {
    MainActivity a = s.a;
    URL list;
    RemoteMusic music = new RemoteMusic(s);
    try {
      JSONObject data = MacPair.check(raw);
      list = MacPair.address(data.getString("url"));
      music.tls = trust(data.getString("certificate"));
    } catch (Exception e) {
      MacPair.prefs(a).edit().clear().apply();
      MacPair.connect(s);
      return;
    }
    Panel panel = new Panel(a, "Mac 무선 연결");
    panel.note(list.getHost() + " · " + a.tr("연결됨"));
    if (MacPair.prefs(a).getBoolean("sync", false)) {
      PlaylistLink.rows(s, panel, raw);
    } else {
      panel.section("Mac의 음악");
      row(panel, "music", "Mac 음악 듣기", "바로 듣거나 이 기기에 저장합니다", () -> music.open(list));
      row(panel, "play", "Mac 재생 조작", "이 휴대폰을 리모컨으로 씁니다", () -> remote(music, list));
      panel.section("재생목록과 곡 정보");
      row(panel, "export", "재생목록 보내기", "제목과 가수, 길이만 보냅니다", () ->
          s.pickList(n -> send(music, list, n, a.library.playlist(n))));
      row(panel, "download", "Mac 목록 받기", "보관함에 있는 같은 곡을 찾아 목록을 만듭니다", () -> receive(music, list, "exchange"));
      if (a.current() != null) {
        Track now = a.current();
        row(panel, "clock", "듣던 곳을 Mac으로 보내기", now.title, () -> send(music, list, now.title, Collections.singletonList(now)));
        row(panel, "wave", "Mac AI 분석 결과 받기", now.title, () -> receive(music, list, "studio"));
      }
    }
    panel.section("연결");
    row(panel, "search", "다른 Mac 연결", "새 QR 코드를 찍습니다", () -> MacPair.connect(s));
    row(panel, "close", "연결 끊기", "받은 목록은 그대로 둡니다", () -> MacPair.forget(s));
    panel.show();
  }

  static void row(Panel panel, String glyph, String title, String detail, Runnable run) {
    panel.view(new SheetRow(panel.a, glyph, title, detail, () -> { panel.dismiss(); run.run(); }).view);
  }

  private void receive(RemoteMusic music, URL list, String what) {
    boolean songs = what.equals("exchange");
    s.a.io.execute(() -> {
      try {
        HttpsURLConnection c = music.connection(new URL(list, what));
        try {
          int code = c.getResponseCode();
          if (code == 404) {
            s.a.toast(songs ? "Mac에서 보낼 목록을 정하지 않았습니다. --exchange 옵션으로 다시 켜세요"
                : "Mac에서 분석 결과를 공유하지 않았습니다. --studio 옵션으로 다시 켜세요");
            return;
          }
          if (code != 200) throw new IOException();
          String raw;
          try (InputStream in = c.getInputStream()) {
            raw = new String(Library.readBytes(in, 2000000), StandardCharsets.UTF_8);
          }
          s.a.organizer.ui(() -> {
            if (songs) Exchange.receive(s, raw);
            else StudioResult.open(s, s.a.current(), raw);
          });
        } finally {
          c.disconnect();
        }
      } catch (Exception e) {
        s.a.toast(LOST);
      }
    });
  }

  static final String LOST = "Mac과 연결되지 않습니다. Mac에서 연결을 다시 켜고 QR 코드를 새로 찍으세요";

  void remote(RemoteMusic music, URL list) {
    android.widget.LinearLayout box = s.a.column();
    String[] labels = Studio.parts("이전 곡|10초 뒤로|재생 · 일시정지|10초 앞으로|다음 곡");
    for (int j = 0; j < 5; j++) {
      String action = new String[] {"previous", "back", "toggle", "forward", "next"}[j];
      box.addView(
          s.a.button(
              labels[j],
              () ->
                  s.a.io.execute(
                      () -> {
                        try {
                          HttpsURLConnection c = music.connection(new URL(list, "remote"));
                          try {
                            c.setDoOutput(true);
                            c.setRequestMethod("POST");
                            byte[] b = action.getBytes(StandardCharsets.US_ASCII);
                            c.setFixedLengthStreamingMode(b.length);
                            try (OutputStream out = c.getOutputStream()) {
                              out.write(b);
                            }
                            if (c.getResponseCode() != 202) throw new IOException();
                          } finally {
                            c.disconnect();
                          }
                        } catch (Exception e) {
                          s.a.toast("Mac이 답하지 않습니다. --remote 옵션으로 켰는지 확인하세요");
                        }
                      })));
    }
    new SheetDialog.Builder(s.a)
        .setTitle("Mac 재생 조작")
        .setMessage("Mac 앱의 Android 메뉴에서 CoolPlayer-Control 파일을 한 번 열어 두어야 합니다.")
        .setView(box)
        .setNegativeButton("닫기", null)
        .show();
  }

  void send(RemoteMusic music, URL list, String name, List<Track> tracks) {
    s.menu(
        name + " · " + String.format(s.a.tr("%d곡"), tracks.size()),
        Studio.parts("제목 · 가수 · 길이 · 재생 위치 보내기|가사와 즐겨찾기도 함께 보내기"),
        i -> {
          try {
            byte[] raw =
                Exchange.encode(
                        name,
                        tracks,
                        s.a.current(),
                        s.a.player == null ? 0 : s.a.player.getCurrentPosition(),
                        i == 1)
                    .getBytes(StandardCharsets.UTF_8);
            s.a.io.execute(
                () -> {
                  try {
                    if (!music.allowed()) throw new IOException();
                    HttpsURLConnection c = music.connection(new URL(list, "exchange"));
                    try {
                      c.setDoOutput(true);
                      c.setRequestMethod("POST");
                      c.setFixedLengthStreamingMode(raw.length);
                      c.setRequestProperty("Content-Type", "application/json");
                      try (OutputStream out = c.getOutputStream()) {
                        out.write(raw);
                      }
                      if (c.getResponseCode() != 201) throw new IOException();
                      s.a.toast("Mac으로 보냈습니다");
                    } finally {
                      c.disconnect();
                    }
                  } catch (Exception e) {
                    s.a.toast("Mac이 받지 못했습니다. --receive 옵션으로 켰는지 확인하세요");
                  }
                });
          } catch (Exception e) {
            s.a.toast("목록 크기를 확인하세요");
          }
        });
  }

  static class Stream extends BaseDataSource {
    final RemoteMusic music;
    final Uri uri;
    HttpsURLConnection c;
    InputStream in;
    boolean started;

    Stream(RemoteMusic m, Uri uri) {
      super(true);
      this.music = m;
      this.uri = uri;
    }

    public Uri getUri() {
      return uri;
    }

    public long open(DataSpec spec) throws IOException {
      transferInitializing(spec);
      try {
        if (!spec.uri.equals(uri) || !music.allowed()) throw new IOException();
        c = music.connection(RemoteMusic.address(uri.toString()));
        if (spec.position > 0) c.setRequestProperty("Range", "bytes=" + spec.position + "-");
        int code = c.getResponseCode();
        if (code != (spec.position > 0 ? 206 : 200)) throw new IOException();
        in = c.getInputStream();
        started = true;
        transferStarted(spec);
        return c.getContentLengthLong();
      } catch (Exception e) {
        close();
        throw new IOException("스트리밍 연결 실패");
      }
    }

    public int read(byte[] data, int offset, int size) throws IOException {
      if (size == 0) return 0;
      int n = in.read(data, offset, size);
      if (n > 0) bytesTransferred(n);
      return n;
    }

    public void close() throws IOException {
      try {
        if (in != null) in.close();
      } finally {
        in = null;
        if (c != null) c.disconnect();
        c = null;
        if (started) {
          started = false;
          transferEnded();
        }
      }
    }
  }
}
