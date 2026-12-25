package com.coolplayer.android;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * One HTTP/1.1 request over an unencrypted socket. The app refuses plain HTTP everywhere else; this
 * exists for home servers the listener has accepted a warning for, and it checks the address it is
 * actually connected to before anything is sent.
 */
final class PlainHttp implements Closeable {
  final int code;
  final Map<String, String> headers = new HashMap<>();
  final InputStream body;
  private final Socket socket;

  PlainHttp(String method, URI uri, Map<String, String> send, byte[] content, int connect, int read)
      throws IOException {
    int port = RemoteFiles.port(uri, 80);
    InetSocketAddress target = new InetSocketAddress(RemoteFiles.host(uri), port);
    if (target.isUnresolved()) throw new UnknownHostException(RemoteFiles.host(uri));
    if (!RemoteFiles.home(target.getAddress()))
      throw new RemoteFiles.Failure(RemoteFiles.Problem.PLAIN);
    socket = new Socket();
    try {
      socket.setTcpNoDelay(true);
      socket.connect(target, connect);
      socket.setSoTimeout(read);
      StringBuilder head = new StringBuilder(method).append(' ').append(uri.getRawPath())
          .append(" HTTP/1.1\r\nHost: ").append(uri.getRawAuthority())
          .append("\r\nConnection: close\r\nAccept-Encoding: identity\r\n");
      for (Map.Entry<String, String> h : send.entrySet()) {
        if ((h.getKey() + h.getValue()).matches("(?s).*[\\r\\n].*")) throw new IOException("Invalid header");
        head.append(h.getKey()).append(": ").append(h.getValue()).append("\r\n");
      }
      if (content != null) head.append("Content-Length: ").append(content.length).append("\r\n");
      head.append("\r\n");
      OutputStream out = socket.getOutputStream();
      out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
      if (content != null) out.write(content);
      out.flush();
      InputStream in = new BufferedInputStream(socket.getInputStream(), 65536);
      int status;
      do {
        String[] first = line(in).split(" ", 3);
        if (first.length < 2 || !first[0].startsWith("HTTP/1.") || !first[1].matches("\\d{3}"))
          throw new RemoteFiles.Failure(RemoteFiles.Problem.ANSWER);
        status = Integer.parseInt(first[1]);
        headers.clear();
        int count = 0;
        for (String row = line(in); !row.isEmpty(); row = line(in)) {
          if (++count > 100) throw new RemoteFiles.Failure(RemoteFiles.Problem.ANSWER);
          int colon = row.indexOf(':');
          if (colon > 0)
            headers.put(row.substring(0, colon).trim().toLowerCase(Locale.ROOT), row.substring(colon + 1).trim());
        }
      } while (status >= 100 && status < 200);
      code = status;
      long length = length();
      body = "chunked".equalsIgnoreCase(headers.get("transfer-encoding")) ? new Chunked(in)
          : new Fixed(in, length);
    } catch (IOException | RuntimeException e) {
      socket.close();
      throw e;
    }
  }

  long length() {
    String value = headers.get("content-length");
    return value != null && value.matches("\\d{1,18}") ? Long.parseLong(value) : -1;
  }

  private static String line(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (int c; (c = in.read()) != '\n'; ) {
      if (c < 0) throw new EOFException();
      if (out.size() > 16384) throw new RemoteFiles.Failure(RemoteFiles.Problem.ANSWER);
      if (c != '\r') out.write(c);
    }
    return new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
  }

  /** Ends exactly at the announced length, and reports a connection that broke before it. */
  private static final class Fixed extends FilterInputStream {
    private long left;

    Fixed(InputStream in, long length) {
      super(in);
      left = length;
    }

    @Override public int read() throws IOException {
      byte[] one = new byte[1];
      return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
    }

    @Override public int read(byte[] b, int off, int len) throws IOException {
      if (len == 0) return 0;
      if (left == 0) return -1;
      int n = in.read(b, off, left < 0 ? len : (int) Math.min(len, left));
      if (n < 0 && left > 0) throw new EOFException();
      if (n > 0 && left > 0) left -= n;
      return n;
    }
  }

  private static final class Chunked extends FilterInputStream {
    private long left;
    private boolean first = true, end;

    Chunked(InputStream in) { super(in); }

    @Override public int read() throws IOException {
      byte[] one = new byte[1];
      return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
    }

    @Override public int read(byte[] b, int off, int len) throws IOException {
      if (len == 0) return 0;
      if (end) return -1;
      if (left == 0) {
        if (!first) line(in);
        first = false;
        String size = line(in).replaceFirst(";.*", "").trim();
        if (!size.matches("[0-9A-Fa-f]{1,15}")) throw new RemoteFiles.Failure(RemoteFiles.Problem.ANSWER);
        left = Long.parseLong(size, 16);
        if (left == 0) {
          while (!line(in).isEmpty()) {}
          end = true;
          return -1;
        }
      }
      int n = in.read(b, off, (int) Math.min(len, left));
      if (n < 0) throw new EOFException();
      left -= n;
      return n;
    }
  }

  @Override public void close() throws IOException { socket.close(); }
}
