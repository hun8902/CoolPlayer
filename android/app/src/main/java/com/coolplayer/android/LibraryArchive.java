package com.coolplayer.android;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Portable metadata only. Never extract a ZIP path, or import a filesystem path as a source. */
final class LibraryArchive {
  static final int MAX_JSON = 32 * 1024 * 1024, MAX_ART = 16 * 1024 * 1024;
  static final long MAX_BYTES = 1024L * 1024 * 1024;
  final Library library;
  final JSONArray history = new JSONArray();
  final JSONObject settings = new JSONObject(), positions = new JSONObject();
  final Set<String> roots = new LinkedHashSet<>(), skipped = new HashSet<>();
  final List<File> created = new ArrayList<>();

  LibraryArchive(Library lib) {
    library = lib;
  }

  static SharedPreferences journal(Context c) {
    return c.getSharedPreferences("archive_journal", 0);
  }

  static void recover(Context c, long revision) throws Exception {
    SharedPreferences pending = journal(c);
    if (!pending.contains("expected")) return;
    if (revision < pending.getLong("expected", 0)) {
      try (InputStream in = new FileInputStream(previous(c))) {
        LibraryArchive old = read(c, in);
        try {
          old.installExtras(c);
        } finally {
          old.discard();
        }
      }
    }
    if (!pending.edit().clear().commit()) throw new IOException("복원 기록을 확인하세요.");
  }

  static File previous(Context c) {
    return new File(c.getNoBackupFilesDir(), "before-restore.zip");
  }

  static String kind(String k) {
    if (k.startsWith("offset:")) return "long";
    if (k.startsWith("studio.route.") || k.equals("studio.stop") || k.equals("studio.watch"))
      return "";
    if (k.startsWith("studio.")
        || k.startsWith("tone.")
        || k.startsWith("preset.")
        || k.equals("language")
        || k.equals("theme")
        || k.equals("carBluetoothAddress")) return "string";
    if (Arrays.asList("sort", "albumSort", SessionKeys.PREF, "eqPreset", "targetLufs", "lyricFontSize").contains(k)) return "int";
    if (Arrays.asList(
            "normalize",
            "limitGain",
            "albumGain",
            "advancedEq",
            "skipSilence",
            "follow",
            "chargeOnly",
            "rememberLong",
            "pauseDisconnect",
            "sortDown",
            "albumSortDown",
            "keepPlaying", EndlessQueue.PREF, LyricTranslate.MEANING, LyricTranslate.SOUND,
            "resumeConnect")
        .contains(k)) return "bool";
    return "";
  }

  static void transfer(JSONObject src, SharedPreferences.Editor target, boolean resume)
      throws Exception {
    for (Iterator<String> keys = src.keys(); keys.hasNext(); ) {
      String k = keys.next();
      Object value = src.get(k);
      switch (resume ? "long" : kind(k)) {
        case "bool":
          if (!(value instanceof Boolean)) throw new IOException();
          target.putBoolean(k, (boolean) value);
          break;
        case "int":
          int n = src.getInt(k);
          if (n < -100
              || n > 512
              || k.equals("eqPreset") && (n < 0 || n >= AppEqualizer.NAMES.length)
              || k.equals("lyricFontSize") && (n < 8 || n > 100)
              || k.equals("targetLufs") && (n > 0 || n < -70)) throw new IOException();
          target.putInt(k, n);
          break;
        case "string":
          if (!(value instanceof String)) throw new IOException();
          target.putString(k, (String) value);
          break;
        case "long":
          target.putLong(k, src.getLong(k));
          break;
        default:
          throw new IOException("잘못된 설정");
      }
    }
  }

  static void content(String raw) throws IOException {
    Uri uri = Uri.parse(raw);
    if (!"content".equals(uri.getScheme())
        || uri.getAuthority() == null
        || uri.getAuthority().contains("@")
        || uri.getAuthority().startsWith("com.coolplayer.android"))
      throw new IOException("허용되지 않은 파일 주소");
  }

  static String source(Context c, String raw) throws Exception {
    Uri uri = Uri.parse(raw);
    if ("file".equals(uri.getScheme())) {
      String name = uri.getLastPathSegment();
      if (!"amazing-grace.mp3".equals(name) && !"morning-blue.mp3".equals(name))
        throw new IOException("문서 선택기로 추가한 파일만 복원할 수 있습니다.");
      return Uri.fromFile(new File(new File(c.getFilesDir(), "experience"), name)).toString();
    }
    if (!RemoteTracks.valid(raw)) content(raw);
    return raw;
  }

