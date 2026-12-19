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

  void pair() {
    s.readText(
        value -> {
          try {
            JSONObject data = new JSONObject(value);
            if (!"coolplayer.pair.1".equals(data.getString("schema"))) throw new IOException();
            URL list = RemoteMusic.address(data.getString("url"));
            String host = list.getHost();
            if (!host.matches("(?:192\\.168\\.|10\\.|172\\.(?:1[6-9]|2\\d|3[01])\\.)[0-9.]+")
                || !list.getPath().matches("/[A-Za-z0-9_-]{43}/list\\.m3u"))
              throw new IOException();
            String cert = data.getString("certificate");
            if (cert.length() > 8192) throw new IOException();
            SSLSocketFactory tls = trust(cert);
            URL exchange = new URL(list, "exchange");
            s.confirm(
                "내 Mac 연결 · " + host,
                "직접 만든 페어링 파일인지 확인하세요. 이 연결에만 파일의 인증서를 사용합니다.",
                () -> {
                  if (data.optBoolean("sync")) {
                    PlaylistLink.enable(s, value);
                    return;
                  }
                  RemoteMusic music = new RemoteMusic(s);
                  music.tls = tls;
                  s.menu(
                      host,
                      Studio.parts(
                          "음악 탐색 · 저장|Mac 교환 목록 받기|재생목록 보내기|현재 곡과 위치 보내기|현재 곡의 AI 분석 결과 받기|Mac"
                              + " 리모컨"),
                      i -> {
                        if (i == 5) remote(music, list);
                        if (i == 0) music.open(list);
                        if (i == 1 || i == 4)
                          s.a.io.execute(
                              () -> {
                                try {
                                  HttpsURLConnection c =
                                      music.connect(i == 1 ? exchange : new URL(list, "studio"));
                                  try (InputStream in = c.getInputStream()) {
                                    String raw =
                                        new String(
                                            Library.readBytes(in, 2000000), StandardCharsets.UTF_8);
                                    s.a.organizer.ui(
                                        () -> {
                                          if (i == 1) Exchange.receive(s, raw);
                                          else StudioResult.open(s, s.a.current(), raw);
                                        });
                                  } finally {
                                    c.disconnect();
                                  }
                                } catch (Exception e) {
                                  s.a.toast("Mac에서 교환 파일을 지정했는지 확인하세요");
                                }
                              });
                        if (i == 2)
                          s.pickList(n -> send(music, exchange, n, s.a.library.playlist(n)));
                        if (i == 3 && s.a.current() != null)
                          send(
                              music,
                              exchange,
                              s.a.current().title,
                              Collections.singletonList(s.a.current()));
                      });
                });
          } catch (Exception ex) {
            s.a.toast("Mac 페어링 파일을 확인하세요");
          }
        });
  }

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
                          s.a.toast("Mac 리모컨과 연결을 확인하세요");
                        }
                      })));
    }
    new SheetDialog.Builder(s.a)
        .setTitle("Mac 리모컨")
        .setMessage("Mac의 Android 메뉴에서 Control 파일을 연결하세요.")
        .setView(box)
        .setNegativeButton("닫기", null)
        .show();
  }

  void send(RemoteMusic music, URL exchange, String name, List<Track> tracks) {
    s.menu(
        exchange.getHost() + " · " + tracks.size() + "곡 전송",
        Studio.parts("제목 · 가수 · 길이 · 재생 위치 보내기|가사와 즐겨찾기도 보내기"),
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
                    HttpsURLConnection c = music.connection(exchange);
                    try {
                      c.setDoOutput(true);
                      c.setRequestMethod("POST");
                      c.setFixedLengthStreamingMode(raw.length);
                      c.setRequestProperty("Content-Type", "application/json");
                      try (OutputStream out = c.getOutputStream()) {
                        out.write(raw);
                      }
                      if (c.getResponseCode() != 201) throw new IOException();
                      s.a.toast("Mac 수신 폴더에 저장했습니다");
                    } finally {
                      c.disconnect();
                    }
                  } catch (Exception e) {
                    s.a.toast("Mac 수신 옵션과 Wi-Fi 연결을 확인하세요");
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
