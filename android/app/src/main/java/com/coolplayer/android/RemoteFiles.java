package com.coolplayer.android;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Folders and songs on one server, whatever it speaks. There are no Android types here, so the
 * address rules and the transfers can be checked on a desktop as well.
 */
abstract class RemoteFiles implements Closeable {
  /** What went wrong, in words the listener can act on. */
  enum Problem {
    OFFLINE("네트워크에 연결되어 있지 않습니다. 연결한 뒤 다시 시도해 주세요.", false),
    WIFI("Wi-Fi에 연결되어 있지 않습니다. Wi-Fi에 연결하거나 ‘Wi-Fi에서만 연결’을 꺼 주세요.", false),
    HOST("서버를 찾을 수 없습니다. 주소를 확인해 주세요.", false),
    SILENT("서버가 응답하지 않습니다. 서버가 켜져 있고 같은 네트워크에 있는지 확인해 주세요.", true),
    DROPPED("서버와 연결이 끊겼습니다. 네트워크를 확인하고 다시 시도해 주세요.", true),
    LOGIN("사용자 이름이나 암호가 맞지 않습니다. 연결 정보를 다시 확인해 주세요.", false),
    PASSWORD("이 서버의 암호를 다시 입력해 주세요.", false),
    DENIED("이 폴더나 파일을 열 권한이 없습니다. 서버의 공유 권한을 확인해 주세요.", false),
    SHARE("공유 폴더를 찾을 수 없습니다. 주소에 적은 공유 폴더 이름을 확인해 주세요.", false),
    MISSING("서버에 파일이나 폴더가 없습니다. 옮기거나 지웠는지 확인해 주세요.", false),
    CERTIFICATE("서버의 보안 인증서를 확인할 수 없습니다. 서버에 올바른 인증서를 설치하거나 SMB로 연결해 주세요.", false),
    OLD("이 서버는 보안에 취약한 SMB1만 지원합니다. 서버 설정에서 SMB2 이상을 켜 주세요.", false),
    SEALED("서버가 SMB 암호화를 요구해 연결할 수 없습니다. 서버의 SMB 암호화를 ‘자동’으로 바꾸거나 WebDAV로 연결해 주세요.", false),
    PLAIN("암호화되지 않은 http 주소는 집 안 네트워크의 서버에만 연결할 수 있습니다. https 주소를 사용해 주세요.", false),
    ADDRESS("서버 주소를 확인해 주세요.", false),
    LIST("음악 목록이 아닙니다. 같은 서버의 곡이 들어 있는 M3U 주소인지 확인해 주세요.", false),
    FORGOTTEN("등록되지 않은 서버의 곡입니다. 음악 서버에서 다시 연결해 주세요.", false),
    ANSWER("서버가 예상과 다른 응답을 보냈습니다. 주소와 연결 방식을 확인해 주세요.", false);

    final String words;
    final boolean retry;

    Problem(String words, boolean retry) {
      this.words = words;
      this.retry = retry;
    }
  }

  static final class Failure extends IOException {
    final Problem problem;

    Failure(Problem p) { this(p, null); }

    Failure(Problem p, Throwable cause) {
      super(p.words, cause);
      problem = p;
    }
  }

  static final class Entry {
    final URI uri;
    final String name;
    final boolean folder;
    final long size, modified;

    Entry(URI uri, String name, boolean folder, long size, long modified) {
      this.uri = uri;
      this.name = name;
      this.folder = folder;
      this.size = size;
      this.modified = modified;
    }

    String extension() { return RemoteFiles.extension(uri.getPath()); }
  }

  /** An open file from the asked position on. {@code total} is the size of the whole file, or -1. */
  static final class Body implements Closeable {
    final InputStream in;
    final long total;
    private final Closeable owner;

    Body(InputStream in, long total, Closeable owner) {
      this.in = in;
      this.total = total;
      this.owner = owner;
    }

    @Override public void close() throws IOException {
      try {
        in.close();
      } finally {
        if (owner != null) owner.close();
      }
    }
  }

  static final int MOST = 5000;

  /** Folders first, then songs and lyric files. */
  abstract List<Entry> list(URI folder) throws IOException;

  abstract Body open(URI file, long from) throws IOException;

  @Override public void close() {}

  static String extension(String name) {
    int dot = name.lastIndexOf('.');
    return dot < 0 || dot < name.lastIndexOf('/') ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
  }