  static LibraryArchive capture(Context c, Library lib) throws Exception {
    LibraryArchive data = new LibraryArchive(lib);
    for (Map.Entry<String, ?> e : c.getSharedPreferences("settings", 0).getAll().entrySet())
      if (!kind(e.getKey()).isEmpty()) data.settings.put(e.getKey(), e.getValue());
    for (Map.Entry<String, ?> e : c.getSharedPreferences("positions", 0).getAll().entrySet())
      if (lib.find(e.getKey()) != null) data.positions.put(e.getKey(), e.getValue());
    data.roots.addAll(FolderSync.trees(c));
    for (String k : FolderSync.prefs(c).getAll().keySet())
      if (k.startsWith("skip:")) data.skipped.add(k);
    try (Cursor row = Listening.database(c).rawQuery("SELECT * FROM daily", null)) {
      while (row.moveToNext()) {
        JSONArray line = new JSONArray().put(row.getString(0));
        for (int i = 1; i < 9; i++) line.put(row.getLong(i));
        data.history.put(line);
      }
    }
    return data;
  }

  void write(OutputStream output) throws Exception {
    Context c = library.context;
    Map<String, String> art = new LinkedHashMap<>();
    JSONArray tracks = new JSONArray();
    JSONObject lists = new JSONObject();
    for (Map.Entry<String, ArrayList<String>> e : library.playlists.entrySet())
      lists.put(e.getKey(), new JSONArray(e.getValue()));
    for (Library.Track t : library.tracks) {
      JSONObject entry = t.json();
      Uri uri = Uri.parse(t.uri);
      if ("file".equals(uri.getScheme())
          && !Arrays.asList("morning-blue.mp3", "amazing-grace.mp3")
              .contains(uri.getLastPathSegment())) {
        entry
            .put("uri", "content://unlinked.invalid/" + Uri.encode(MusicFiles.key(t.uri)))
            .put("missing", true);
      } else entry.put("uri", source(c, t.uri));
      entry.put("art", "");
      entry.put("syncArt", "");
      entry.put("stamp", "");
      if (!t.lyricUri.isEmpty() && !"content".equals(Uri.parse(t.lyricUri).getScheme()))
        entry.put("lyricUri", "");
      if (!t.art.isEmpty() && new File(t.art).isFile()) {
        File f = new File(t.art);
        if (!f.getCanonicalPath().startsWith(c.getFilesDir().getCanonicalPath() + "/")
            || !f.getName().matches(".*\\.(jpg|png)"))
          throw new IOException(String.format(AppLanguage.text(c, "표지를 확인하세요 · %s"), t.title));
        entry.put("art", art.computeIfAbsent(t.art, k -> "art/" + art.size()));
      }
      tracks.put(entry);
    }
    JSONObject manifest =
        new JSONObject()
            .put("schema", 1)
            .put("tracks", tracks)
            .put("playlists", lists)
            .put("history", history)
            .put("settings", settings)
            .put("positions", positions)
            .put("trees", new JSONArray(roots))
            .put("skip", new JSONArray(skipped));
    byte[] json = manifest.toString().getBytes(StandardCharsets.UTF_8);
    if (json.length > MAX_JSON) throw new IOException("백업 목록이 너무 큽니다.");
    long size = json.length;
    try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(output))) {
      zip.putNextEntry(new ZipEntry("library.json"));
      zip.write(json);
      zip.closeEntry();
      for (Map.Entry<String, String> e : art.entrySet()) {
        File f = new File(e.getKey());
        size += f.length();
        if (size > MAX_BYTES || f.length() > MAX_ART) throw new IOException("표지 용량 한도 초과");
        zip.putNextEntry(new ZipEntry(e.getValue()));
        Files.copy(f.toPath(), zip);
        zip.closeEntry();
      }
      zip.putNextEntry(new ZipEntry("complete"));
      zip.closeEntry();
    }
  }

  static LibraryArchive read(Context c, InputStream input) throws Exception {
    LibraryArchive data = new LibraryArchive(Library.empty(c));
    try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(input))) {
      ZipEntry first = zip.getNextEntry();
      if (first == null || !"library.json".equals(first.getName()))
        throw new IOException("Cool Player 백업이 아닙니다.");
      byte[] bytes = Library.readBytes(zip, MAX_JSON);
      JSONObject m = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
      long size = bytes.length;
      if (m.getInt("schema") != 1) throw new IOException("지원하지 않는 백업 버전");
      JSONArray items = m.getJSONArray("tracks");
      Map<String, List<Library.Track>> art = new LinkedHashMap<>();
      for (int i = 0; i < items.length(); i++) {
        Library.Track t = Library.checked(items.getJSONObject(i));
        if (!t.id.matches("[A-Za-z0-9_-]{1,128}")
            || t.duration < 0
            || t.duration > 31536000000L
            || t.json().put("lyrics", "").toString().length() > 100000)
          throw new IOException("잘못된 곡 정보");
        t.uri = source(c, t.uri);
        t.fileStamp = "";
        if (!t.tree.isEmpty()) content(t.tree);
        if (!t.lyricUri.isEmpty()) content(t.lyricUri);
        if (!t.art.isEmpty()) art.computeIfAbsent(t.art, k -> new ArrayList<>()).add(t);
        data.library.tracks.add(t);
      }
      data.library.reindex();
      data.library.decodePlaylists(m.getJSONObject("playlists"));
      for (List<String> ids : data.library.playlists.values())
        for (String id : ids)
          if (data.library.find(id) == null) throw new IOException("재생목록의 곡이 없습니다.");
      for (String key : Arrays.asList("settings", "positions")) {
        JSONObject obj = m.getJSONObject(key),
            dest = key.equals("settings") ? data.settings : data.positions;
        for (Iterator<String> it = obj.keys(); it.hasNext(); ) {
          String k = it.next();
          dest.put(k, obj.get(k));
        }
        transfer(dest, c.getSharedPreferences(key, 0).edit(), key.equals("positions"));
      }
      JSONArray trees = m.getJSONArray("trees");
      for (int i = 0; i < trees.length(); i++) {
        String u = trees.getString(i);
        content(u);
        DocumentsContract.getTreeDocumentId(Uri.parse(u));
        data.roots.add(u);
      }
      JSONArray skip = m.getJSONArray("skip");
      for (int i = 0; i < skip.length(); i++) {
        String k = skip.getString(i);
        if (!k.startsWith("skip:")) throw new IOException();
        data.skipped.add(k);
      }
      JSONArray rows = m.getJSONArray("history");
      Set<String> unique = new HashSet<>();
      for (int i = 0; i < rows.length(); i++) {
        JSONArray row = rows.getJSONArray(i);
        if (row.length() != 9 || row.getString(0).isEmpty()) throw new IOException();
        for (int j = 1; j < 9; j++)
          if (row.getLong(j) < 0 || j < 7 && row.getLong(j) > Integer.MAX_VALUE)
            throw new IOException();
        if (row.getInt(2) > 7
            || row.getInt(3) > 1
            || !unique.add(
                row.getString(0) + ":" + row.getInt(1) + ":" + row.getInt(2) + ":" + row.getInt(3)))
          throw new IOException("잘못된 통계");
        data.history.put(row);
      }
      int count = art.size();
      for (int i = 0; i < count; i++) {
        ZipEntry z = zip.getNextEntry();
        String key = "art/" + i;
        List<Library.Track> refs = art.remove(key);
        if (z == null || !key.equals(z.getName()) || refs == null) throw new IOException("잘못된 표지");
        byte[] body = Library.readBytes(zip, MAX_ART);
        size += body.length;
        if (size > MAX_BYTES) throw new IOException();
        android.graphics.BitmapFactory.Options opt = new android.graphics.BitmapFactory.Options();
        opt.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeByteArray(body, 0, body.length, opt);
        if (opt.outWidth < 1 || opt.outHeight < 1 || opt.outWidth > 32768 || opt.outHeight > 32768)
          throw new IOException("표지 손상");
        File f = new File(c.getFilesDir(), UUID.randomUUID() + ".jpg");
        data.created.add(f);
        Files.write(f.toPath(), body);
        for (Library.Track t : refs) t.art = f.getAbsolutePath();
      }
      ZipEntry end = zip.getNextEntry();
      if (end == null
          || !"complete".equals(end.getName())
          || zip.read() != -1
          || zip.getNextEntry() != null) throw new IOException("불완전한 백업");
      return data;
    } catch (Exception e) {
      data.discard();
      throw e;
    }
  }

  void discard() {
    for (File f : created) f.delete();
  }

  void installExtras(Context c) throws Exception {
    installExtras(c, Listening.database(c));
  }

  void installExtras(Context c, SQLiteDatabase d) throws Exception {
    d.beginTransaction();
    try {
      d.delete("daily", null, null);
      for (int i = 0; i < history.length(); i++) {
        JSONArray row = history.getJSONArray(i);
        Object[] args = new Object[9];
        args[0] = row.getString(0);
        for (int j = 1; j < 9; j++) args[j] = row.getLong(j);
        d.execSQL("INSERT INTO daily VALUES(?,?,?,?,?,?,?,?,?)", args);
      }
      SharedPreferences prefs = c.getSharedPreferences("settings", 0);
      SharedPreferences.Editor settingsEdit = prefs.edit();
      for (String k : prefs.getAll().keySet()) if (!kind(k).isEmpty()) settingsEdit.remove(k);
      transfer(settings, settingsEdit, false);
      SharedPreferences.Editor resume = c.getSharedPreferences("positions", 0).edit().clear();
      transfer(positions, resume, true);
      SharedPreferences.Editor folders =
          FolderSync.prefs(c).edit().clear().putStringSet("trees", roots);
      for (String k : skipped) folders.putBoolean(k, true);
      if (!settingsEdit.commit() || !resume.commit() || !folders.commit())
        throw new IOException("설정 저장 실패");
      d.setTransactionSuccessful();
    } finally {
      d.endTransaction();
    }
  }
}
