package com.coolplayer.android;

import com.coolplayer.android.RemoteFiles.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Addresses, listings and transfers. Runs on a phone and on a desktop: no Android types. */
final class NetworkChecks {
  interface Check { void that(boolean ok, String name); }

  interface Work { void run() throws Exception; }

  static Problem problem(Work work) {
    try {
      work.run();
      return null;
    } catch (Exception e) {
      return RemoteFiles.failure(e).problem;
    }
  }

  static byte[] read(Body body) throws IOException {
    try (Body b = body) {
      return RemoteWeb.bytes(b.in, 50_000_000);
    }
  }

  static void addresses(Check check) throws Exception {
    check.that(RemoteFiles.address("https://nas.example.com/음악 폴더").toString()
        .equals("https://nas.example.com/%EC%9D%8C%EC%95%85%20%ED%8F%B4%EB%8D%94/"), "Korean folder name");
    check.that(RemoteFiles.address("\\\\NAS_HOME\\music\\앨범").getPath().equals("/music/앨범/"), "Windows style share");
    check.that(RemoteFiles.host(RemoteFiles.address("smb://my_nas:1445/music")).equals("my_nas")
        && RemoteFiles.port(RemoteFiles.address("smb://my_nas:1445/music"), 445) == 1445, "underscore host and port");
    check.that(RemoteFiles.host(RemoteFiles.address("http://[fe80::1]:8080/a")).equals("fe80::1"), "IPv6 host");
    check.that(RemoteFiles.address("https://a.b/100% live/").getPath().equals("/100% live/"), "lone percent sign");
    for (String bad : new String[] {"ftp://nas/a", "https://user:pw@nas/a", "https://nas/a?token=1", "https://nas/a#b",
        "https://nas/a/../b", "https://nas/%2e%2e/b", "nas/music", "https:///a", "file:///etc/passwd", "",
        "https://nas:99999/a", "https://nas/a%00b", "https://nas/a%5cb"})
      check.that(problem(() -> RemoteFiles.address(bad)) == Problem.ADDRESS, "refused address " + bad);

    URI folder = RemoteFiles.address("https://nas/dav/music/");
    check.that(RemoteFiles.child(folder, "/dav/music/a%20b.flac", false) != null, "child by path");
    check.that(RemoteFiles.child(folder, "https://nas/dav/music/Live/", true) != null, "child by address");
    for (String bad : new String[] {"/dav/other/a.mp3", "../a.mp3", "%2e%2e/a.mp3", "a/b.mp3", "a%2fb.mp3", "a%5cb.mp3",
        "https://evil/dav/music/a.mp3", "http://nas/dav/music/a.mp3", "//evil/a.mp3", "a.mp3?x=1", "a.mp3#x", "", ".",
        "https://nas:444/dav/music/a.mp3", "a%00.mp3"})
      check.that(RemoteFiles.child(folder, bad, false) == null, "refused link " + bad);
    check.that(RemoteFiles.at(folder, "/dav/music/a.mp3").toString().equals("https://nas/dav/music/a.mp3"), "stored path");
    for (String bad : new String[] {"/dav/%2e%2e/a", "/a?b", "@evil/a", ":81/a", "/a/../b", "//evil/a"})
      check.that(problem(() -> RemoteFiles.at(folder, bad)) == Problem.ADDRESS, "refused stored path " + bad);
    check.that(RemoteFiles.parent(URI.create("https://nas/dav/music/")).toString().equals("https://nas/dav/")
        && RemoteFiles.parent(URI.create("https://nas/dav/a.mp3")).toString().equals("https://nas/dav/"), "parent folder");

    List<String> names = new ArrayList<>(Arrays.asList("10 끝", "9 중간", "1 처음", "2 다음"));
    names.sort(RemoteFiles::natural);
    check.that(names.equals(Arrays.asList("1 처음", "2 다음", "9 중간", "10 끝")), "natural order");

    check.that(RemoteFiles.home(InetAddress.getByName("192.168.0.9")) && RemoteFiles.home(InetAddress.getByName("10.1.2.3"))
        && RemoteFiles.home(InetAddress.getByName("172.20.0.1")) && RemoteFiles.home(InetAddress.getByName("fd00::1"))
        && RemoteFiles.home(InetAddress.getByName("127.0.0.1")), "home addresses");
    check.that(!RemoteFiles.home(InetAddress.getByName("8.8.8.8")) && !RemoteFiles.home(InetAddress.getByName("172.32.0.1"))
        && !RemoteFiles.home(InetAddress.getByName("2001:db8::1")), "public addresses");

    String[] typed = {"192.168.0.2/music", "\\\\nas\\music", "https://nas.example.com/dav", "https://nas.example.com/a.m3u8"};
    int[] kinds = {0, 0, 1, 2};
    for (int i = 0; i < typed.length; i++) check.that(Nas.problem(typed[i], kinds[i]) == null, "accepted " + typed[i]);
    check.that(Nas.problem("192.168.0.2", 0) != null, "SMB needs a share");
    check.that(Nas.problem("http://8.8.8.8/dav", 1) != null, "public plain address refused at once");
    check.that(Nas.problem("http://192.168.0.2/dav", 1) == null, "home plain address reaches the warning");
    check.that(Nas.problem("http://192.168.0.2/a.m3u", 2) != null, "plain list refused");
  }

