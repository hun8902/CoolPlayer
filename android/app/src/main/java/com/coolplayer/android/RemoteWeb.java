package com.coolplayer.android;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import okhttp3.*;
import org.xmlpull.v1.*;

/** WebDAV folders and M3U lists. The sign-in is sent to the server it was entered for, nowhere else. */
final class RemoteWeb extends RemoteFiles {
  static Supplier<XmlPullParser> xml = android.util.Xml::newPullParser;

  private static final OkHttpClient SHARED = new OkHttpClient.Builder()
      .followRedirects(false)
      .followSslRedirects(false)
      .retryOnConnectionFailure(true)
      .connectTimeout(8, TimeUnit.SECONDS)
      .readTimeout(10, TimeUnit.SECONDS)
      .build();

  private final URI root;
  private final String authorization;
  private final OkHttpClient client;

  /** @param trust a certificate chosen for this one server, or null for the usual ones. */
  RemoteWeb(URI root, String user, String password, javax.net.ssl.SSLSocketFactory trust,
      javax.net.ssl.X509TrustManager manager) {
    this.root = root;
    authorization = user.isEmpty() && password.isEmpty() ? null
        : Credentials.basic(user, password, StandardCharsets.UTF_8);
    client = trust == null ? SHARED : SHARED.newBuilder().sslSocketFactory(trust, manager).build();
  }

  static boolean playlist(URI u) { return u.getPath().matches("(?i).+\\.m3u8?"); }

  /** The two transports, answered in one shape. */
  private static final class Reply implements Closeable {
    int code;
    InputStream in;
    long length;
    String range;
    Closeable owner;

    @Override public void close() throws IOException { owner.close(); }
  }

  private Reply send(URI uri, String method, Map<String, String> headers, byte[] content) throws IOException {
    if (!sameServer(root, uri)) throw new Failure(Problem.ADDRESS);
    Map<String, String> all = new LinkedHashMap<>(headers);
    if (authorization != null) all.put("Authorization", authorization);
    Reply reply = new Reply();
    try {
      if ("http".equals(uri.getScheme())) {
        PlainHttp plain = new PlainHttp(method, uri, all, content, 8000, 10000);
        reply.code = plain.code;
        reply.in = plain.body;
        reply.length = plain.length();
        reply.range = plain.headers.get("content-range");
        reply.owner = plain;
      } else {
        Request.Builder b = new Request.Builder().url(uri.toASCIIString()).header("Accept-Encoding", "identity");
        for (Map.Entry<String, String> h : all.entrySet()) b.header(h.getKey(), h.getValue());
        b.method(method, content == null ? null : RequestBody.create(content));
        Response r = client.newCall(b.build()).execute();
        reply.code = r.code();
        reply.in = r.body() == null ? new ByteArrayInputStream(new byte[0]) : r.body().byteStream();
        reply.length = r.body() == null ? 0 : r.body().contentLength();
        reply.range = r.header("Content-Range");
        reply.owner = r;
      }
      return reply;
    } catch (IllegalArgumentException e) {
      throw new Failure(Problem.ADDRESS, e);
    } catch (IOException e) {
      throw failure(e);
    }
  }

  static Problem status(int code) {
    if (code == 401) return Problem.LOGIN;
    if (code == 403) return Problem.DENIED;
    if (code == 404 || code == 410) return Problem.MISSING;
    if (code == 408 || code >= 500) return Problem.SILENT;
    return Problem.ANSWER;
  }

  @Override List<Entry> list(URI folder) throws IOException {
    if (playlist(folder)) return songs(folder);
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Depth", "1");
    headers.put("Content-Type", "application/xml; charset=utf-8");
    byte[] ask = ("<?xml version=\"1.0\" encoding=\"utf-8\"?><propfind xmlns=\"DAV:\"><prop><resourcetype/>"
        + "<getcontentlength/><getlastmodified/></prop></propfind>").getBytes(StandardCharsets.UTF_8);
    try (Reply r = send(folder, "PROPFIND", headers, ask)) {
      if (r.code != 207) throw new Failure(status(r.code));
      return sorted(parse(folder, r.in));
    } catch (XmlPullParserException e) {
      throw new Failure(Problem.ANSWER, e);
    } catch (IOException e) {
      throw failure(e);
    }
  }

