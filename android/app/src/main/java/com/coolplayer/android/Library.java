package com.coolplayer.android;

import android.content.*;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import androidx.media3.common.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

final class Library {
  static class Track implements Cloneable {
    Track copy() {
      try {
        Track clone = (Track) super.clone();
        clone.search = null;
        return clone;
      } catch (CloneNotSupportedException e) {
        throw new AssertionError(e);
      }
    }

    boolean same(Track t) {
      return id.equals(t.id)
          && uri.equals(t.uri)
          && tree.equals(t.tree)
          && mediaDocument.equals(t.mediaDocument)
          && fingerprint.equals(t.fingerprint)
          && fileStamp.equals(t.fileStamp)
          && missing == t.missing
          && title.equals(t.title)
          && artist.equals(t.artist)
          && album.equals(t.album)
          && tags.equals(t.tags)
          && note.equals(t.note)
          && alias.equals(t.alias)
          && group.equals(t.group)
          && editedFields == t.editedFields
          && rating == t.rating
          && merged.equals(t.merged)
          && albumArtist.equals(t.albumArtist)
          && year.equals(t.year)
          && disc.equals(t.disc)
          && number.equals(t.number)
          && composer.equals(t.composer)
          && syncLyrics.equals(t.syncLyrics)
          && syncArt.equals(t.syncArt)
          && art.equals(t.art)
          && format.equals(t.format)
          && lyrics.equals(t.lyrics)
          && lyricUri.equals(t.lyricUri)
          && lyricArtist.equals(t.lyricArtist)
          && lyricSource.equals(t.lyricSource)
          && lyricRejected.equals(t.lyricRejected)
          && lyricRecording.equals(t.lyricRecording)
          && lyricState.equals(t.lyricState)
          && lyricBatch.equals(t.lyricBatch)
          && lyricSearchTitle.equals(t.lyricSearchTitle)
          && video == t.video
          && startMs == t.startMs
          && endMs == t.endMs
          && genre.equals(t.genre)
          && duration == t.duration
          && sampleRate == t.sampleRate
          && bitDepth == t.bitDepth
          && favorite == t.favorite;
    }

    String id, uri, title, artist, album, art = "", format = "", lyrics = "";
    String lyricUri = "";
    String lyricArtist = "";
    String lyricSource = "";
    String lyricRejected = "";
    String lyricRecording = "";
    String lyricState = "";
    String lyricBatch = "";
    String lyricSearchTitle = "";
    transient Lyrics.Result match;
    long duration, startMs, endMs;
    boolean video;
    String tags = "", note = "", alias = "", group = "";
    int rating, editedFields;
    String merged = "",
        genre = "",
        albumArtist = "",
        year = "",
        disc = "",
        number = "",
        composer = "",
        syncLyrics = "",
        syncArt = "";

    /** Set when the songs of one album carry different artists or years. See SongOrder. */
    transient String shelf = "";

    String albumLabel() {
      if (!shelf.isEmpty()) return shelf;
      String who = albumArtist.isEmpty() ? artist : albumArtist;
      return album + " · " + who + (year.isEmpty() ? "" : " · " + year);
    }

    void invalidate() {
      search = null;
    }

    String tree = "", fingerprint = "", fileStamp = "", mediaDocument = "";

    String documentKey() {
      return "com.android.externalstorage.documents\n" + mediaDocument;
    }
    boolean missing;

    boolean clip() {
      return endMs > startMs;
    }

    String mediaKey() {
      return MusicFiles.key(uri) + "\n" + startMs + ":" + endMs;
    }

    int sampleRate, bitDepth, expectedLength = -1;
    boolean favorite;

