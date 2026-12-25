package com.coolplayer.android;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import com.coolplayer.android.Library.Track;
import com.coolplayer.android.RemoteFiles.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/**
 * Songs that were opened from a server and are not part of the library. The queue, the player and the
 * notification find them by ID like any other song. Their address names the saved login, never the
 * server or the password.
 */
final class RemoteTracks {
  static final String SCHEME = "coolnas", PREFIX = "nas-";
  private static final int KEEP = 4000;
  private static final ExecutorService disk = Executors.newSingleThreadExecutor();
  private static LinkedHashMap<String, Track> shelf;
  /** Lyric files seen next to a song, for as long as the app runs. */
  private static final Map<String, URI> words = new ConcurrentHashMap<>();
  private static boolean writing;

  static boolean is(String id) { return id != null && id.startsWith(PREFIX); }

  static boolean remote(String uri) { return uri != null && uri.startsWith(SCHEME + "://"); }

  /** False for a song that was saved: it keeps its id but is a file by then. */
  static boolean remote(androidx.media3.common.MediaItem item) {
    return item != null && item.localConfiguration != null && SCHEME.equals(item.localConfiguration.uri.getScheme());
  }

  static boolean valid(String uri) {
    return uri.matches(SCHEME + "://[0-9a-z]{8,40}/[^?#\\s]+") && RemoteFiles.safePath(Uri.parse(uri).getPath());
  }

  static String uri(String login, URI file) { return SCHEME + "://" + login + file.getRawPath(); }

