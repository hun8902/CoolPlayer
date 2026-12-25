package com.coolplayer.android;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** A small WebDAV server on 127.0.0.1 that can also misbehave. No Android types. */
final class TestServer implements Closeable {
  final ServerSocket socket;
  final Map<String, byte[]> files = new TreeMap<>();
  final List<String> requests = Collections.synchronizedList(new ArrayList<>());
  final AtomicInteger drops = new AtomicInteger();
  volatile String user = "listener", password = "correct horse";
  volatile boolean ranges = true, chunked, wrongRange;
  /** Bytes after which the connection breaks, while {@link #drops} is above zero. */
  volatile int breakAfter = 5000;

  TestServer(ServerSocket s) {
    socket = s;
    Thread t = new Thread(() -> {
      while (!socket.isClosed())
        try {
          Socket c = socket.accept();
          Thread one = new Thread(() -> serve(c));
          one.setDaemon(true);
          one.start();
        } catch (IOException closed) {
          return;
        }
    });
    t.setDaemon(true);
    t.start();
  }

  static TestServer plain() throws IOException {
    return new TestServer(new ServerSocket(0, 20, InetAddress.getByName("127.0.0.1")));
  }

  int port() { return socket.getLocalPort(); }

  static byte[] pattern(int size) {
    byte[] b = new byte[size];
    for (int i = 0; i < size; i++) b[i] = (byte) (i * 31 + (i >> 8));
    return b;
  }

  private static String line(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (int c; (c = in.read()) != '\n'; ) {
      if (c < 0) throw new EOFException();
      if (c != '\r') out.write(c);
    }
    return new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
  }

  private void serve(Socket c) {
    try (Socket s = c) {
      InputStream in = new BufferedInputStream(s.getInputStream());
      OutputStream out = s.getOutputStream();
      while (true) {
        String[] first = line(in).split(" ");
        Map<String, String> h = new HashMap<>();
        for (String row = line(in); !row.isEmpty(); row = line(in))
          h.put(row.substring(0, row.indexOf(':')).toLowerCase(Locale.ROOT), row.substring(row.indexOf(':') + 1).trim());
        for (int left = Integer.parseInt(h.getOrDefault("content-length", "0")); left > 0; left--) in.read();
        String path = first[1];
        requests.add(first[0] + " " + path + " " + h.getOrDefault("range", ""));
        String expected = "Basic " + Base64.getEncoder()
            .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        if (!user.isEmpty() && !expected.equals(h.get("authorization"))) {
          head(out, 401, "Unauthorized", 0, "");
          continue;
        }
        if (path.contains("/locked/")) head(out, 403, "Forbidden", 0, "");
        else if (path.contains("/moved/")) head(out, 302, "Found", 0, "Location: http://192.0.2.1/elsewhere\r\n");
        else if (path.contains("/busy/")) head(out, 503, "Busy", 0, "");
        else if (first[0].equals("PROPFIND")) list(out, path);
        else if (!files.containsKey(path)) head(out, 404, "Missing", 0, "");
        else if (!file(out, files.get(path), h.get("range"))) return;
      }
    } catch (IOException gone) {
      // The client left.
    }
  }

  private static void head(OutputStream out, int code, String words, long length, String extra) throws IOException {
    out.write(("HTTP/1.1 " + code + " " + words + "\r\nContent-Length: " + length + "\r\n" + extra + "\r\n")
        .getBytes(StandardCharsets.ISO_8859_1));
    out.flush();
  }

  private void list(OutputStream out, String path) throws IOException {
    Set<String> children = new TreeSet<>();
    boolean known = path.equals("/");
    for (String f : files.keySet())
      if (f.startsWith(path)) {
        known = true;
        String rest = f.substring(path.length());
        if (!rest.isEmpty()) children.add(rest.contains("/") ? rest.substring(0, rest.indexOf('/') + 1) : rest);
      }
    if (!known) {
      head(out, 404, "Missing", 0, "");
      return;
    }
    StringBuilder x = new StringBuilder("<?xml version=\"1.0\"?><D:multistatus xmlns:D=\"DAV:\">");
    row(x, path, true, 0);
    for (String c : children) row(x, path + c, c.endsWith("/"), c.endsWith("/") ? 0 : files.get(path + c).length);
    // Links a careless or hostile server might add.
    row(x, path + "../outside.mp3", false, 1);
    row(x, path + "%2e%2e/outside.mp3", false, 1);
    row(x, "http://192.0.2.1/other.mp3", false, 1);
    byte[] body = x.append("</D:multistatus>").toString().getBytes(StandardCharsets.UTF_8);
    if (chunked) {
      out.write("HTTP/1.1 207 Multi-Status\r\nTransfer-Encoding: chunked\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
      for (int i = 0; i < body.length; i += 100) {
        int n = Math.min(100, body.length - i);
        out.write((Integer.toHexString(n) + "\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(body, i, n);
        out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
      }
      out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
      out.flush();
      return;
    }
    head(out, 207, "Multi-Status", body.length, "");
    out.write(body);
    out.flush();
  }

  private static void row(StringBuilder x, String href, boolean folder, long size) {
    x.append("<D:response><D:href>").append(href.replace("&", "&amp;")).append("</D:href><D:propstat><D:prop>")
        .append(folder ? "<D:resourcetype><D:collection/></D:resourcetype>"
            : "<D:resourcetype/><D:getcontentlength>" + size + "</D:getcontentlength>")
        .append("<D:getlastmodified>Mon, 12 Jan 2026 09:00:00 GMT</D:getlastmodified>")
        .append("</D:prop></D:propstat></D:response>");
  }

  /** @return false when the connection was broken on purpose. */
  private boolean file(OutputStream out, byte[] data, String range) throws IOException {
    int from = 0;
    if (range != null && ranges) {
      from = Integer.parseInt(range.replaceAll("bytes=(\\d+)-", "$1"));
      if (from >= data.length) {
        head(out, 416, "Range", 0, "Content-Range: bytes */" + data.length + "\r\n");
        return true;
      }
      int said = wrongRange ? 0 : from;
      head(out, 206, "Partial", data.length - from,
          "Content-Range: bytes " + said + "-" + (data.length - 1) + "/" + data.length + "\r\n");
    } else head(out, 200, "OK", data.length, "");
    if (drops.get() > 0 && data.length - from > breakAfter && drops.getAndDecrement() > 0) {
      out.write(data, from, breakAfter);
      out.flush();
      return false;
    }
    out.write(data, from, data.length - from);
    out.flush();
    return true;
  }

  @Override public void close() throws IOException { socket.close(); }
}
