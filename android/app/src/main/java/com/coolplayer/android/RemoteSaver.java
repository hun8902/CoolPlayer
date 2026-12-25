package com.coolplayer.android;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.util.AtomicFile;
import com.coolplayer.android.Library.Track;
import com.coolplayer.android.RemoteFiles.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

/** Copies songs from a server to the phone and adds them to the library. One job at a time. */
public final class RemoteSaver extends Service {
  private static final String CHANNEL = "server-save";
  private static final int NOTICE = 1712;
  private static final long SPARE = 200_000_000L;

  static final class Item {
    final String login, path;
    final long size, modified;
    /** The lyric file next to the song, or an empty string. */
    final String words;
    String problem = "";

    Item(String login, String path, long size, long modified, String words) {
      this.login = login;
      this.path = path;
      this.size = size;
      this.modified = modified;
      this.words = words;
    }

    String uri() { return RemoteTracks.SCHEME + "://" + login + path; }

    String name() { return RemoteFiles.title(URI.create("x://x" + path)); }
  }

  /** What the screen and the notification show. Written by the job only. */
  static final class Progress {
    final int total;
    final long bytes;
    volatile int done, failed;
    volatile long read, current, currentTotal;
    volatile String name = "";
    volatile boolean running = true;
    /** Why everything stopped, or an empty string. */
    volatile String stopped = "";

    Progress(int total, long bytes) {
      this.total = total;
      this.bytes = bytes;
    }

    int percent() {
      double part = currentTotal > 0 ? current / (double) currentTotal : 0;
      double all = bytes > 0 ? (read + current) / (double) bytes : (done + failed + part) / Math.max(1, total);
      return (int) Math.max(0, Math.min(100, 100 * all));
    }
  }

  static volatile Progress progress;
  private static volatile AtomicBoolean stop = new AtomicBoolean();
  private static volatile Closeable active;
  private static List<Item> waiting = new ArrayList<>();

  static File root(Context c) { return new File(c.getNoBackupFilesDir(), "studio_music"); }

  static boolean owns(Context c, File f) {
    try {
      return f.getCanonicalPath().startsWith(root(c).getCanonicalPath() + "/");
    } catch (IOException e) {
      return false;
    }
  }

  static boolean running() { return progress != null && progress.running; }

  // Unfinished work survives the app being closed.

  private static AtomicFile file(Context c) { return new AtomicFile(new File(c.getNoBackupFilesDir(), "server-saving.json")); }

  static List<Item> unfinished(Context c) {
    List<Item> list = new ArrayList<>();
    try {
      JSONArray all = new JSONArray(new String(file(c).readFully(), StandardCharsets.UTF_8));
      for (int i = 0; i < all.length(); i++) {
        JSONObject j = all.getJSONObject(i);
        Item item = new Item(j.getString("login"), j.getString("path"), j.getLong("size"),
            j.getLong("modified"), j.optString("words"));
        if (RemoteTracks.valid(item.uri())) list.add(item);
      }
    } catch (IOException | JSONException none) {
      // There is nothing to continue.
    }
    return list;
  }

  static void remember(Context c, List<Item> items) {
    AtomicFile f = file(c);
    if (items.isEmpty()) {
      f.delete();
      return;
    }
    FileOutputStream out = null;
    try {
      JSONArray all = new JSONArray();
      for (Item i : items)
        all.put(new JSONObject().put("login", i.login).put("path", i.path).put("size", i.size)
            .put("modified", i.modified).put("words", i.words));
      out = f.startWrite();
      out.write(all.toString().getBytes(StandardCharsets.UTF_8));
      f.finishWrite(out);
    } catch (IOException | JSONException e) {
      if (out != null) f.failWrite(out);
    }
  }

  static void forget(Context c) {
    remember(c, new ArrayList<>());
    sweep(root(c));
  }

  private static void sweep(File at) {
    File[] list = at.listFiles();
    if (list == null) return;
    for (File f : list)
      if (f.isDirectory()) sweep(f);
      else if (f.getName().endsWith(".part") && !f.delete())
        android.util.Log.w("CoolPlayer", "An unfinished file could not be removed");
  }