  static List<Entry> parse(URI folder, InputStream in) throws XmlPullParserException, IOException {
    XmlPullParser x = xml.get();
    x.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
    x.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
    x.setInput(new ByteArrayInputStream(bytes(in, 16_000_000)), null);
    Map<URI, Entry> found = new LinkedHashMap<>();
    String path = null;
    boolean directory = false;
    long size = -1, modified = 0;
    for (int e = x.next(); e != XmlPullParser.END_DOCUMENT && found.size() < MOST; e = x.next()) {
      if (e == XmlPullParser.START_TAG) {
        String tag = x.getName();
        if ("response".equals(tag)) {
          path = null;
          directory = false;
          size = -1;
          modified = 0;
        } else if ("href".equals(tag) && path == null) path = x.nextText().trim();
        else if ("collection".equals(tag)) directory = true;
        else if ("getcontentlength".equals(tag)) {
          String value = x.nextText().trim();
          if (value.matches("\\d{1,18}")) size = Long.parseLong(value);
        } else if ("getlastmodified".equals(tag)) modified = date(x.nextText().trim());
      } else if (e == XmlPullParser.END_TAG && "response".equals(x.getName()) && path != null) {
        URI item = child(folder, path, directory);
        if (item == null) continue;
        String name = title(item);
        if (!name.startsWith(".") && (directory || song(name) || words(name)))
          found.put(item, new Entry(item, name, directory, directory ? -1 : size, modified));
      }
    }
    return new ArrayList<>(found.values());
  }

  private static long date(String value) {
    try {
      SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
      return f.parse(value).getTime();
    } catch (ParseException unknown) {
      return 0;
    }
  }

  private List<Entry> songs(URI list) throws IOException {
    try (Reply r = send(list, "GET", Collections.emptyMap(), null)) {
      if (r.code != 200) throw new Failure(status(r.code));
      return playlist(list, new String(bytes(r.in, 2_000_000), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw failure(e);
    }
  }

  /** Only songs on the same server. A list for live broadcasts is not a list of songs. */
  static List<Entry> playlist(URI list, String raw) throws Failure {
    List<Entry> items = new ArrayList<>();
    String title = "";
    for (String part : raw.split("\n")) {
      String line = part.trim().replace("\ufeff", "");
      if (line.startsWith("#EXT-X-")) throw new Failure(Problem.LIST);
      if (line.startsWith("#EXTINF:")) title = line.substring(line.indexOf(',') + 1).trim();
      if (line.isEmpty() || line.startsWith("#")) continue;
      try {
        URI u = list.resolve(quote(line));
        if (sameServer(list, u) && u.getRawQuery() == null && u.getRawFragment() == null
            && u.getRawUserInfo() == null && safePath(u.getPath()) && song(u.getPath()))
          items.add(new Entry(u, title.isEmpty() ? title(u) : title, false, -1, 0));
      } catch (IllegalArgumentException unusable) {
        // The rest of the list is still good.
      }
      title = "";
      if (items.size() >= MOST) break;
    }
    if (items.isEmpty() && !raw.trim().isEmpty() && !raw.contains("#EXTM3U") && raw.contains("<"))
      throw new Failure(Problem.LIST);
    return items;
  }

  @Override Body open(URI file, long from) throws IOException {
    Map<String, String> headers = new LinkedHashMap<>();
    if (from > 0) headers.put("Range", "bytes=" + from + "-");
    Reply r = send(file, "GET", headers, null);
    try {
      if (r.code == 416) throw new EOFException();
      if (r.code != 200 && r.code != 206) throw new Failure(status(r.code));
      long total = r.length, start = 0;
      if (r.code == 206) {
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("bytes (\\d{1,18})-\\d{1,18}/(\\d{1,18}|\\*)").matcher(String.valueOf(r.range));
        if (!m.matches() || Long.parseLong(m.group(1)) != from) throw new Failure(Problem.ANSWER);
        start = from;
        total = m.group(2).equals("*") ? r.length < 0 ? -1 : from + r.length : Long.parseLong(m.group(2));
      }
      InputStream in = new Guarded(r.in);
      // A server without range support sends everything; the beginning is read and dropped.
      for (byte[] skip = new byte[65536]; start < from; ) {
        int n = in.read(skip, 0, (int) Math.min(skip.length, from - start));
        if (n < 0) throw new EOFException();
        start += n;
      }
      return new Body(in, total, r);
    } catch (IOException | RuntimeException e) {
      r.close();
      throw e;
    }
  }

  private static final class Guarded extends FilterInputStream {
    Guarded(InputStream in) { super(in); }

    @Override public int read(byte[] b, int off, int len) throws IOException {
      try {
        return in.read(b, off, len);
      } catch (IOException e) {
        throw failure(e);
      }
    }
  }

  static byte[] bytes(InputStream in, int limit) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] b = new byte[16384];
    for (int n; (n = in.read(b)) != -1; ) {
      if (out.size() + n > limit) throw new Failure(Problem.ANSWER);
      out.write(b, 0, n);
    }
    return out.toByteArray();
  }
}