  static void names(Check check, File root) throws Exception {
    String login = "0123456789abcdef";
    File good = RemoteSaver.target(root, new RemoteSaver.Item(login, "/dav/%EC%9D%8C%EC%95%85/a%20b.mp3", 1, 0, ""));
    check.that(good.getPath().equals(new File(root, login + "/dav/음악/a b.mp3").getPath()), "readable file name");
    for (String bad : new String[] {"/a/%2e%2e/%2e%2e/%2e%2e/x.mp3", "/../x.mp3", "/a%5c..%5cx.mp3", "x.mp3", "/a//b.mp3"})
      check.that(problem(() -> RemoteSaver.target(root, new RemoteSaver.Item(login, bad, 1, 0, ""))) == Problem.ADDRESS,
          "refused target " + bad);
    check.that(problem(() -> RemoteSaver.target(root, new RemoteSaver.Item("../../x", "/a.mp3", 1, 0, ""))) == Problem.ADDRESS,
        "refused login folder");
    String odd = RemoteSaver.safeName("..hidden:?.mp3"), other = RemoteSaver.safeName("..hidden??.mp3");
    check.that(!odd.startsWith(".") && !odd.contains(":") && odd.endsWith(".mp3") && !odd.equals(other), "awkward names stay apart");
    StringBuilder longer = new StringBuilder();
    for (int i = 0; i < 200; i++) longer.append("가");
    String cut = RemoteSaver.safeName(longer + ".flac");
    check.that(cut.getBytes(StandardCharsets.UTF_8).length <= 200 && cut.endsWith(".flac"), "long name");
  }

  static void lists(Check check) throws Exception {
    URI base = URI.create("https://nas/list/all.m3u8");
    List<Entry> songs = RemoteWeb.playlist(base, "\ufeff#EXTM3U\n#EXTINF:120,첫 곡\na b.mp3\nhttps://nas/list/c.flac\n"
        + "https://evil/d.mp3\nhttps://nas:444/e.mp3\n../../f.mp3\nnotes.txt\ng.mp3?token=1\nhttp://nas/h.mp3\n");
    // Some systems drop the steps above the top folder, others keep them and the song is refused; both stay inside.
    songs.removeIf(song -> song.uri.getPath().equals("/f.mp3"));
    check.that(songs.size() == 2 && songs.get(0).name.equals("첫 곡") && songs.get(1).name.equals("c.flac"),
        "M3U keeps songs of the same server");
    check.that(problem(() -> RemoteWeb.playlist(base, "#EXTM3U\n#EXT-X-TARGETDURATION:6\na.mp3")) == Problem.LIST, "live list refused");
    check.that(problem(() -> RemoteWeb.playlist(base, "<html><body>Sign in</body></html>")) == Problem.LIST, "web page refused");
  }

  /** @param make opens the server with a user and a password. */
  interface Door { RemoteFiles open(URI root, String user, String password) throws Exception; }

