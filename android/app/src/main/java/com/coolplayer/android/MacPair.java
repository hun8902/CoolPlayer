package com.coolplayer.android;

import android.annotation.SuppressLint;
import android.content.*;
import android.net.Uri;
import android.util.Base64;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.*;
import java.util.Locale;
import javax.net.ssl.*;
import org.json.JSONObject;

/** Links this phone with the owner's Mac: a QR code, the link inside it, or the connection file. */
final class MacPair {
  static final String SCHEMA = "coolplayer.pair.1";
  /** Without the list option a Mac shares for one hour and then forgets the address. */
  private static final long HOUR = 3_600_000;

  static SharedPreferences prefs(Context c) { return c.getSharedPreferences("mac", 0); }

  /** The saved link, or nothing once the Mac has certainly stopped sharing. */
  static String saved(Context c) {
    SharedPreferences p = prefs(c);
    String raw = p.getString("pair", "");
    if (raw.isEmpty() || p.getBoolean("sync", false)) return raw;
    long age = System.currentTimeMillis() - p.getLong("at", 0);
    if (age >= 0 && age < HOUR) return raw;
    p.edit().clear().apply();
    return "";
  }

  static boolean link(Uri uri) {
    return uri != null && "coolplayer".equals(uri.getScheme()) && "pair".equals(uri.getHost());
  }

  /** Only addresses inside a home network, with the long random folder the Mac makes. */
  static URL address(String text) throws Exception {
    URL list = RemoteMusic.address(text);
    if (!list.getHost().matches("(?:192\\.168\\.|10\\.|172\\.(?:1[6-9]|2\\d|3[01])\\.)[0-9.]+")
        || !list.getPath().matches("/[A-Za-z0-9_-]{43}/list\\.m3u")) throw new IOException();
    return list;
  }

  static JSONObject check(String raw) throws Exception {
    JSONObject data = new JSONObject(raw);
    if (!SCHEMA.equals(data.getString("schema"))) throw new IOException();
    address(data.getString("url"));
    String certificate = data.getString("certificate");
    if (certificate.length() > 8192) throw new IOException();
    Bridge.trust(certificate);
    return data;
  }

  /**
   * A code is too small for a certificate, so it carries the certificate's fingerprint. The Mac is asked
   * for the certificate itself, and any other one ends the connection before anything is sent.
   */
  static String fetch(Uri link) throws Exception {
    if (!link(link)) throw new IOException();
    String place = link.getQueryParameter("u"), print = link.getQueryParameter("f");
    if (place == null || print == null || !print.matches("[A-Za-z0-9_-]{43}")) throw new IOException();
    URL list = address("https://" + place + "/list.m3u");
    byte[] wanted = Base64.decode(print, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    X509Certificate got = certificate(list, wanted);
    String pem = "-----BEGIN CERTIFICATE-----\n" + Base64.encodeToString(got.getEncoded(), Base64.DEFAULT)
        + "-----END CERTIFICATE-----\n";
    return new JSONObject().put("schema", SCHEMA).put("url", list.toString()).put("certificate", pem)
        .put("sync", "1".equals(link.getQueryParameter("s")))
        .put("app", "1".equals(link.getQueryParameter("a"))).toString();
  }

  @SuppressLint("CustomX509TrustManager")
  private static X509Certificate certificate(URL list, byte[] wanted) throws Exception {
    X509TrustManager only = new X509TrustManager() {
      public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
        throw new CertificateException();
      }

      public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
        try {
          if (chain.length == 0
              || !MessageDigest.isEqual(wanted, MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded())))
            throw new CertificateException("Another certificate");
        } catch (java.security.NoSuchAlgorithmException e) {
          throw new CertificateException(e);
        }
      }