  static String id(String uri) {
    try {
      StringBuilder s = new StringBuilder(PREFIX);
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(uri.getBytes(StandardCharsets.UTF_8));
      for (int i = 0; i < 16; i++) s.append(String.format(Locale.ROOT, "%02x", hash[i] & 255));
      return s.toString();
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  static RemoteLogins.Login login(Context c, Uri uri) throws Failure {
    RemoteLogins.Login l = SCHEME.equals(uri.getScheme()) ? RemoteLogins.find(c, uri.getHost()) : null;
    if (l == null) throw new Failure(Problem.FORGOTTEN);
    return l;
  }

  /** Opens a stored song, after checking that the phone may use the network for it now. */
  static Body open(Context c, Uri uri, long from) throws IOException {
    RemoteLogins.Login l = login(c, uri);
    URI file = RemoteFiles.at(l.root(), uri.getEncodedPath());
    Problem blocked = RemoteLogins.blocked(c, file);
    if (blocked != null) throw new Failure(blocked);
    return RemoteLogins.open(c, l).open(file, from);
  }

  private static File file(Context c) { return new File(c.getNoBackupFilesDir(), "server-songs.json"); }

  private static LinkedHashMap<String, Track> shelf(Context c) {
    if (shelf != null) return shelf;
    shelf = new LinkedHashMap<>();
    try {
      JSONArray all = new JSONArray(new String(new AtomicFile(file(c)).readFully(), StandardCharsets.UTF_8));
      for (int i = 0; i < all.length(); i++) {
        Track t = Library.checked(all.getJSONObject(i));
        if (is(t.id) && valid(t.uri)) shelf.put(t.id, t);
      }
    } catch (FileNotFoundException first) {
      // Nothing has been opened yet.
    } catch (IOException | JSONException e) {
      android.util.Log.w("CoolPlayer", "Server songs could not be read");
    }
    return shelf;
  }

  static Track find(Context c, String id) {
    if (!is(id)) return null;
    synchronized (RemoteTracks.class) {
      return shelf(c).get(id);
    }
  }

  static synchronized void keep(Context c, Track t) {
    LinkedHashMap<String, Track> all = shelf(c);
    all.remove(t.id);
    all.put(t.id, t);
    write(c);
  }

  /** The songs of one folder, ready for the queue. What was learned about them before is kept. */
  static List<Track> put(Context c, RemoteLogins.Login l, List<Entry> songs, List<Entry> listing) {
    Map<String, URI> texts = new HashMap<>();
    for (Entry e : listing)
      if (!e.folder && RemoteFiles.words(e.name)) {
        String stem = stem(e.name).toLowerCase(Locale.ROOT);
        if (e.extension().equals("lrc")) texts.put(stem, e.uri);
        else texts.putIfAbsent(stem, e.uri);
      }
    List<Track> out = new ArrayList<>();
    Library catalog = Library.catalog(c);
    synchronized (RemoteTracks.class) {
      LinkedHashMap<String, Track> all = shelf(c);
      for (Entry e : songs) {
        if (e.folder || !RemoteFiles.song(e.uri.getPath())) continue;
        String uri = uri(l.id, e.uri), id = id(uri);
        Track t = catalog.own(id);
        if (t == null) {
          t = all.remove(id);
          if (t == null) t = fresh(l, e, id, uri);
          all.put(id, t);
        }
        URI side = texts.get(stem(e.name).toLowerCase(Locale.ROOT));
        if (side != null) words.put(id, side);
        out.add(t);
      }
      write(c);
    }
    return out;
  }

  static String stem(String name) { return name.replaceFirst("\\.[^.]+$", ""); }

  static String folder(RemoteLogins.Login l, URI file) {
    String path = java.text.Normalizer.normalize(file.getPath(), java.text.Normalizer.Form.NFC);
    return "음악 서버/" + l.name.replace('/', '_') + path.substring(0, path.lastIndexOf('/'));
  }

  private static Track fresh(RemoteLogins.Login l, Entry e, String id, String uri) {
    Track t = new Track();
    t.id = id;
    t.uri = uri;
    t.title = RemoteFiles.song(e.name) ? stem(e.name) : e.name;
    t.artist = "알 수 없는 아티스트";
    URI folder = RemoteFiles.parent(e.uri);
    String album = RemoteFiles.title(folder);
    t.album = album.isEmpty() ? l.name : album;
    t.format = e.extension().toUpperCase(Locale.ROOT);
    t.mediaDocument = folder(l, e.uri) + "/" + RemoteFiles.title(e.uri);
    return t;
  }

  static URI words(String id) { return words.get(id); }

  private static void write(Context c) {
    if (writing) return;
    writing = true;
    Context app = c.getApplicationContext();
    disk.execute(() -> {
      // One write for a burst of changes.
      android.os.SystemClock.sleep(400);
      JSONArray all = new JSONArray();
      List<String> covers = new ArrayList<>();
      Library catalog = Library.catalog(app);
      synchronized (RemoteTracks.class) {
        writing = false;
        for (Iterator<Track> i = shelf.values().iterator(); shelf.size() > KEEP && i.hasNext(); ) {
          Track old = i.next();
          i.remove();
          words.remove(old.id);
          if (!old.art.isEmpty() && catalog.own(old.id) == null) covers.add(old.art);
        }
        for (Track t : shelf.values()) {
          RemoteLogins.Login l = RemoteLogins.find(app, Uri.parse(t.uri).getHost());
          if (l == null || l.temporary) continue;
          try {
            all.put(t.json());
          } catch (JSONException impossible) {
            // Every value is a plain string or number.
          }
        }
      }
      for (String path : covers)
        if (is(new File(path).getName()) && !new File(path).delete())
          android.util.Log.w("CoolPlayer", "A cover could not be removed");
      AtomicFile f = new AtomicFile(file(app));
      FileOutputStream out = null;
      try {
        out = f.startWrite();
        out.write(all.toString().getBytes(StandardCharsets.UTF_8));
        f.finishWrite(out);
      } catch (IOException e) {
        if (out != null) f.failWrite(out);
      }
    });
  }

  /** A song someone put in a playlist stays with the library. */
  static void adopt(Library library) {
    for (List<String> ids : library.playlists.values())
      for (String id : ids)
        if (is(id) && library.own(id) == null) {
          Track t = find(library.context, id);
          if (t != null) library.append(t.copy());
        }
  }

  /** @return true when the change was to a song outside the library and is taken care of here. */
  static boolean saved(Library source, Track t, LibraryStore.Result result) {
    if (t == null || !is(t.id) || source.own(t.id) != null) return false;
    if (t.favorite) {
      source.append(t.copy());
      source.save(null, result);
    } else {
      keep(source.context, t);
      if (result != null)
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> result.complete(true));
    }
    return true;
  }
}