  static void transfers(Check check, TestServer server, String scheme, Door door) throws Exception {
    byte[] song = TestServer.pattern(300_000), small = TestServer.pattern(900);
    server.files.clear();
    server.files.put("/dav/01%20A%20%26%20B.flac", song);
    server.files.put("/dav/2.mp3", small);
    server.files.put("/dav/10.mp3", small);
    server.files.put("/dav/2.lrc", "[00:01.00]가사".getBytes(StandardCharsets.UTF_8));
    server.files.put("/dav/cover.exe", small);
    server.files.put("/dav/Live/one.mp3", small);
    server.files.put("/dav/%EB%B9%88%20%ED%8F%B4%EB%8D%94/readme.md", small);
    URI root = URI.create(scheme + "://127.0.0.1:" + server.port() + "/dav/");
    try (RemoteFiles files = door.open(root, "listener", "correct horse")) {
      List<Entry> found = files.list(root);
      List<String> names = new ArrayList<>();
      for (Entry e : found) names.add(e.name);
      check.that(names.equals(Arrays.asList("Live", "빈 폴더", "01 A & B.flac", "2.lrc", "2.mp3", "10.mp3")),
          scheme + " folder listing " + names);
      check.that(found.get(2).size == song.length && found.get(2).modified > 0, scheme + " sizes and dates");
      check.that(files.list(found.get(1).uri).isEmpty(), scheme + " folder without songs");
      server.chunked = true;
      check.that(files.list(root).size() == 6, scheme + " chunked listing");
      server.chunked = false;
      URI uri = found.get(2).uri;
      check.that(Arrays.equals(read(files.open(uri, 0)), song), scheme + " whole file");
      for (long at : new long[] {1, 65_535, 299_999}) {
        Body b = files.open(uri, at);
        check.that(b.total == song.length && Arrays.equals(read(b), Arrays.copyOfRange(song, (int) at, song.length)),
            scheme + " range from " + at);
      }
      server.ranges = false;
      check.that(Arrays.equals(read(files.open(uri, 200_000)), Arrays.copyOfRange(song, 200_000, song.length)),
          scheme + " seek without range support");
      server.ranges = true;
      server.wrongRange = true;
      check.that(problem(() -> read(files.open(uri, 100))) == Problem.ANSWER, scheme + " wrong range refused");
      server.wrongRange = false;
      server.drops.set(1);
      check.that(problem(() -> read(files.open(uri, 0))) == Problem.DROPPED, scheme + " dropped connection");
      check.that(Arrays.equals(read(files.open(uri, 5000)), Arrays.copyOfRange(song, 5000, song.length)),
          scheme + " continue after the drop");
      check.that(problem(() -> files.open(root.resolve("none.mp3"), 0)) == Problem.MISSING, scheme + " missing file");
      check.that(problem(() -> files.list(root.resolve("none/"))) == Problem.MISSING, scheme + " missing folder");
      check.that(problem(() -> files.list(root.resolve("locked/"))) == Problem.DENIED, scheme + " folder without permission");
      check.that(problem(() -> files.list(root.resolve("moved/"))) == Problem.ANSWER, scheme + " redirect not followed");
      check.that(problem(() -> files.list(root.resolve("busy/"))) == Problem.SILENT, scheme + " busy server");
      check.that(problem(() -> files.open(URI.create(scheme + "://localhost:" + server.port() + "/dav/2.mp3"), 0))
          == Problem.ADDRESS, scheme + " sign-in is not sent to another host");
    }
    try (RemoteFiles files = door.open(root, "listener", "wrong")) {
      check.that(problem(() -> files.list(root)) == Problem.LOGIN, scheme + " wrong password");
      Failure f = RemoteFiles.failure(failure(() -> files.list(root)));
      check.that(!trace(f).contains("wrong") || !trace(f).contains("listener:"), scheme + " password not in the error");
    }
  }

  static Throwable failure(Work w) {
    try {
      w.run();
      return null;
    } catch (Exception e) {
      return e;
    }
  }

  static String trace(Throwable t) {
    StringWriter s = new StringWriter();
    t.printStackTrace(new PrintWriter(s));
    return s.toString();
  }