  static boolean song(String name) {
    return name.matches("(?is).+\\.(mp3|m4a|aac|wav|flac|ogg|opus|alac|aif|aiff)");
  }

  static boolean words(String name) { return name.matches("(?is).+\\.(lrc|txt)"); }

  /** Host and port, allowing the underscores java.net.URI refuses but home servers use. */
  static String host(URI u) {
    String authority = u.getRawAuthority();
    if (authority == null) return "";
    if (authority.startsWith("[")) return authority.replaceFirst("\\](:\\d{1,5})?$", "").substring(1);
    return authority.replaceFirst(":\\d{1,5}$", "");
  }

  static int port(URI u, int fallback) {
    String authority = u.getRawAuthority();
    if (authority == null || !authority.matches(".*[^:]:\\d{1,5}$|\\[.*\\]:\\d{1,5}$")) return fallback;
    return Integer.parseInt(authority.substring(authority.lastIndexOf(':') + 1));
  }

  /** Percent-escapes what a URI cannot hold and leaves existing escapes alone. */
  static String quote(String raw) {
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < raw.length(); ) {
      int c = raw.codePointAt(i);
      int width = Character.charCount(c);
      if (c == '%' && i + 2 < raw.length()
          && Character.digit(raw.charAt(i + 1), 16) >= 0 && Character.digit(raw.charAt(i + 2), 16) >= 0
          || c < 128 && (Character.isLetterOrDigit(c) || "-._~!$&'()*+,;=:@/?#".indexOf(c) >= 0))
        out.appendCodePoint(c);
      else
        for (byte b : raw.substring(i, i + width).getBytes(StandardCharsets.UTF_8))
          out.append(String.format(Locale.ROOT, "%%%02X", b & 255));
      i += width;
    }
    return out.toString();
  }

  /** One path segment, with every special character escaped. */
  static String segment(String name) {
    StringBuilder out = new StringBuilder();
    for (byte b : name.getBytes(StandardCharsets.UTF_8)) {
      int c = b & 255;
      if (c < 128 && (Character.isLetterOrDigit(c) || "-._~".indexOf(c) >= 0)) out.append((char) c);
      else out.append(String.format(Locale.ROOT, "%%%02X", c));
    }
    return out.toString();
  }

  /** No way up, no hidden separators and nothing a server could read as something else. */
  static boolean safePath(String decoded) {
    if (decoded == null || !decoded.startsWith("/") || decoded.contains("//")) return false;
    for (String part : decoded.split("/", -1)) if (part.equals("..") || part.equals(".")) return false;
    for (int i = 0; i < decoded.length(); i++)
      if (decoded.charAt(i) == '\\' || decoded.charAt(i) < 32 || decoded.charAt(i) == 127) return false;
    return true;
  }

  /** Checks a server address the listener typed. {@code \\nas\music} is understood as well. */
  static URI address(String typed) throws Failure {
    String raw = typed.trim();
    if (raw.startsWith("\\\\")) raw = "smb://" + raw.substring(2).replace('\\', '/');
    int mark = raw.indexOf("://");
    if (mark < 1 || raw.indexOf('\\') >= 0) throw new Failure(Problem.ADDRESS);
    String scheme = raw.substring(0, mark).toLowerCase(Locale.ROOT);
    boolean list = scheme.equals("https") && raw.matches("(?i).+\\.m3u8?");
    if (!list && !raw.endsWith("/")) raw += "/";
    try {
      String rest = raw.substring(mark + 3);
      int slash = rest.indexOf('/');
      if (slash < 0) throw new Failure(Problem.ADDRESS);
      URI u = new URI(scheme + "://" + rest.substring(0, slash)
          + quote(rest.substring(slash).replaceAll("/{2,}", "/")));
      String authority = u.getRawAuthority();
      if (!(scheme.equals("https") || scheme.equals("http") || scheme.equals("smb"))
          || authority == null
          || !authority.matches("([A-Za-z0-9._-]+|\\[[0-9A-Fa-f:.]+\\])(:\\d{1,5})?")
          || port(u, 1) < 1 || port(u, 1) > 65535
          || u.getRawQuery() != null
          || u.getRawFragment() != null
          || !safePath(u.getPath())) throw new Failure(Problem.ADDRESS);
      return u;
    } catch (URISyntaxException e) {
      throw new Failure(Problem.ADDRESS, e);
    }
  }

  static boolean sameServer(URI a, URI b) {
    return a.getScheme().equalsIgnoreCase(String.valueOf(b.getScheme()))
        && a.getRawAuthority() != null
        && a.getRawAuthority().equalsIgnoreCase(b.getRawAuthority());
  }

  /** Resolves a link found in a listing. Only a direct child of that folder is accepted. */
  static URI child(URI folder, String href, boolean directory) {
    try {
      URI u = folder.resolve(quote(href));
      if (!sameServer(folder, u) || u.getRawQuery() != null || u.getRawFragment() != null) return null;
      String path = u.getPath();
      if (!safePath(path) || !path.startsWith(folder.getPath())) return null;
      String name = path.substring(folder.getPath().length());
      if (name.endsWith("/")) name = name.substring(0, name.length() - 1);
      if (name.isEmpty() || name.contains("/")) return null;
      if (directory && !u.getRawPath().endsWith("/")) u = new URI(u.toString() + "/");
      return u;
    } catch (Exception unusable) {
      return null;
    }
  }

  /** The same server's address for a stored path, or a refusal. */
  static URI at(URI root, String rawPath) throws Failure {
    try {
      URI u = new URI(root.getScheme() + "://" + root.getRawAuthority() + rawPath);
      if (!sameServer(root, u) || u.getRawQuery() != null || u.getRawFragment() != null
          || !safePath(u.getPath())) throw new Failure(Problem.ADDRESS);
      return u;
    } catch (URISyntaxException e) {
      throw new Failure(Problem.ADDRESS, e);
    }
  }

  static URI parent(URI folder) {
    String path = folder.getRawPath().replaceFirst("[^/]+/?$", "");
    return URI.create(folder.getScheme() + "://" + folder.getRawAuthority() + (path.isEmpty() ? "/" : path));
  }

  static String title(URI u) {
    String p = u.getPath();
    if (p.endsWith("/")) p = p.substring(0, p.length() - 1);
    return java.text.Normalizer.normalize(p.substring(p.lastIndexOf('/') + 1), java.text.Normalizer.Form.NFC);
  }

  static boolean home(InetAddress a) {
    byte[] b = a.getAddress();
    return a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()
        || b.length == 16 && (b[0] & 0xfe) == 0xfc;
  }

  /** Numbers inside names sort as numbers, so track 10 follows track 9. */
  static int natural(String a, String b) {
    int i = 0, j = 0;
    while (i < a.length() && j < b.length()) {
      char x = a.charAt(i), y = b.charAt(j);
      if (x < 128 && y < 128 && Character.isDigit(x) && Character.isDigit(y)) {
        int p = i, q = j;
        while (i < a.length() && a.charAt(i) < 128 && Character.isDigit(a.charAt(i))) i++;
        while (j < b.length() && b.charAt(j) < 128 && Character.isDigit(b.charAt(j))) j++;
        String m = a.substring(p, i).replaceFirst("^0+(?=.)", ""), n = b.substring(q, j).replaceFirst("^0+(?=.)", "");
        int order = m.length() != n.length() ? m.length() - n.length() : m.compareTo(n);
        if (order != 0) return order;
      } else {
        int order = Character.compare(Character.toLowerCase(x), Character.toLowerCase(y));
        if (order != 0) return order;
        i++;
        j++;
      }
    }
    return Integer.compare(a.length() - i, b.length() - j);
  }

  static List<Entry> sorted(Collection<Entry> found) {
    List<Entry> list = new ArrayList<>(found);
    list.sort((a, b) -> a.folder != b.folder ? a.folder ? -1 : 1 : natural(a.name, b.name));
    return list;
  }

  /** Turns any network error into one of the reasons above. */
  static Failure failure(Throwable error) {
    for (Throwable t = error; t != null; t = t.getCause()) if (t instanceof Failure) return (Failure) t;
    Problem p = null;
    for (Throwable t = error; t != null && p == null; t = t.getCause()) {
      if (t instanceof UnknownHostException) p = Problem.HOST;
      else if (t instanceof javax.net.ssl.SSLHandshakeException
          || t instanceof javax.net.ssl.SSLPeerUnverifiedException
          || t instanceof java.security.cert.CertificateException) p = Problem.CERTIFICATE;
      else if (t instanceof SocketTimeoutException || t instanceof ConnectException
          || t instanceof NoRouteToHostException) p = Problem.SILENT;
      else if (t instanceof SocketException || t instanceof EOFException
          || t instanceof javax.net.ssl.SSLException) p = Problem.DROPPED;
    }
    return new Failure(p == null ? Problem.DROPPED : p, error);
  }
}