    JSONObject json() throws JSONException {
      JSONObject j = new JSONObject();
      j.put("id", id);
      j.put("uri", uri);
      if (!mediaDocument.isEmpty()) j.put("mediaDocument", mediaDocument);
      j.put("tree", tree).put("hash", fingerprint).put("stamp", fileStamp).put("missing", missing);
      j.put("albumArtist", albumArtist);
      j.put("year", year);
      j.put("disc", disc);
      j.put("number", number);
      j.put("composer", composer);
      j.put("syncLyrics", syncLyrics);
      j.put("syncArt", syncArt);
      j.put("merged", merged)
          .put("tags", tags)
          .put("note", note)
          .put("alias", alias)
          .put("group", group)
          .put("rating", rating);
      j.put("title", title);
      j.put("artist", artist);
      j.put("album", album);
      j.put("art", art);
      j.put("format", format);
      j.put("duration", duration);
      j.put("video", video);
      j.put("startMs", startMs);
      j.put("endMs", endMs);
      j.put("genre", genre);
      j.put("favorite", favorite).put("editedFields", editedFields);
      j.put("lyrics", lyrics);
      j.put("lyricUri", lyricUri);
      j.put("lyricArtist", lyricArtist);
      j.put("lyricSource", lyricSource);
      j.put("lyricRejected", lyricRejected);
      j.put("lyricRecording", lyricRecording);
      j.put("lyricState", lyricState);
      j.put("lyricBatch", lyricBatch);
      j.put("lyricSearchTitle", lyricSearchTitle);
      j.put("sampleRate", sampleRate);
      j.put("bitDepth", bitDepth);
      return j;
    }

    static Track from(JSONObject j) {
      Track t = new Track();
      t.id = j.optString("id");
      t.uri = j.optString("uri");
      t.tree = j.optString("tree", "");
      t.mediaDocument = j.optString("mediaDocument", "");
      t.fingerprint = j.optString("hash", "");
      t.fileStamp = j.optString("stamp", "");
      t.missing = j.optBoolean("missing");
      t.title = j.optString("title");
      t.lyricArtist = j.optString("lyricArtist", "");
      t.lyricSource = j.optString("lyricSource", "");
      t.lyricRejected = j.optString("lyricRejected", "");
      t.lyricRecording = j.optString("lyricRecording", "");
      t.lyricState = j.optString("lyricState", "");
      t.lyricBatch = j.optString("lyricBatch", "");
      t.lyricSearchTitle = j.optString("lyricSearchTitle", "");
      t.artist = j.optString("artist");
      t.albumArtist = j.optString("albumArtist", "");
      t.year = j.optString("year", "");
      t.disc = j.optString("disc", "");
      t.number = j.optString("number", "");
      t.composer = j.optString("composer", "");
      t.syncLyrics = j.optString("syncLyrics", "");
      t.syncArt = j.optString("syncArt", "");
      t.merged = j.optString("merged", "");
      t.tags = j.optString("tags", "");
      t.note = j.optString("note", "");
      t.alias = j.optString("alias", "");
      t.group = j.optString("group", "");
      t.rating = Math.max(0, Math.min(5, j.optInt("rating")));
      t.album = j.optString("album");
      t.art = j.optString("art");
      t.format = j.optString("format");
      t.duration = j.optLong("duration");
      t.startMs = j.optLong("startMs");
      t.endMs = j.optLong("endMs");
      t.genre = j.optString("genre");
      t.video = j.optBoolean("video");
      t.favorite = j.optBoolean("favorite");
      t.editedFields = j.optInt("editedFields") & 511;
      t.lyrics = j.optString("lyrics");
      t.expectedLength = j.optInt("lyricsLength", -1);
      t.lyricUri = j.optString("lyricUri");
      t.sampleRate = j.optInt("sampleRate");
      t.bitDepth = j.optInt("bitDepth");
      return t;
    }

    private volatile String search;

    String searchText() {
      String text = search;
      if (text == null) {
        String s =
            String.join(
                    " ",
                    title,
                    artist,
                    album,
                    albumArtist,
                    year,
                    genre,
                    composer,
                    alias, lyricArtist, lyricSearchTitle,
                    tags,
                    note,
                    group)
                .toLowerCase(Locale.ROOT);
        String c = Studio.compact(s);
        search = text = s + "\n" + c + "\n" + Studio.initials(c);
      }
      return text;
    }