  static void unreachable(Check check, Door door) throws Exception {
    int port;
    try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      port = s.getLocalPort();
    }
    URI gone = URI.create("http://127.0.0.1:" + port + "/dav/");
    check.that(problem(() -> door.open(gone, "", "").list(gone)) == Problem.SILENT, "server that is switched off");
    URI open = URI.create("http://192.0.2.1/dav/");
    check.that(problem(() -> door.open(open, "", "").list(open)) == Problem.PLAIN, "plain HTTP never leaves the home network");
  }

  static void smb(Check check) throws Exception {
    Properties p = RemoteSmb.settings(true);
    check.that(p.getProperty("jcifs.smb.client.minVersion").equals("SMB202")
        && p.getProperty("jcifs.smb.client.maxVersion").equals("SMB311")
        && p.getProperty("jcifs.smb.client.signingEnforced").equals("true"), "SMB 2.0.2 to 3.1.1, signed first");
    check.that(hex(java.security.MessageDigest.getInstance("MD4", new SmbCrypto()).digest("abc".getBytes(StandardCharsets.US_ASCII)))
        .equals("a448017aaf21d8525fc10ae87aa6729d"), "MD4 test vector");
    javax.crypto.Mac mac = javax.crypto.Mac.getInstance("AESCMAC", new SmbCrypto());
    mac.init(new javax.crypto.spec.SecretKeySpec(bytes("2b7e151628aed2a6abf7158809cf4f3c"), "HMAC"));
    check.that(hex(mac.doFinal(bytes("6bc1bee22e409f96e93d7e117393172a"))).equals("070a16b46b4d4144f79bdd9dd04a287c"),
        "AES-CMAC test vector");
    check.that(RemoteSmb.location(URI.create("smb://nas/%EC%9D%8C%EC%95%85/a%23b.mp3")).equals("smb://nas/음악/a#b.mp3"),
        "SMB path without escapes");
    check.that(RemoteSmb.status(0xC000006d) == Problem.LOGIN && RemoteSmb.status(0xC0000022) == Problem.DENIED
        && RemoteSmb.status(0xC00000cc) == Problem.SHARE && RemoteSmb.status(0xC0000034) == Problem.MISSING, "SMB error words");
    // A server that only knows SMB1 answers the first packet with an SMB1 header.
    try (ServerSocket old = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
      Thread t = new Thread(() -> {
        while (!old.isClosed())
          try (Socket s = old.accept()) {
            byte[] header = new byte[4];
            new DataInputStream(s.getInputStream()).readFully(header);
            byte[] body = new byte[(header[2] & 255) << 8 | header[3] & 255];
            new DataInputStream(s.getInputStream()).readFully(body);
            byte[] reply = new byte[4 + 37];
            reply[3] = 37;
            System.arraycopy(new byte[] {(byte) 0xff, 'S', 'M', 'B', 0x72}, 0, reply, 4, 5);
            reply[13] = (byte) 0x88;
            System.arraycopy(body, 24, reply, 28, 8);
            reply[36] = 1;
            reply[37] = reply[38] = (byte) 0xff;
            s.getOutputStream().write(reply);
            s.getOutputStream().flush();
            Thread.sleep(200);
          } catch (Exception closed) {
            return;
          }
      });
      t.setDaemon(true);
      t.start();
      URI share = URI.create("smb://127.0.0.1:" + old.getLocalPort() + "/music/");
      try (RemoteSmb files = new RemoteSmb("me", "secret")) {
        Throwable e = failure(() -> files.list(share));
        check.that(e != null && RemoteFiles.failure(e).problem == Problem.OLD, "SMB1 server refused " + e);
      }
    }
    int port;
    try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      port = s.getLocalPort();
    }
    try (RemoteSmb files = new RemoteSmb("me", "secret")) {
      check.that(problem(() -> files.list(URI.create("smb://127.0.0.1:" + port + "/music/"))) == Problem.SILENT,
          "SMB server that is switched off");
    }
  }

  static String hex(byte[] b) {
    StringBuilder s = new StringBuilder();
    for (byte v : b) s.append(String.format("%02x", v & 255));
    return s.toString();
  }

  static byte[] bytes(String hex) {
    byte[] b = new byte[hex.length() / 2];
    for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
    return b;
  }
}