  static List<Item> items(RemoteLogins.Login l, List<Entry> songs, List<Entry> listing) {
    Map<String, String> texts = new HashMap<>();
    for (Entry e : listing)
      if (!e.folder && e.extension().equals("lrc"))
        texts.put(RemoteTracks.stem(e.uri.getPath()).toLowerCase(Locale.ROOT), e.uri.getRawPath());
    List<Item> out = new ArrayList<>();
    for (Entry e : songs)
      if (!e.folder && RemoteFiles.song(e.uri.getPath()))
        out.add(new Item(l.id, e.uri.getRawPath(), e.size, e.modified,
            texts.getOrDefault(RemoteTracks.stem(e.uri.getPath()).toLowerCase(Locale.ROOT), "")));
    return out;
  }

  static void save(MainActivity a, Track t) {
    Uri uri = Uri.parse(t.uri);
    URI words = RemoteTracks.words(t.id);
    begin(a, Collections.singletonList(new Item(uri.getHost(), uri.getEncodedPath(), -1, 0,
        words == null || !words.getPath().endsWith(".lrc") ? "" : words.getRawPath())));
  }

  static void begin(MainActivity a, List<Item> items) {
    if (running()) {
      a.toast("다른 곡을 저장하고 있습니다. 끝난 뒤 다시 시도해 주세요");
      return;
    }
    if (items.isEmpty()) return;
    waiting = new ArrayList<>(items);
    long bytes = 0;
    for (Item i : items) bytes = bytes < 0 || i.size < 0 ? -1 : bytes + i.size;
    progress = new Progress(items.size(), bytes);
    stop = new AtomicBoolean();
    try {
      a.startForegroundService(new Intent(a, RemoteSaver.class));
      Nas.saving(a);
    } catch (RuntimeException e) {
      progress.running = false;
      a.toast("백그라운드 실행이 제한되어 저장하지 못했습니다. 다시 시도해 주세요");
    }
  }

  static void cancel() {
    stop.set(true);
    Closeable now = active;
    if (now != null)
      RemoteLogins.work.execute(() -> {
        try {
          now.close();
        } catch (IOException ignored) {
        }
      });
  }

  private final Handler ui = new Handler(Looper.getMainLooper());
  private boolean started;
  private int shown = -1;
  private long occupied;

  @Override public IBinder onBind(Intent i) { return null; }

