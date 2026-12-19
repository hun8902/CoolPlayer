package com.coolplayer.android;

import android.graphics.Bitmap;
import android.net.*;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Short-lived local event. Only the host can initiate playback. */
final class LiveParty {
  final Studio s;
  final List<Track> songs;
  final String token = UUID.randomUUID().toString();
  final Map<String, Set<Integer>> votes = new HashMap<>();
  final ThreadPoolExecutor pool =
      new ThreadPoolExecutor(2, 4, 5, TimeUnit.SECONDS, new ArrayBlockingQueue<>(10));
  final long expires = android.os.SystemClock.elapsedRealtime() + 3600000;
  final boolean lyrics;
  volatile ServerSocket server;
  volatile String now = "", line = "";
  volatile boolean closed;
  SheetDialog dialog;
  Track playing;
  List<Lyrics.Line> lines;
  String html;

  LiveParty(Studio s, List<Track> songs, boolean lyrics) {
    this.s = s;
    this.songs = songs;
    this.lyrics = lyrics;
  }

  static void start(Studio s) {
    s.pickList(
        name -> {
          Map<String, Track> songs = new LinkedHashMap<>();
          for (Track t : s.a.library.playlist(name)) if (!t.missing) songs.put(t.id, t);
          if (songs.isEmpty() || songs.size() > 500 || s.on("private")) {
            s.a.toast("비공개 청취를 끄고 1~500곡을 선택하세요");
            return;
          }
          s.menu(
              "신뢰하는 Wi-Fi에서만 · 암호화되지 않은 로컬 웹으로 제목과 가수 공유",
              Studio.parts("QR 투표 열기|QR 투표와 TV 가사 공유"),
              op -> {
                LiveParty p = new LiveParty(s, new ArrayList<>(songs.values()), op == 1);
                if (s.party != null) s.party.close();
                s.party = p;
                s.a.io.execute(p::open);
              });
        });
  }

