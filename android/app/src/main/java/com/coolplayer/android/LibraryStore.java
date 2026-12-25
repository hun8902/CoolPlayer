package com.coolplayer.android;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** One serial writer for the entire process. All published track objects are snapshots. */
final class LibraryStore {
  static final ExecutorService writer = Executors.newSingleThreadExecutor();

  @android.annotation.SuppressLint("StaticFieldLeak") // Only the application context is retained.
  private static LibraryStore instance;

  static synchronized LibraryStore get(Context c) {
    if (instance == null) instance = new LibraryStore(c.getApplicationContext(), c.getFilesDir());
    return instance;
  }

  final Context context;
  final File primary, backup, legacy, marker;
  private SQLiteDatabase db, mirror;
  private volatile Library view;
  volatile Exception failure;
  private long revision;

  synchronized long nextRevision() {
    return revision + 1;
  }

  private final Handler main = new Handler(Looper.getMainLooper());

  interface Result {
    void complete(boolean ok);
  }

  LibraryStore(Context c, File dir) {
    context = c.getApplicationContext();
    primary = new File(dir, "catalog.db");
    backup = new File(dir, "catalog.backup.db");
    legacy = new File(dir, "library.json");
    marker = new File(dir, "catalog.ready");
    open();
  }

  private SQLiteDatabase connect(File file, boolean create) {
    if (!create && (!file.isFile() || file.length() == 0))
      throw new IllegalStateException("Missing catalog");
    // Never allow the platform's default corruption handler to delete the only copy.
    SQLiteDatabase d =
        SQLiteDatabase.openDatabase(
            file.getPath(),
            null,
            SQLiteDatabase.OPEN_READWRITE | (create ? SQLiteDatabase.CREATE_IF_NECESSARY : 0),
            corrupt -> android.util.Log.e("CoolPlayer", "Unreadable catalog retained"));
    try {
      if (create) {
        d.execSQL(
            "CREATE TABLE songs(id TEXT PRIMARY KEY, ordinal INTEGER, metadata TEXT NOT NULL)");
        d.execSQL(
            "CREATE TABLE lyrics(id TEXT, part INTEGER, body TEXT NOT NULL, PRIMARY KEY(id,part))");
        d.execSQL("CREATE TABLE state(rev INTEGER, total INTEGER, lists TEXT NOT NULL)");
        d.setVersion(1);
      }
      if (d.getVersion() != 1 || !d.isDatabaseIntegrityOk())
        throw new IllegalStateException("Invalid catalog");
      return d;
    } catch (RuntimeException e) {
      d.close();
      throw e;
    }
  }

  private void open() {
    try {
      if (primary.exists() || marker.exists() || backup.exists()) {
        db = connect(primary, false);
        Library loaded = read(db, false);
        revision = version(db);
        view = loaded;
      } else {
        Library initial = Library.empty(context);
        if (legacy.exists())
          initial.decode(new String(Files.readAllBytes(legacy.toPath()), StandardCharsets.UTF_8));
        else if (context.getSharedPreferences("settings", 0).getBoolean("experienceSongsV4", false))
          throw new IOException("Existing library is missing");
        initial.initializeDemos();
        initial.reindex();
        db = createFrom(primary, initial, 1);
        view = read(db);
        revision = 1;
      }
      if (primary.getParentFile().equals(context.getFilesDir()))
        LibraryArchive.recover(context, revision);
      if (!marker.exists()) marker.createNewFile();
      context
          .getSharedPreferences("settings", 0)
          .edit()
          .putBoolean("experienceSongsV4", true)
          .putBoolean("morningBlueCoverV1", true)
          .apply();
      try {
        if (backup.exists()) {
          try {
            mirror = connect(backup, false);
            if (version(mirror) != revision) {
              mirror.close();
              mirror = null;
            }
          } catch (Exception badBackup) {
            if (mirror != null) mirror.close();
            mirror = null;
            android.util.Log.w("CoolPlayer", "Rebuilding invalid backup", badBackup);
          }
        }
        if (mirror == null) {
          hydrate();
          mirror = createFrom(backup, view, revision);
        }
      } catch (Exception e) {
        disableMirror(e);
      }
      editor = null;
      failure = null;
    } catch (Exception e) {
      fail(e);
      view = Library.empty(context);
      close();
    }
  }