      public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    };
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(null, new TrustManager[] {only}, new SecureRandom());
    try (Socket plain = new Socket()) {
      plain.connect(new InetSocketAddress(list.getHost(), list.getPort() < 0 ? 443 : list.getPort()), 6000);
      plain.setSoTimeout(6000);
      try (SSLSocket socket = (SSLSocket) context.getSocketFactory()
          .createSocket(plain, list.getHost(), plain.getPort(), true)) {
        socket.startHandshake();
        return (X509Certificate) socket.getSession().getPeerCertificates()[0];
      }
    }
  }

  static void show(Studio s) {
    String raw = saved(s.a);
    if (raw.isEmpty()) connect(s);
    else new Bridge(s).show(raw);
  }

  static void connect(Studio s) {
    Panel panel = new Panel(s.a, "Mac 무선 연결");
    panel.note("1. Mac과 휴대폰을 같은 Wi-Fi에 연결하세요.\n2. Mac에서 Cool Player를 열고 화면 위 메뉴의 휴대폰 → 휴대폰 연결을 켜세요.\n3. Mac 화면에 나온 QR 코드를 찍으세요.");
    panel.view(new SheetRow(s.a, "search", "QR 코드 찍기", "카메라 화면은 이 앱에 저장되지 않습니다", () -> {
      panel.dismiss();
      scan(s);
    }).view);
    panel.view(new SheetRow(s.a, "folder", "연결 파일 열기", "QR 코드를 찍을 수 없을 때 CoolPlayer-Pair 파일을 고릅니다", () -> {
      panel.dismiss();
      s.readText(text -> {
        try {
          found(s, check(text));
        } catch (Exception e) {
          s.a.toast("Mac에서 만든 연결 파일이 아닙니다");
        }
      });
    }).view);
    panel.show();
  }

  private static void scan(Studio s) {
    MainActivity a = s.a;
    try {
      com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions options =
          new com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
              .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).enableAutoZoom().build();
      com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(a, options).startScan()
          .addOnSuccessListener(code -> {
            Uri uri = Uri.parse(code.getRawValue() == null ? "" : code.getRawValue());
            if (link(uri)) open(s, uri);
            else a.toast("Cool Player Mac 연결 코드가 아닙니다");
          })
          .addOnFailureListener(e -> {
            android.util.Log.w("CoolPlayer", "Scanner unavailable", e);
            a.toast("QR 코드 화면을 열 수 없습니다. 휴대폰 카메라 앱으로 찍거나 연결 파일을 여세요");
          });
    } catch (RuntimeException e) {
      a.toast("QR 코드 화면을 열 수 없습니다. 휴대폰 카메라 앱으로 찍거나 연결 파일을 여세요");
    }
  }

  /** From the scanner here or from the camera app, which opens the link by itself. */
  static void open(Studio s, Uri link) {
    MainActivity a = s.a;
    a.toast("Mac을 확인하는 중입니다");
    new Thread(() -> {
      try {
        JSONObject data = check(fetch(link));
        a.organizer.ui(() -> found(s, data));
      } catch (Exception e) {
        a.toast(e instanceof SSLException ? "QR 코드와 다른 기기가 응답했습니다. Mac에서 새 코드를 만드세요"
            : "Mac을 찾지 못했습니다. 같은 Wi-Fi인지 확인하고 Mac에서 새 코드를 만드세요");
      }
    }, "mac-pair").start();
  }

  private static void found(Studio s, JSONObject data) {
    String raw = data.toString(), host;
    try {
      host = address(data.getString("url")).getHost();
    } catch (Exception e) {
      return;
    }
    boolean sync = data.optBoolean("sync"), app = data.optBoolean("app");
    s.confirm("이 Mac에 연결할까요?",
        host + "\n" + s.a.tr("내 Mac에서 직접 만든 코드나 파일일 때만 연결하세요."), "연결", () -> {
          prefs(s.a).edit().putString("pair", raw).putBoolean("sync", sync).putLong("at", System.currentTimeMillis()).apply();
          if (PlaylistLink.prefs(s.a).contains("pair")) PlaylistLink.prefs(s.a).edit().putString("pair", raw).apply();
          if (sync && !app) PlaylistLink.enable(s, raw);
          else new Bridge(s).show(raw);
          s.a.render();
        });
  }

  static void forget(Studio s) {
    prefs(s.a).edit().clear().apply();
    PlaylistLink.stop(s.a);
    s.a.toast("Mac 연결을 끊었습니다. 받은 목록은 그대로 있습니다");
    s.a.render();
  }

  /** The text for a code, as the Mac writes it. */
  static String code(String host, int port, String token, byte[] certificate, boolean sync) throws Exception {
    return String.format(Locale.ROOT, "coolplayer://pair?u=%s:%d/%s&f=%s&s=%d", host, port, token,
        Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(certificate),
            Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP), sync ? 1 : 0);
  }
}