  private Notification notice() {
    Progress p = progress;
    PendingIntent open = PendingIntent.getActivity(this, 33, new Intent(this, MainActivity.class),
        PendingIntent.FLAG_IMMUTABLE);
    PendingIntent end = PendingIntent.getService(this, 34,
        new Intent(this, RemoteSaver.class).setAction("cancel"), PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(AppLanguage.text(this, "서버의 곡을 저장하는 중"))
        .setContentText(p == null ? "" : (p.done + p.failed) + " / " + p.total)
        .setOnlyAlertOnce(true)
        .setProgress(100, p == null ? 0 : p.percent(), p == null)
        .setContentIntent(open)
        .addAction(new Notification.Action.Builder(null, AppLanguage.text(this, "취소"), end).build())
        .setOngoing(true)
        .build();
  }

  private void tell() {
    Progress p = progress;
    int now = p.percent() + 1000 * (p.done + p.failed);
    if (now == shown) return;
    shown = now;
    try {
      getSystemService(NotificationManager.class).notify(NOTICE, notice());
    } catch (SecurityException hidden) {
      // The listener turned notifications off.
    }
  }

  @Override public int onStartCommand(Intent i, int flags, int id) {
    if (i != null && "cancel".equals(i.getAction())) {
      cancel();
      if (!started) stopSelf();
      return START_NOT_STICKY;
    }
    if (started) return START_NOT_STICKY;
    getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
        CHANNEL, AppLanguage.text(this, "서버의 곡 저장"), NotificationManager.IMPORTANCE_LOW));
    try {
      startForeground(NOTICE, notice());
    } catch (RuntimeException e) {
      if (progress != null) {
        progress.stopped = "백그라운드 실행이 제한되어 저장하지 못했습니다. 다시 시도해 주세요";
        progress.running = false;
      }
      stopSelf();
      return START_NOT_STICKY;
    }
    if (!running()) {
      finished();
      return START_NOT_STICKY;
    }
    started = true;
    List<Item> items = waiting;
    new Thread(() -> work(items), "CoolPlayer-save").start();
    return START_NOT_STICKY;
  }

  private void finished() {
    stopForeground(STOP_FOREGROUND_REMOVE);
    stopSelf();
  }

  private void work(List<Item> items) {
    Progress p = progress;
    AtomicBoolean token = stop;
    PowerManager.WakeLock awake = getSystemService(PowerManager.class)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CoolPlayer:save");
    List<Item> left = new ArrayList<>(items);
    List<Track> ready = new ArrayList<>();
    long told = SystemClock.elapsedRealtime();
    remember(this, items);
    occupied = used(root(this));
    try {
      awake.acquire(6 * 3600_000L);
      for (Item item : items) {
        if (token.get()) break;
        p.name = item.name();
        p.current = p.currentTotal = 0;
        tell();
        try {
          ready.add(fetch(item, p, token));
          left.remove(item);
          p.done++;
          p.read += Math.max(item.size, 0);
        } catch (IOException e) {
          if (token.get()) break;
          Failure f = e instanceof Full ? null : RemoteFiles.failure(e);
          if (f == null || f.problem != Problem.MISSING && f.problem != Problem.DENIED
              && f.problem != Problem.ANSWER) {
            p.stopped = f == null ? e.getMessage() : f.problem.words;
            break;
          }
          item.problem = f.problem.words;
          p.failed++;
        }
        p.current = p.currentTotal = 0;
        if (ready.size() >= 25 || SystemClock.elapsedRealtime() - told > 15_000) {
          add(ready);
          ready = new ArrayList<>();
          told = SystemClock.elapsedRealtime();
        }
      }
    } finally {
      add(ready);
      remember(this, left);
      if (awake.isHeld()) awake.release();
      ui.post(() -> {
        p.running = false;
        started = false;
        finished();
      });
    }
  }

  /** The phone's own limits, which trying again will not change. */
  static final class Full extends IOException {
    Full(String words) { super(words); }
  }

  /** A server decides these names, so each part is made harmless before it becomes a file. */
  static String safeName(String raw) {
    String name = Normalizer.normalize(raw, Normalizer.Form.NFC).replaceAll("[\\p{Cntrl}/\\\\:*?\"<>|]", "_").trim();
    while (name.startsWith(".")) name = "_" + name.substring(1);
    String tail = RemoteFiles.extension(name);
    tail = tail.isEmpty() || tail.length() > 5 ? "" : "." + tail;
    String stem = name.substring(0, name.length() - tail.length());
    while ((stem + tail).getBytes(StandardCharsets.UTF_8).length > 180)
      stem = stem.substring(0, stem.offsetByCodePoints(stem.length(), -1));
    name = stem.trim() + tail;
    if (name.isEmpty() || name.equals("_")) name = "_";
    return name.equals(raw) ? name : stem.trim() + "-" + Integer.toHexString(raw.hashCode()) + tail;
  }

  static File target(File root, Item item) throws IOException {
    String path = URI.create("x://x" + item.path).getPath();
    if (!item.login.matches("[0-9a-z]{8,40}") || !RemoteFiles.safePath(path)) throw new Failure(Problem.ADDRESS);
    File f = new File(root, item.login);
    for (String part : path.substring(1).split("/")) f = new File(f, safeName(part));
    if (!f.getCanonicalPath().startsWith(root.getCanonicalPath() + "/")) throw new Failure(Problem.ADDRESS);
    return f;
  }

  static long used(File at) {
    long sum = 0;
    File[] list = at.listFiles();
    if (list != null) for (File f : list) sum += f.isDirectory() ? used(f) : f.length();
    return sum;
  }

  private Track fetch(Item item, Progress p, AtomicBoolean token) throws IOException {
    File target = target(root(this), item);
    if (!target.isFile() || item.size >= 0 && target.length() != item.size) copy(item, target, p, token);
    return describe(this, item, target);
  }

  private void copy(Item item, File target, Progress p, AtomicBoolean token) throws IOException {
    File dir = target.getParentFile();
    if (!dir.isDirectory() && !dir.mkdirs()) throw new Full("기기의 저장 공간을 확인해 주세요.");
    long limit = getSharedPreferences("music_servers", 0).getInt("gb", 5) * 1000000000L;
    Uri uri = Uri.parse(item.uri());
    for (int attempt = 1; ; attempt++) {
      try {
        long total = item.size;
        Body body = RemoteTracks.open(this, uri, 0);
        active = body;
        if (body.total >= 0) total = body.total;
        // The name ties a half-finished file to this exact version of the song.
        File part = new File(dir, RemoteTracks.id(item.uri() + "\n" + total + "\n" + item.modified) + ".part");
        try {
          long have = total > 0 ? part.length() : 0;
          if (have > 0 && have < total) {
            body.close();
            active = body = RemoteTracks.open(this, uri, have);
          } else have = 0;
          long used = occupied - part.length() - target.length();
          if (used + Math.max(total, 0) > limit)
            throw new Full("저장 한도가 부족합니다. 저장한 곡을 정리하거나 한도를 늘려 주세요.");
          if (dir.getUsableSpace() < Math.max(total, 0) - have + SPARE)
            throw new Full("기기의 저장 공간이 부족합니다. 공간을 비운 뒤 다시 시도해 주세요.");
          p.currentTotal = total;
          p.current = have;
          try (FileOutputStream out = new FileOutputStream(part, have > 0)) {
            byte[] b = new byte[131072];
            for (int n; (n = body.in.read(b)) != -1; ) {
              if (token.get()) throw new InterruptedIOException();
              if (used + have + n > limit)
                throw new Full("저장 한도가 부족합니다. 저장한 곡을 정리하거나 한도를 늘려 주세요.");
              try {
                out.write(b, 0, n);
              } catch (IOException full) {
                throw new Full("기기의 저장 공간이 부족합니다. 공간을 비운 뒤 다시 시도해 주세요.");
              }
              have += n;
              p.current = have;
              tell();
            }
            out.getFD().sync();
          }
          if (have == 0) throw new Failure(Problem.ANSWER);
          if (total >= 0 && have != total) throw new Failure(Problem.DROPPED);
          if (!part.renameTo(target)) throw new Full("기기의 저장 공간을 확인해 주세요.");
          occupied = used + have;
          return;
        } finally {
          active = null;
          body.close();
        }
      } catch (Full e) {
        throw e;
      } catch (IOException e) {
        if (token.get() || !RemoteFiles.failure(e).problem.retry || attempt >= 3) throw e;
        SystemClock.sleep(1500L * attempt);
      }
    }
  }

  /** The song as the library shows it. It keeps the ID it had while it was streamed. */
  static Track describe(Context c, Item item, File target) {
    Track known = Library.catalog(c).find(RemoteTracks.id(item.uri())), t;
    String address = Uri.fromFile(target).toString();
    try {
      t = Library.empty(c).add(Uri.parse(address));
    } catch (Exception unknownFormat) {
      t = new Track();
      t.uri = address;
      t.title = RemoteTracks.stem(item.name());
      t.artist = "알 수 없는 아티스트";
      t.album = "앨범 없음";
      t.format = RemoteFiles.extension(item.path).toUpperCase(Locale.ROOT);
    }
    URI file = URI.create("x://x" + item.path);
    RemoteLogins.Login l = RemoteLogins.find(c, item.login);
    t.id = RemoteTracks.id(item.uri());
    if (l != null) t.mediaDocument = RemoteTracks.folder(l, file) + "/" + item.name();
    String folder = RemoteFiles.title(RemoteFiles.parent(file));
    if (t.album.equals("앨범 없음") && !folder.isEmpty()) t.album = folder;
    if (known != null) {
      t.favorite = known.favorite;
      t.lyrics = known.lyrics;
      LyricData.copyInfo(known, t);
      if (t.art.isEmpty()) t.art = known.art;
    }
    if (t.lyrics.isEmpty() && !item.words.isEmpty())
      try (Body body = RemoteTracks.open(c, Uri.parse(RemoteTracks.SCHEME + "://" + item.login + item.words), 0)) {
        t.lyrics = MusicFiles.validText(
            new String(Library.readBytes(body.in, 2_000_000), StandardCharsets.UTF_8).replace("\ufeff", ""));
      } catch (IOException noWords) {
        // The song is still worth keeping.
      }
    return t;
  }

  private void add(List<Track> tracks) {
    if (!tracks.isEmpty()) ui.post(() -> add(getApplicationContext(), tracks));
  }

  /** On the main thread. A song that is already in a playlist now plays from the phone. */
  static void add(Context c, List<Track> tracks) {
    Library library = LibraryStore.get(c).editing();
    boolean fresh = false;
    for (Track t : tracks) {
      Track old = library.own(t.id);
      if (old == null && library.byDocument(t.uri) == null) {
        library.append(t);
        fresh = true;
      } else if (old != null && !old.uri.equals(t.uri)) {
        Track next = old.copy();
        next.uri = t.uri;
        next.mediaDocument = t.mediaDocument;
        next.missing = false;
        if (next.duration == 0) next.duration = t.duration;
        if (next.art.isEmpty()) next.art = t.art;
        if (next.lyrics.isEmpty()) next.lyrics = t.lyrics;
        library.replace(next);
        fresh = true;
      }
    }
    if (!fresh) return;
    library.save();
    MainActivity a = LyricJob.screen.get();
    if (a != null && !a.destroyed && a.visibleScreen) a.render();
  }

  /** Files that earlier versions kept outside the library. */
  static void adopt(MainActivity a, List<File> files, Runnable done) {
    SharedPreferences names = a.getSharedPreferences("music_servers", 0);
    RemoteLogins.work.execute(() -> {
      List<Track> tracks = new ArrayList<>();
      int failed = 0;
      for (File f : files) {
        String title = names.getString("file." + f.getName(), f.getName());
        try {
          File home = f;
          if (!owns(a, f)) {
            // The cache may be emptied by the system at any time.
            home = new File(root(a), f.getName());
            if (!root(a).isDirectory() && !root(a).mkdirs() || !f.renameTo(home)) throw new IOException();
          }
          Track t = Library.empty(a).add(Uri.fromFile(home));
          if (t.title.equals(RemoteTracks.stem(home.getName()))) t.title = RemoteTracks.stem(title);
          String inside = home.getPath().substring(root(a).getPath().length() + 1);
          int cut = inside.indexOf('/');
          RemoteLogins.Login l = cut < 0 ? null : RemoteLogins.find(a, inside.substring(0, cut));
          t.mediaDocument = l == null ? "음악 서버/이전에 저장한 곡/" + title.replace('/', '_')
              : "음악 서버/" + l.name.replace('/', '_') + inside.substring(cut);
          tracks.add(t);
        } catch (Exception e) {
          failed++;
        }
      }
      int bad = failed;
      a.organizer.ui(() -> {
        add(a, tracks);
        a.toast(bad == 0 ? "보관함에 추가했습니다" : "일부 파일은 열 수 없어 추가하지 못했습니다");
        done.run();
      });
    });
  }

  @Override public void onTimeout(int id, int type) {
    if (progress != null) progress.stopped = "저장 시간이 길어져 멈췄습니다. 이어받기를 눌러 주세요.";
    cancel();
    finished();
  }
}