  synchronized void close() {
    if (db != null) db.close();
    if (mirror != null) mirror.close();
    db = null;
    mirror = null;
  }

  /** Only called from the recovery prompt, after an explicit choice. */
  synchronized boolean retry(boolean useBackup) {
    if (failure == null) return true;
    close();
    try {
      if (useBackup) {
        Library safe;
        if (backup.exists()) {
          try (SQLiteDatabase b = connect(backup, false)) {
            safe = read(b);
          }
        } else if (legacy.exists()) {
          safe = Library.empty(context);
          safe.decode(new String(Files.readAllBytes(legacy.toPath()), StandardCharsets.UTF_8));
        } else return false;
        try (SQLiteDatabase restored = createFrom(primary, safe, System.currentTimeMillis())) {
          read(restored);
        }
      }
      open();
    } catch (Exception e) {
      fail(e);
    }
    return failure == null;
  }

  private static long version(SQLiteDatabase d) {
    return android.database.DatabaseUtils.longForQuery(d, "SELECT rev FROM state", null);
  }

  private SQLiteDatabase createFrom(File file, Library lib, long rev) throws Exception {
    File stage = new File(file.getParentFile(), file.getName() + "-" + UUID.randomUUID() + ".new");
    try {
      try (SQLiteDatabase fresh = connect(stage, true)) {
        commit(fresh, lib, null, rev);
        read(fresh);
      }
    } catch (Exception e) {
      SQLiteDatabase.deleteDatabase(stage);
      throw e;
    }
    Files.deleteIfExists(new File(stage.getPath() + "-journal").toPath());
    String suffix = ".saved-" + System.currentTimeMillis();
    for (String tail : new String[] {"", "-journal", "-wal", "-shm"}) {
      File prev = new File(file.getPath() + tail);
      if (prev.exists())
        Files.move(prev.toPath(), new File(file.getPath() + suffix + tail).toPath());
    }
    Files.move(stage.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE);
    return connect(file, false);
  }

  private Library read(SQLiteDatabase d) throws Exception {
    return read(d, true);
  }

  private Library read(SQLiteDatabase d, boolean withLyrics) throws Exception {
    Library lib = Library.empty(context);
    try (Cursor rows = d.rawQuery("SELECT id,metadata FROM songs ORDER BY ordinal", null)) {
      while (rows.moveToNext()) {
        Library.Track t = Library.checked(new JSONObject(rows.getString(1)));
        if (!rows.getString(0).equals(t.id)) throw new IOException("Mismatched ID");
        lib.tracks.add(t);
      }
    }
    lib.reindex();
    lib.hydrated = withLyrics;
    if (withLyrics) readLyrics(d, lib);
    try (Cursor state = d.rawQuery("SELECT total,length(lists) FROM state", null)) {
      if (state.getCount() != 1 || !state.moveToFirst() || lib.tracks.size() != state.getInt(0))
        throw new IOException("Incomplete library");
      int length = state.getInt(1);
      StringBuilder lists = new StringBuilder();
      for (int offset = 1; offset <= length; offset += 64000)
        lists.append(
            android.database.DatabaseUtils.stringForQuery(
                d,
                "SELECT substr(lists,?,64000) FROM state",
                new String[] {Integer.toString(offset)}));
      lib.decodePlaylists(new JSONObject(lists.toString()));
    }
    return lib;
  }

  private static void readLyrics(SQLiteDatabase d, Library lib) throws Exception {
    try (Cursor words = d.rawQuery("SELECT id,part,body FROM lyrics ORDER BY id,part", null)) {
      Library.Track last = null;
      StringBuilder text = new StringBuilder();
      int part = 0;
      while (words.moveToNext()) {
        Library.Track t = lib.own(words.getString(0));
        if (t == null) throw new IOException("Orphan lyric");
        if (t != last) {
          if (last != null) last.lyrics = text.toString();
          text.setLength(0);
          last = t;
          part = 0;
        }
        if (part++ != words.getInt(1)) throw new IOException("Missing lyric");
        text.append(words.getString(2));
      }
      if (last != null) last.lyrics = text.toString();
    }
    for (Library.Track t : lib.tracks)
      if (t.expectedLength >= 0 && t.expectedLength != t.lyrics.length())
        throw new IOException("Lyric text length mismatch");
  }