    MediaItem media() {
      MediaMetadata.Builder m =
          new MediaMetadata.Builder()
              .setTitle(title)
              .setArtist(artist)
              .setAlbumTitle(album)
              .setIsBrowsable(false)
              .setIsPlayable(true)
              .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC);
      if (!art.isEmpty()) m.setArtworkUri(ArtworkProvider.uri(id));
      MediaItem.Builder item =
          new MediaItem.Builder().setMediaId(id).setUri(uri).setMediaMetadata(m.build());
      if (clip())
        item.setClippingConfiguration(
            new MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(startMs)
                .setEndPositionMs(endMs)
                .build());
      return item.build();
    }
  }

  final Context context;
  boolean hydrated = true;
  final ArrayList<Track> tracks = new ArrayList<>();
  final LinkedHashMap<String, ArrayList<String>> playlists = new LinkedHashMap<>();

  private Library(Context c) {
    context = c.getApplicationContext();
  }

  static Library empty(Context c) {
    return new Library(c);
  }

  /** Keeps the place in the list, and tells everything that refers to a playlist by its name. */
  synchronized void rename(String old, String name) {
    LinkedHashMap<String, ArrayList<String>> all = new LinkedHashMap<>(playlists);
    playlists.clear();
    for (Map.Entry<String, ArrayList<String>> e : all.entrySet()) playlists.put(e.getKey().equals(old) ? name : e.getKey(), e.getValue());
    MusicAlarm.renamed(context, old, name);
    AutoStart.renamed(context, old, name);
    if (old.equals(PlaylistLink.prefs(context).getString("dest", "")))
      PlaylistLink.prefs(context).edit().putString("dest", name).apply();
  }

  static Library catalog(Context c) {
    return LibraryStore.get(c).catalog();
  }

  private final HashMap<String, Integer> slots = new HashMap<>();
  private final HashMap<String, Track> documents = new HashMap<>();
  final ArrayList<String> failedFiles = new ArrayList<>();

  private void copyFrom(Library source) {
    synchronized (source) {
      for (Track t : source.tracks) tracks.add(t.copy());
      for (Map.Entry<String, ArrayList<String>> entry : source.playlists.entrySet())
        playlists.put(entry.getKey(), new ArrayList<>(entry.getValue()));
    }
    slots.putAll(source.slots);
    for (Map.Entry<String, Track> e : source.documents.entrySet())
      documents.put(e.getKey(), find(e.getValue().id));
    hydrated = source.hydrated;
  }

  void load(Library source) {
    tracks.clear();
    playlists.clear();
    slots.clear();
    documents.clear();
    copyFrom(source);
  }

  Library copy() {
    Library snapshot = empty(context);
    snapshot.copyFrom(this);
    return snapshot;
  }

  synchronized Library snapshot() {
    Library copy = empty(context);
    copy.tracks.addAll(tracks);
    copy.slots.putAll(slots);
    copy.playlists.putAll(playlists);
    return copy;
  }

  private boolean shelved;

  /** Must run before albumLabel() is compared between songs. */
  synchronized void shelve() {
    if (shelved) return;
    SongOrder.shelve(tracks);
    shelved = true;
  }

  TreeMap<String, List<Track>> albums() {
    shelve();
    return SongOrder.albums(page(0, tracks.size()));
  }

  synchronized void reindex() {
    shelved = false;
    slots.clear();
    documents.clear();
    for (int i = 0; i < tracks.size(); i++) {
      Track t = tracks.get(i);
      if (slots.put(t.id, i) != null) throw new IllegalStateException("Duplicate track ID");
      indexDocument(t);
    }
  }

  synchronized void append(Track t) {
    slots.put(t.id, tracks.size());
    tracks.add(t);
    shelved = false;
    indexDocument(t);
  }

  private void indexDocument(Track t) {
    if (t.clip()) return;
    documents.putIfAbsent(MusicFiles.key(t.uri), t);
    if (!t.mediaDocument.isEmpty()) documents.putIfAbsent(t.documentKey(), t);
  }

  synchronized boolean hasDocument(String key) {
    return documents.containsKey(key);
  }

  synchronized Track byDocument(String uri) {
    return documents.get(MusicFiles.key(uri));
  }

  synchronized void replace(Track t) {
    Integer n = slots.get(t.id);
    if (n == null) {
      RemoteTracks.keep(context, t);
      return;
    }
    tracks.set(n, t);
    shelved = false;
    String key = MusicFiles.key(t.uri);
    if (!t.clip() && documents.get(key) != null && documents.get(key).id.equals(t.id))
      documents.put(key, t);
    if (!t.clip() && !t.mediaDocument.isEmpty() && documents.get(t.documentKey()) != null
        && documents.get(t.documentKey()).id.equals(t.id)) documents.put(t.documentKey(), t);
  }

  synchronized ArrayList<Track> page(int from, int to) {
    return new ArrayList<>(tracks.subList(from, to));
  }

  void initializeDemos() throws IOException {
    if (!context.getSharedPreferences("settings", 0).getBoolean("experienceSongsV4", false)) {
      Track first = find("cool-player-welcome");
      if (first == null) {
        first =
            bundledTrack(
                "cool-player-welcome",
                "amazing-grace.mp3",
                "Amazing Grace",
                "Rocks From The Garden",
                "MP3",
                37000);
        first.lyrics = bundledLyrics("amazing-grace.lrc");
        tracks.add(first);
      }
      if (first.art.isEmpty()) first.art = sampleCover("grace", "AMAZING", "GRACE", false);
      Track second = find("cool-player-experience-morning-blue");
      if (second == null) {
        second =
            bundledTrack(
                "cool-player-experience-morning-blue",
                "morning-blue.mp3",
                "Morning Blue",
                "Josh Woodward",
                "MP3",
                244872);
        second.art = bundledCover("morning-blue-cover.png");
        tracks.add(second);
      }
      tracks.removeIf(
          track ->
              track.id.equals("cool-player-experience-auld")
                  || track.id.equals("cool-player-experience-twinkle"));
      for (ArrayList<String> ids : playlists.values()) {
        for (int i = 0; i < ids.size(); i++)
          if (ids.get(i).equals("cool-player-experience-auld")
              || ids.get(i).equals("cool-player-experience-twinkle")) ids.set(i, second.id);
      }
      boolean hasExperience = false;
      for (ArrayList<String> ids : playlists.values())
        if (ids.contains(first.id) && ids.contains(second.id)) hasExperience = true;
      if (!hasExperience) {
        String name = "Cool Player 체험";
        int suffix = 2;
        while (playlists.containsKey(name)) name = "Cool Player 체험 " + suffix++;
        playlists.put(name, new ArrayList<>(Arrays.asList(first.id, second.id)));
      }
      reindex();
    }
    upgradeDemoCover();
  }

  // Upgrade only the bundled placeholder; retain user-selected artwork and deleted demos.
  void upgradeDemoCover() throws IOException {
    if (context.getSharedPreferences("settings", 0).getBoolean("morningBlueCoverV1", false)) return;
    Track track = find("cool-player-experience-morning-blue");
    File oldCover = new File(new File(context.getFilesDir(), "experience"), "morning-blue.png");
    if (track != null && (track.art.isEmpty() || track.art.equals(oldCover.getAbsolutePath()))) {
      track.art = bundledCover("morning-blue-cover.png");
    }
  }

  String bundledCover(String asset) throws IOException {
    File folder = new File(context.getFilesDir(), "experience");
    if (!folder.isDirectory() && !folder.mkdirs())
      throw new IOException("Cannot create cover folder");
    File target = new File(folder, asset);
    try (InputStream in = context.getAssets().open(asset);
        FileOutputStream out = new FileOutputStream(target)) {
      out.write(readBytes(in, 8_000_000));
    }
    return target.getAbsolutePath();
  }

  String sampleCover(String name, String title, String subtitle, boolean night) throws IOException {
    android.graphics.Bitmap bitmap =
        android.graphics.Bitmap.createBitmap(640, 640, android.graphics.Bitmap.Config.ARGB_8888);
    android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
    android.graphics.Paint paint = new android.graphics.Paint(3);
    paint.setShader(
        new android.graphics.LinearGradient(
            0,
            0,
            640,
            640,
            night ? 0xff172742 : 0xffc1cdb7,
            night ? 0xff796b9c : 0xff4a7973,
            android.graphics.Shader.TileMode.CLAMP));
    canvas.drawRect(0, 0, 640, 640, paint);
    paint.setShader(null);
    if (night) {
      java.util.Random random = new java.util.Random(42);
      paint.setColor(0xffeee4d1);
      for (int i = 0; i < 64; i++)
        canvas.drawCircle(random.nextInt(640), random.nextInt(400), 1 + random.nextInt(3), paint);
      canvas.drawCircle(470, 150, 56, paint);
      paint.setColor(0xff3c4268);
      canvas.drawCircle(490, 132, 54, paint);
    } else {
      paint.setColor(0x66fdf6df);
      canvas.drawCircle(460, 160, 95, paint);
      for (int i = 0; i < 5; i++) {
        paint.setColor(0x24305050);
        canvas.drawOval(-200, 240 + i * 50, 900, 820 + i * 50, paint);
      }
    }
    paint.setColor(0xfffaf8f0);
    paint.setTypeface(
        android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
    paint.setTextSize(50);
    canvas.drawText(title, 48, 470, paint);
    paint.setTextSize(38);
    canvas.drawText(subtitle, 48, 520, paint);
    paint.setTextSize(16);
    canvas.drawText("COOL PLAYER  /  LISTEN & DISCOVER", 48, 588, paint);
    File folder = new File(context.getFilesDir(), "experience");
    if (!folder.isDirectory() && !folder.mkdirs())
      throw new IOException("Cannot create cover folder");
    File file = new File(folder, name + ".png");
    try (FileOutputStream out = new FileOutputStream(file)) {
      bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
    }
    bitmap.recycle();
    return file.getAbsolutePath();
  }

  Track bundledTrack(
      String id, String asset, String title, String artist, String format, long duration)
      throws IOException {
    File folder = new File(context.getFilesDir(), "experience");
    if (!folder.isDirectory() && !folder.mkdirs())
      throw new IOException("Cannot create sample folder");
    File audio = new File(folder, asset);
    try (InputStream in = context.getAssets().open(asset);
        FileOutputStream out = new FileOutputStream(audio)) {
      out.write(readBytes(in, 4_000_000));
    }
    Track track = new Track();
    track.id = id;
    track.uri = Uri.fromFile(audio).toString();
    track.title = title;
    track.artist = artist;
    track.album = "Cool Player 체험";
    track.format = format;
    track.duration = duration;
    return track;
  }

  String bundledLyrics(String asset) throws IOException {
    try (InputStream in = context.getAssets().open(asset)) {
      return new String(readBytes(in, 100_000), StandardCharsets.UTF_8);
    }
  }

  static Track checked(JSONObject json) throws JSONException {
    for (String key :
        new String[] {"artist", "album", "lyrics", "lyricUri", "lyricSearchTitle", "art", "format"})
      if (json.has(key) && !(json.get(key) instanceof String))
        throw new JSONException("Invalid " + key);
    if (!(json.get("id") instanceof String)
        || json.getString("id").isEmpty()
        || !(json.get("uri") instanceof String)
        || json.getString("uri").isEmpty()
        || !(json.get("title") instanceof String)) throw new JSONException("Incomplete track");
    Track t = Track.from(json);
    if (t.startMs < 0
        || t.endMs < 0
        || ((t.startMs != 0 || t.endMs != 0) && (!t.clip() || t.endMs - t.startMs != t.duration)))
      throw new JSONException("Invalid clip");
    return t;
  }

  void decode(String raw) throws JSONException {
    JSONTokener tokener = new JSONTokener(raw);
    Object value = tokener.nextValue();
    if (!(value instanceof JSONObject) || tokener.nextClean() != 0)
      throw new JSONException("Invalid library");
    JSONObject data = (JSONObject) value;
    JSONArray entries = data.getJSONArray("tracks");
    for (int i = 0; i < entries.length(); i++) tracks.add(checked(entries.getJSONObject(i)));
    reindex();
    decodePlaylists(data.getJSONObject("playlists"));
  }

  void decodePlaylists(JSONObject p) throws JSONException {
    for (Iterator<String> it = p.keys(); it.hasNext(); ) {
      String name = it.next();
      JSONArray a = p.getJSONArray(name);
      ArrayList<String> ids = new ArrayList<>();
      for (int i = 0; i < a.length(); i++) {
        if (!(a.get(i) instanceof String)) throw new JSONException("Invalid playlist entry");
        ids.add(a.getString(i));
      }
      playlists.put(name, ids);
    }
    repairReferences();
  }

  void repairReferences() {
    for (List<String> ids : playlists.values()) ids.removeIf(id -> find(id) == null);
  }

  ArrayList<Track> playlist(String name) {
    ArrayList<Track> result = new ArrayList<>();
    for (String id : playlists.getOrDefault(name, new ArrayList<>())) {
      Track t = find(id);
      if (t != null) result.add(t);
    }
    return result;
  }

  void save() {
    save(null, null);
  }

  void save(Track track) {
    save(track, null);
  }

  void save(Track track, LibraryStore.Result callback) {
    if (track == null) {
      reindex();
      RemoteTracks.adopt(this);
      repairReferences();
    } else track.invalidate();
    shelved = false;
    LibraryStore.get(context).save(this, track, callback);
  }

  /** Also finds server songs that are only in the queue. */
  Track find(String id) {
    Track t = own(id);
    return t == null ? RemoteTracks.find(context, id) : t;
  }

  synchronized Track own(String id) {
    Integer i = slots.get(id);
    return i == null ? null : tracks.get(i);
  }

  synchronized Track add(Uri uri) throws Exception {
    Track existing = byDocument(uri.toString());
    if (existing != null) return existing;
    Track t = new Track();
    t.uri = uri.toString();
    t.id = UUID.randomUUID().toString();
    String name = "file".equals(uri.getScheme()) ? uri.getLastPathSegment() : "음원";
    try (Cursor c =
        context
            .getContentResolver()
            .query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
      if (c != null && c.moveToFirst()) name = c.getString(0);
    }
    t.title = name.replaceFirst("\\.[^.]+$", "");
    t.artist = "알 수 없는 아티스트";
    t.album = "앨범 없음";
    t.format =
        name.contains(".")
            ? name.substring(name.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT)
            : "AUDIO";
    MediaMetadataRetriever r = new MediaMetadataRetriever();
    try {
      r.setDataSource(context, uri);
      t.title = value(r, MediaMetadataRetriever.METADATA_KEY_TITLE, t.title);
      t.artist = value(r, MediaMetadataRetriever.METADATA_KEY_ARTIST, t.artist);
      t.albumArtist = value(r, MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST, "");
      t.year = value(r, MediaMetadataRetriever.METADATA_KEY_YEAR, "");
      t.disc = value(r, MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER, "");
      t.number = value(r, MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER, "");
      t.composer = value(r, MediaMetadataRetriever.METADATA_KEY_COMPOSER, "");
      t.album = value(r, MediaMetadataRetriever.METADATA_KEY_ALBUM, t.album);
      t.genre = value(r, MediaMetadataRetriever.METADATA_KEY_GENRE, "");
      t.video =
          "yes".equalsIgnoreCase(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO));
      if (t.video
          && !"yes"
              .equalsIgnoreCase(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)))
        throw new IOException("오디오 트랙이 없습니다");
      t.duration = Long.parseLong(value(r, MediaMetadataRetriever.METADATA_KEY_DURATION, "0"));
      if (android.os.Build.VERSION.SDK_INT >= 31) {
        t.sampleRate =
            Integer.parseInt(value(r, MediaMetadataRetriever.METADATA_KEY_SAMPLERATE, "0"));
        t.bitDepth =
            Integer.parseInt(value(r, MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE, "0"));
      }
      if (t.video && t.artist.equals("알 수 없는 아티스트")) Chapters.name(t, t.title);
      byte[] art = r.getEmbeddedPicture();
      if (art != null) {
        File f = new File(context.getFilesDir(), t.id + ".jpg");
        try (FileOutputStream o = new FileOutputStream(f)) {
          o.write(art);
        }
        t.art = f.getAbsolutePath();
      }
    } finally {
      r.release();
    }
    append(t);
    return t;
  }

  static String value(MediaMetadataRetriever r, int k, String fallback) {
    String s = r.extractMetadata(k);
    return s == null || s.trim().isEmpty() ? fallback : s;
  }

  boolean includeVideo;
  java.util.function.IntConsumer folderProgress;
  java.util.concurrent.atomic.AtomicBoolean stopped = new java.util.concurrent.atomic.AtomicBoolean();

  /** Remembers a file that could not be read by its name and in words, not by its address. */
  void failed(Uri uri, Throwable e) {
    String name;
    try {
      name = MusicFiles.name(context, uri);
    } catch (Exception unknown) {
      name = "";
    }
    if (name == null || name.isEmpty()) {
      String last = uri.getLastPathSegment();
      name = last == null ? "" : last.substring(Math.max(last.lastIndexOf('/'), last.lastIndexOf(':')) + 1);
    }
    failedFiles.add(name + "\n" + AppLanguage.text(context, e instanceof SecurityException ? "읽기 권한이 없습니다"
        : e instanceof FileNotFoundException ? "파일을 찾을 수 없습니다" : "지원하지 않는 형식이거나 손상된 파일입니다"));
  }

  void importFolder(Uri tree) throws Exception {
    walk(tree, DocumentsContract.getTreeDocumentId(tree));
  }

  static List<String> sidecars(String stem) {
    List<String> names = new ArrayList<>(Arrays.asList(stem + ".lrc", stem + ".txt"));
    for (String prefix : new String[] {stem, "cover", "folder", "front"})
      for (String ext : new String[] {".jpg", ".jpeg", ".png", ".webp"}) names.add(prefix + ext);
    return names;
  }

  interface Visitor {
    void file(Uri uri, HashMap<String, Uri> lyrics, String name, String stamp) throws Exception;
  }

  void walk(Uri tree, String parent) throws Exception {
    walk(tree, parent, null, new HashSet<>());
  }

  void walk(Uri tree, String parent, Visitor visitor, Set<String> visited) throws Exception {
    if (!visited.add(parent)) return;
    HashMap<Uri, String> names = new HashMap<>(), stamps = new HashMap<>();
    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent);
    ArrayList<Uri> audio = new ArrayList<>();
    HashMap<String, Uri> texts = new HashMap<>();
    ArrayList<String> dirs = new ArrayList<>();
    try (Cursor c =
        context
            .getContentResolver()
            .query(
                children,
                new String[] {
                  DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                  DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                  DocumentsContract.Document.COLUMN_MIME_TYPE,
                  DocumentsContract.Document.COLUMN_SIZE,
                  DocumentsContract.Document.COLUMN_LAST_MODIFIED
                },
                null,
                null,
                null)) {
      if (c == null
          || visitor != null
              && (c.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING, false)
                  || c.getExtras().containsKey(DocumentsContract.EXTRA_ERROR)))
        throw new IOException("Unreadable folder");
      while (c.moveToNext()) {
        String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
        Uri u = DocumentsContract.buildDocumentUriUsingTree(tree, id);
        names.put(u, name);
        stamps.put(
            u, c.getColumnCount() > 4 && c.getLong(4) > 0 ? c.getLong(3) + ":" + c.getLong(4) : "");
        if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) dirs.add(id);
        else if (name != null && (name.matches("(?i).*\\.(flac|m4a|mp3|wav|ogg|opus|aac|aiff|alac)$")
            || includeVideo && (name.matches("(?i).*\\.(mp4|mkv|webm|mov|3gp|m4v|avi)$")
                || mime != null && mime.startsWith("video/")))) audio.add(u);
        else if (name != null && name.matches("(?i).*\\.(lrc|txt|png|jpe?g|webp)$"))
          texts.put(name.toLowerCase(Locale.ROOT), u);
      }
    }
    for (Uri u : audio) {
      if (visitor != null) {
        String stem = names.get(u).replaceFirst("\\.[^.]+$", "").toLowerCase(Locale.ROOT);
        StringBuilder stamp = new StringBuilder(stamps.get(u));
        for (String file : sidecars(stem)) {
          Uri side = texts.get(file);
          if (side != null) {
            String extra = stamps.get(side);
            if (extra == null || extra.isEmpty() || stamp.length() == 0) {
              stamp.setLength(0);
              break;
            }
            stamp.append('|').append(file).append(':').append(extra);
          }
        }
        visitor.file(u, texts, names.get(u), stamp.toString());
        continue;
      }
      try {
        Track t = add(u);
        String name = "";
        try (Cursor c =
            context
                .getContentResolver()
                .query(u, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
          if (c != null && c.moveToFirst()) name = c.getString(0);
        }
        String stem = name.replaceFirst("\\.[^.]+$", "").toLowerCase(Locale.ROOT);
        for (String ext : new String[] {".lrc", ".txt"}) {
          Uri l = texts.get(stem + ext);
          if (l == null) continue;
          try {
            String raw = MusicFiles.validText(read(l));
            boolean synced = !Lyrics.parse(raw).isEmpty();
            if (t.lyrics.isEmpty() || synced) {
              t.lyrics = raw;
              t.lyricUri = l.toString();
            }
            if (synced) break;
          } catch (Exception bad) {
            failed(l, bad);
          }
        }
      } catch (Exception bad) {
        failed(u, bad);
      }
      if (folderProgress != null) folderProgress.accept(tracks.size());
    }
    for (String d : dirs)
      try {
        walk(tree, d, visitor, visited);
      } catch (Exception bad) {
        if (visitor != null) throw bad;
        failedFiles.add(d.substring(Math.max(d.lastIndexOf('/'), d.lastIndexOf(':')) + 1) + "\n"
            + AppLanguage.text(context, "폴더를 열 수 없습니다"));
      }
  }

  String read(Uri uri) throws IOException {
    try (InputStream in = context.getContentResolver().openInputStream(uri)) {
      if (in == null) throw new IOException("파일을 열 수 없습니다");
      byte[] b = readBytes(in, 2_000_000);
      return new String(b, StandardCharsets.UTF_8).replace("\uFEFF", "");
    }
  }

  static byte[] readBytes(InputStream in, int limit) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] b = new byte[8192];
    int n;
    while ((n = in.read(b)) != -1) {
      if (out.size() + n > limit) throw new IOException("파일이 너무 큽니다");
      out.write(b, 0, n);
    }
    return out.toByteArray();
  }

  static String time(long ms) {
    return String.format(
        Locale.ROOT, "%d:%02d", Math.max(0, ms) / 60000, Math.max(0, ms) / 1000 % 60);
  }
}