  void open() {
    try {
      ConnectivityManager cm = s.a.getSystemService(ConnectivityManager.class);
      Network n = cm.getActiveNetwork();
      NetworkCapabilities cap = cm.getNetworkCapabilities(n);
      if (cap == null || !cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        throw new IOException();
      InetAddress addr = null;
      for (LinkAddress a : cm.getLinkProperties(n).getLinkAddresses())
        if (a.getAddress() instanceof Inet4Address && a.getAddress().isSiteLocalAddress())
          addr = a.getAddress();
      if (addr == null) throw new IOException();
      try (InputStream in = s.a.getAssets().open("party.html")) {
        html = new String(Library.readBytes(in, 30000), StandardCharsets.UTF_8);
      }
      server = new ServerSocket(0, 10, addr);
      if (closed) {
        server.close();
        return;
      }
      String url = "http://" + addr.getHostAddress() + ":" + server.getLocalPort() + "/#" + token;
      BitMatrix qr = new MultiFormatWriter().encode(url, BarcodeFormat.QR_CODE, 480, 480);
      Bitmap image = Bitmap.createBitmap(480, 480, Bitmap.Config.RGB_565);
      for (int i = 0; i < 480; i++)
        for (int j = 0; j < 480; j++) image.setPixel(i, j, qr.get(i, j) ? 0xff000000 : 0xffffffff);
      new Thread(this::accept, "CoolPlayer-party").start();
      s.a.handler.post(() -> display(url, image));
    } catch (Exception e) {
      s.a.handler.post(
          () -> {
            close();
            s.a.toast("같은 Wi-Fi의 내부 IPv4 연결을 확인하세요");
          });
    }
  }

  void accept() {
    try {
      while (!closed) {
        Socket sock = server.accept();
        try {
          pool.execute(() -> serve(sock));
        } catch (RejectedExecutionException e) {
          sock.close();
        }
      }
    } catch (IOException e) {
      if (!closed) s.a.handler.post(this::close);
    }
  }

  static String header(InputStream in) throws IOException {
    StringBuilder b = new StringBuilder();
    while (b.length() < 2048) {
      int c = in.read();
      if (c < 0) throw new EOFException();
      if (c == 10) return b.toString().trim();
      if (c != 13) b.append((char) c);
    }
    throw new IOException();
  }

  void serve(Socket sock) {
    try (Socket client = sock) {
      client.setSoTimeout(2200);
      InputStream in = new BufferedInputStream(client.getInputStream());
      String request = header(in);
      boolean authed = false;
      for (int i = 0; i < 40; i++) {
        String h = header(in);
        if (h.isEmpty()) break;
        if (h.equalsIgnoreCase("X-Party: " + token)) authed = true;
      }
      String body = null;
      boolean page = request.startsWith("GET / HTTP/");
      if (page) body = html;
      else if (authed && !closed && android.os.SystemClock.elapsedRealtime() < expires) {
        String path = request.split(" ")[1];
        if (request.startsWith("POST ") && path.matches("/vote/[0-9]{1,3}"))
          vote(client.getInetAddress().getHostAddress(), Integer.parseInt(path.substring(6)));
        if (path.equals("/state") || path.startsWith("/vote/"))
          body = state(client.getInetAddress().getHostAddress());
      }
      byte[] data = (body == null ? "{}" : body).getBytes(StandardCharsets.UTF_8);
      OutputStream out = client.getOutputStream();
      out.write(
          ("HTTP/1.1 "
                  + (body == null ? "403 Forbidden" : "200 OK")
                  + "\r\n"
                  + "Cache-Control: no-store\r\n"
                  + "Referrer-Policy: no-referrer\r\n"
                  + "X-Frame-Options: DENY\r\n"
                  + "Content-Type: "
                  + (page ? "text/html" : "application/json")
                  + "; charset=utf-8\r\nContent-Length: "
                  + data.length
                  + "\r\nConnection: close\r\n\r\n")
              .getBytes(StandardCharsets.US_ASCII));
      out.write(data);
      out.flush();
    } catch (Exception ignored) {
    }
  }

  synchronized void vote(String guest, int i) {
    if (i < 0 || i >= songs.size() || (!votes.containsKey(guest) && votes.size() >= 100)) return;
    Set<Integer> picks = votes.computeIfAbsent(guest, k -> new HashSet<>());
    if (!picks.remove(i) && picks.size() < 5) picks.add(i);
    if (picks.isEmpty()) votes.remove(guest);
  }

  synchronized int[] counts() {
    int[] counts = new int[songs.size()];
    for (Set<Integer> choices : votes.values()) for (int i : choices) counts[i]++;
    return counts;
  }

  synchronized String state(String guest) throws Exception {
    JSONArray list = new JSONArray();
    int[] count = counts();
    for (int i = 0; i < songs.size(); i++) {
      String text = Studio.label(songs.get(i));
      list.put(
          new JSONArray()
              .put(text.substring(0, Math.min(180, text.length())))
              .put(count[i])
              .put(votes.getOrDefault(guest, Collections.emptySet()).contains(i)));
    }
    return new JSONObject().put("song", now).put("line", line).put("list", list).toString();
  }

  void display(String url, Bitmap qr) {
    MainActivity a = s.a;
    if (closed || !a.visibleScreen || a.isDestroyed()) {
      close();
      return;
    }
    LinearLayout box = a.column();
    ImageView image = new ImageView(a);
    image.setImageBitmap(qr);
    box.addView(image, -1, a.dp(190));
    TextView link = a.text(url, 13, a.ink);
    link.setTextIsSelectable(true);
    box.addView(link);
    TextView top = a.text("", 16, a.ink);
    box.addView(top);
    box.addView(
        a.button(
            "득표순으로 재생",
            () -> {
              int[] count = counts();
              List<Integer> ids = new ArrayList<>();
              for (int i = 0; i < count.length; i++) if (count[i] > 0) ids.add(i);
              ids.sort(Comparator.comparingInt(i -> -count[i]));
              List<Track> picked = new ArrayList<>();
              for (int i : ids) picked.add(songs.get(i));
              if (!picked.isEmpty()) a.play(picked, 0);
              else a.toast("아직 투표가 없습니다");
            }));
    dialog =
        new SheetDialog.Builder(a)
            .setTitle("실시간 투표 · 기기 IP당 5곡")
            .setView(box)
            .setNegativeButton("파티 종료", null)
            .show();
    dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    dialog.setOnDismissListener(d -> close());
    Runnable tick =
        new Runnable() {
          public void run() {
            if (closed
                || !a.visibleScreen
                || s.on("private")
                || android.os.SystemClock.elapsedRealtime() >= expires) {
              close();
              return;
            }
            Track t = a.current();
            if (t != playing) {
              playing = t;
              now = songs.contains(t) ? Studio.label(t) : "";
              lines = lyrics && !now.isEmpty() ? Lyrics.parse(t.lyrics) : Collections.emptyList();
            }
            int idx =
                lines == null || lines.isEmpty() || a.player == null
                    ? -1
                    : Lyrics.active(lines, a.player.getCurrentPosition());
            line = idx >= 0 && idx < lines.size() ? lines.get(idx).text : "";
            int[] count = counts();
            int best = 0;
            for (int i = 1; i < count.length; i++) if (count[i] > count[best]) best = i;
            top.setText(
                count[best] == 0
                    ? "투표 대기 중"
                    : count[best] + "표 · " + Studio.label(songs.get(best)));
            a.handler.postDelayed(this, 600);
          }
        };
    tick.run();
  }

  void close() {
    closed = true;
    if (server != null)
      try {
        server.close();
      } catch (IOException ignored) {
      }
    pool.shutdownNow();
    if (dialog != null && dialog.isShowing()) dialog.dismiss();
    if (s != null && s.party == this) s.party = null;
  }
}