  // Android Auto and home widgets only need metadata. Load text on the editor's worker.
  private void hydrate() throws Exception {
    if (view.hydrated) return;
    Library full = view.copy();
    readLyrics(db, full);
    full.hydrated = true;
    view = full;
  }

  private static void put(SQLiteDatabase d, Library.Track t, int ordinal, boolean writeLyrics)
      throws Exception {
    JSONObject meta = t.json();
    meta.remove("lyrics");
    meta.put("lyricsLength", t.lyrics.length());
    d.execSQL(
        "INSERT OR REPLACE INTO songs VALUES(?,?,?)",
        new Object[] {t.id, ordinal, meta.toString()});
    if (!writeLyrics) return;
    d.delete("lyrics", "id=?", new String[] {t.id});
    // Keep chunks below CursorWindow limits, including multi-byte Korean text.
    for (int start = 0, part = 0; start < t.lyrics.length(); part++) {
      int end = Math.min(t.lyrics.length(), start + 64000);
      if (end < t.lyrics.length() && Character.isHighSurrogate(t.lyrics.charAt(end - 1))) end--;
      d.execSQL(
          "INSERT INTO lyrics VALUES(?,?,?)",
          new Object[] {t.id, part, t.lyrics.substring(start, end)});
      start = end;
    }
  }

  private static void commit(SQLiteDatabase d, Library now, Library prior, long rev)
      throws Exception {
    d.beginTransaction();
    try {
      if (prior != null)
        for (Library.Track old : prior.tracks)
          if (now.own(old.id) == null) {
            d.delete("songs", "id=?", new String[] {old.id});
            d.delete("lyrics", "id=?", new String[] {old.id});
          }
      int n = 0;
      for (Library.Track t : now.tracks) {
        Library.Track old = prior == null ? null : prior.own(t.id);
        if (old == null || !old.same(t)) put(d, t, n, old == null || !old.lyrics.equals(t.lyrics));
        else if (n >= prior.tracks.size() || prior.tracks.get(n) != old)
          d.execSQL("UPDATE songs SET ordinal=? WHERE id=?", new Object[] {n, t.id});
        n++;
      }
      JSONObject lists = new JSONObject();
      for (String name : now.playlists.keySet())
        lists.put(name, new JSONArray(now.playlists.get(name)));
      d.delete("state", null, null);
      d.execSQL("INSERT INTO state VALUES(?,?,?)", new Object[] {rev, n, lists.toString()});
      d.setTransactionSuccessful();
    } finally {
      d.endTransaction();
    }
  }

  private static void update(SQLiteDatabase d, Library.Track t, boolean lyrics, long rev)
      throws Exception {
    d.beginTransaction();
    try {
      int ordinal =
          (int)
              android.database.DatabaseUtils.longForQuery(
                  d, "SELECT ordinal FROM songs WHERE id=?", new String[] {t.id});
      put(d, t, ordinal, lyrics);
      d.execSQL("UPDATE state SET rev=?", new Object[] {rev});
      d.setTransactionSuccessful();
    } finally {
      d.endTransaction();
    }
  }

  private Library editor;
  volatile Library undo;
  final ArrayDeque<Library> undoStack = new ArrayDeque<>();

  synchronized List<Library> retained() {
    return new ArrayList<>(undoStack);
  }

  synchronized void remember(Library before) {
    undoStack.push(before);
    int limit = Math.max(1, Math.min(10, 30000 / Math.max(1, before.tracks.size())));
    while (undoStack.size() > limit) undoStack.removeLast();
    undo = before;
  }

  boolean skipUndo;

  synchronized void irreversible() {
    undoStack.clear();
    undo = null;
    skipUndo = true;
  }

