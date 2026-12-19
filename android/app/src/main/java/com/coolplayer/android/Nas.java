package com.coolplayer.android;

import android.net.Uri;
import android.util.Xml;
import android.widget.*;
import java.io.*;
import java.net.URI;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import jcifs.*;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.smb.*;
import okhttp3.*;
import org.xmlpull.v1.XmlPullParser;

/** Credentials and authenticated connections live only while navigating a NAS. */
final class Nas {
  final Studio s;
  final MainActivity a;
  final RemoteMusic remote;
  final OkHttpClient client =
      new OkHttpClient.Builder()
          .followRedirects(false)
          .followSslRedirects(false)
          .connectTimeout(8, TimeUnit.SECONDS)
          .readTimeout(20, TimeUnit.SECONDS)
          .build();
  String auth;
  CIFSContext smb;

  Nas(RemoteMusic r) {
    remote = r;
    s = r.s;
    a = s.a;
  }

  void login() {
    LinearLayout box = a.column();
    EditText[] input = new EditText[3];
    String[] hints = {
      "https://nas.example/music/ 또는 smb://192.168.0.2/share/", "사용자 이름 또는 도메인\\사용자", "암호"
    };
    for (int i = 0; i < 3; i++) {
      EditText v = input[i] = new EditText(a);
      v.setSingleLine(true);
      v.setHint(hints[i]);
      v.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
      if (i == 2)
        v.setInputType(
            android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
      box.addView(v);
    }
    SheetDialog d =
        new SheetDialog.Builder(a)
            .setTitle("WebDAV · SMB2")
            .setMessage("신뢰하는 서버에만 연결하세요. 암호는 저장하지 않습니다. SMB는 서명된 연결을 사용합니다.")
            .setView(box)
            .setPositiveButton(
                "연결",
                (dialog, w) -> {
                  String raw = input[0].getText().toString().trim(),
                      user = input[1].getText().toString().trim(),
                      pw = input[2].getText().toString();
                  input[2].setText("");
                  a.io.execute(
                      () -> {
                        try {
                          URI root = address(raw);
                          if (user.isEmpty() || pw.isEmpty() || !remote.allowed())
                            throw new IOException();
                          if (root.getScheme().equals("smb")) {
                            Properties p = new Properties();
                            p.setProperty("jcifs.smb.client.minVersion", "SMB202");
                            p.setProperty("jcifs.smb.client.maxVersion", "SMB210");
                            p.setProperty("jcifs.smb.client.ipcSigningEnforced", "true");
                            p.setProperty("jcifs.smb.client.signingEnforced", "true");
                            p.setProperty("jcifs.smb.client.dfs.disabled", "true");
                            p.setProperty("jcifs.smb.client.disablePlainTextPasswords", "true");
                            p.setProperty("jcifs.smb.client.connTimeout", "8000");
                            int cut = user.indexOf('\\');
                            smb =
                                new BaseContext(new PropertyConfiguration(p))
                                    .withCredentials(
                                        new NtlmPasswordAuthenticator(
                                            cut < 0 ? "" : user.substring(0, cut),
                                            user.substring(cut + 1),
                                            pw));
                          } else
                            auth =
                                okhttp3.Credentials.basic(
                                    user, pw, java.nio.charset.StandardCharsets.UTF_8);
                          browse(root);
                        } catch (Exception e) {
                          a.toast("서버 주소와 Wi-Fi, 로그인 정보를 확인하세요");
                        }
                      });
                })
            .setNegativeButton("취소", null)
            .show();
    d.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
  }

  static URI address(String raw) throws Exception {
    URI u = new URI((raw.endsWith("/") ? raw : raw + "/").replace(" ", "%20"));
    if (!("https".equals(u.getScheme()) || "smb".equals(u.getScheme()))
        || u.getHost() == null
        || u.getUserInfo() != null
        || u.getQuery() != null
        || u.getFragment() != null
        || u.getPath().contains("\\")
        || u.getPath().contains("/../")
        || ("smb".equals(u.getScheme()) && u.getPath().length() < 3)) throw new IOException();
    return u;
  }

  static URI child(URI root, String href, boolean folder) {
    try {
      URI u = root.resolve(href.replace(" ", "%20")).normalize();
      if (!root.getScheme().equals(u.getScheme())
          || !root.getRawAuthority().equalsIgnoreCase(u.getRawAuthority())
          || u.getRawQuery() != null
          || u.getRawFragment() != null
          || !u.getPath().startsWith(root.getPath())) return null;
      String name = u.getPath().substring(root.getPath().length()).replaceFirst("/$", "");
      if (name.isEmpty()
          || name.contains("/")
          || name.contains("\\")
          || name.equals("..")
          || name.equals(".")
          || name.indexOf('\0') >= 0) return null;
      if (folder) return address(u.toASCIIString());
      if (name.matches("(?i).+\\.(mp3|m4a|aac|wav|flac|ogg|opus|alac)")) return u;
    } catch (Exception ignored) {
    }
    return null;
  }

  static List<URI> parse(URI base, InputStream in) throws Exception {
    XmlPullParser x = Xml.newPullParser();
    x.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
    x.setInput(new ByteArrayInputStream(Library.readBytes(in, 4000000)), null);
    Set<URI> out = new LinkedHashSet<>();
    String path = null;
    boolean folder = false;
    for (int e = x.next(); e != XmlPullParser.END_DOCUMENT && out.size() < 2000; e = x.next()) {
      if (e == XmlPullParser.START_TAG) {
        if ("response".equals(x.getName())) {
          path = null;
          folder = false;
        }
        if ("href".equals(x.getName()) && path == null) path = x.nextText();
        if ("collection".equals(x.getName())) folder = true;
      } else if (e == XmlPullParser.END_TAG && "response".equals(x.getName()) && path != null) {
        URI item = child(base, path, folder);
        if (item != null) out.add(item);
      }
    }
    return new ArrayList<>(out);
  }

  Response dav(URI uri, boolean list) throws IOException {
    Request.Builder b =
        new Request.Builder().url(uri.toASCIIString()).header("Authorization", auth);
    if (list)
      b.header("Depth", "1")
          .method(
              "PROPFIND",
              RequestBody.create(
                  MediaType.get("application/xml"),
                  "<propfind xmlns=\"DAV:\"><prop><resourcetype/></prop></propfind>"));
    Response r = client.newCall(b.build()).execute();
    if (r.code() != (list ? 207 : 200) || r.body() == null) {
      r.close();
      throw new IOException();
    }
    return r;
  }

  static String title(URI uri) {
    String p = uri.getPath().replaceFirst("/$", "");
    return p.substring(p.lastIndexOf('/') + 1);
  }

  void browse(URI root) {
    a.io.execute(
        () -> {
          try {
            if (!remote.allowed()) throw new IOException();
            List<URI> list = new ArrayList<>();
            if (smb == null)
              try (Response r = dav(root, true)) {
                list.addAll(parse(root, r.body().byteStream()));
              }
            else
              try (SmbFile folder = new SmbFile(root.toASCIIString(), smb)) {
                for (SmbFile f : folder.listFiles())
                  try (SmbFile ignored = f) {
                    String name = f.getName().replaceFirst("/$", "");
                    URI item = child(root, Uri.encode(name), f.isDirectory());
                    if (item != null && list.size() < 2000) list.add(item);
                  }
              }
            a.organizer.ui(
                () -> {
                  if (list.isEmpty()) {
                    a.toast("열 수 있는 음악이나 폴더가 없습니다");
                    return;
                  }
                  s.menu(
                      root.getHost(),
                      list.stream()
                          .map(u -> (u.getPath().endsWith("/") ? "폴더 · " : "") + title(u))
                          .toArray(String[]::new),
                      i -> {
                        URI u = list.get(i);
                        if (u.getPath().endsWith("/")) browse(u);
                        else
                          s.menu(
                              title(u),
                              Studio.parts("임시 저장 후 재생|오프라인 보관함에 저장|목록으로 돌아가기"),
                              n -> {
                                if (n == 2) browse(root);
                                else download(u, n == 1);
                              });
                      });
                });
          } catch (Exception e) {
            a.toast("로그인, 공유 이름, 서버 인증서와 SMB2 서명 설정을 확인하세요");
          }
        });
  }

  void download(URI url, boolean pin) {
    AtomicBoolean stop = new AtomicBoolean();
    SheetDialog d =
        new SheetDialog.Builder(a)
            .setTitle("음악 가져오는 중")
            .setMessage(title(url))
            .setNegativeButton("취소", (x, w) -> stop.set(true))
            .show();
    d.setOnCancelListener(x -> stop.set(true));
    a.io.execute(
        () -> {
          File tmp = null;
          try {
            File dir = remote.folder(pin);
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException();
            tmp = File.createTempFile("nas-", ".part", dir);
            long limit = remote.config.getInt("gb", 5) * 1000000000L;
            if (!remote.allowed()) throw new IOException();
            try (Response r = smb == null ? dav(url, false) : null;
                SmbFile f = smb == null ? null : new SmbFile(url.toASCIIString(), smb);
                InputStream in = r == null ? f.getInputStream() : r.body().byteStream();
                OutputStream out = new FileOutputStream(tmp)) {
              long len = r == null ? f.length() : r.body().contentLength(), total = 0;
              if (len > limit) throw new IOException();
              byte[] b = new byte[65536];
              int n;
              while ((n = in.read(b)) != -1) {
                total += n;
                if (stop.get() || total > limit || !remote.allowed()) throw new IOException();
                out.write(b, 0, n);
              }
              if (total == 0
                  || len >= 0 && len != total
                  || remote.clean(limit - total) > limit - total) throw new IOException();
            }
            String name = title(url);
            File target = new File(dir, UUID.randomUUID() + name.substring(name.lastIndexOf('.')));
            if (stop.get() || !tmp.renameTo(target)) throw new IOException();
            remote.config.edit().putString("file." + target.getName(), name).apply();
            a.organizer.ui(
                () -> {
                  if (!pin && a.visibleScreen && !stop.get())
                    remote.listen(name, Uri.fromFile(target));
                  else a.toast("기기에 저장했습니다");
                });
          } catch (Exception e) {
            if (!stop.get()) a.toast("가져올 수 없습니다. 네트워크와 저장 한도를 확인하세요");
          } finally {
            if (tmp != null) tmp.delete();
            a.organizer.ui(d::dismiss);
          }
        });
  }
}