  void undo(MainActivity a) {
    Library before = undo;
    if (before == null) {
      a.toast("취소할 변경이 없습니다.");
      return;
    }
    Library now = a.library;
    for (Library.Track t : before.tracks) {
      Library.Track live = now.own(t.id);
      if (live != null && !live.merged.equals(t.merged)) {
        live.merged = t.merged;
        live.favorite = t.favorite;
        live.art = t.art;
        live.lyrics = t.lyrics;
        live.lyricUri = t.lyricUri;
        LyricData.copyInfo(t, live);
      }
      if (live == null) {
        now.append(t.copy());
        FolderSync.exclude(context, t, false);
      }
    }
    Map<String, Integer> order = new HashMap<>();
    for (int i = 0; i < before.tracks.size(); i++) order.put(before.tracks.get(i).id, i);
    now.tracks.sort(Comparator.comparingInt(t -> order.getOrDefault(t.id, Integer.MAX_VALUE)));
    now.playlists.clear();
    for (Map.Entry<String, ArrayList<String>> pair : before.playlists.entrySet())
      now.playlists.put(pair.getKey(), new ArrayList<>(pair.getValue()));
    synchronized (this) {
      undoStack.poll();
      undo = undoStack.peek();
      skipUndo = true;
    }
    now.save();
    a.playlistFilter = "";
    a.render();
    a.toast("마지막 보관함 변경을 취소했습니다.");
  }

  synchronized Library editing() {
    if (editor == null) {
      try {
        hydrate();
        editor = view.copy();
      } catch (Exception e) {
        fail(e);
        editor = Library.empty(context);
      }
    }
    return editor;
  }

  Library catalog() {
    return view;
  }

  synchronized void save(Library source, Library.Track changed, Result result) {
    if (RemoteTracks.saved(source, changed, result)) return;
    if (failure != null || !view.hydrated || source != editor) {
      respond(result, false);
      return;
    }
    Library previous = view;
    Library.Track single = changed == null ? null : changed.copy();
    Library.Track old = single == null ? null : previous.own(single.id);
    if (single != null && old == null) {
      respond(result, false);
      return;
    }
    Library next = single == null ? source.copy() : previous;
    boolean removed = single == null && previous.tracks.size() > next.tracks.size();
    boolean listsChanged = single == null && !previous.playlists.equals(next.playlists);
    if (single == null) {
      if (!skipUndo && (listsChanged || previous.tracks.size() > next.tracks.size()))
        remember(previous);
      skipUndo = false;
    }
    if (single != null) next.replace(single);
    view = next;
    long rev = ++revision;
    // Freeze structural edits before releasing the UI. Later point edits must not mutate this
    // write.
    Library snapshot = single == null ? next.snapshot() : null;
    writer.execute(
        () -> {
          if (failure != null) {
            respond(result, false);
            return;
          }
          try {
            if (single == null) commit(db, snapshot, previous, rev);
            else update(db, single, !old.lyrics.equals(single.lyrics), rev);
          } catch (Exception e) {
            fail(e);
            respond(result, false);
            return;
          }
          respond(result, true);
          if (mirror != null)
            try {
              if (single == null) commit(mirror, snapshot, previous, rev);
              else update(mirror, single, !old.lyrics.equals(single.lyrics), rev);
            } catch (Exception e) {
              disableMirror(e);
            }
          if (removed && primary.getParentFile().equals(context.getFilesDir()))
            StorageCare.auto(context);
          if (listsChanged) main.post(() -> PlaylistWidget.updateAll(context));
          if (single == null) main.post(PlaybackService::libraryChanged);
        });
  }

  private void respond(Result result, boolean ok) {
    if (result != null) main.post(() -> result.complete(ok));
  }

  private void disableMirror(Exception e) {
    android.util.Log.w("CoolPlayer", "Backup unavailable", e);
    if (mirror != null) mirror.close();
    mirror = null;
    notifyUser("보관함 백업에 실패했습니다. 저장 공간을 확인해 주세요.");
  }

  private void notifyUser(String text) {
    main.post(
        () ->
            android.widget.Toast.makeText(
                    context, AppLanguage.text(context, text), android.widget.Toast.LENGTH_LONG)
                .show());
  }

  private void fail(Exception e) {
    failure = e;
    android.util.Log.e("CoolPlayer", "Library protected", e);
    notifyUser("보관함을 열거나 저장하지 못했습니다. 원본을 보호하기 위해 저장을 중지했습니다.");
  }
}
