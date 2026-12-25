package com.coolplayer.android;

import android.content.Context;
import android.os.Bundle;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.*;
import androidx.media3.session.MediaLibraryService.LibraryParams;
import androidx.media3.session.MediaLibraryService.MediaLibrarySession;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.*;
import com.coolplayer.android.Library.Track;
import java.util.*;

/** The library as a car, a watch or a voice assistant sees it. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class AutoLibraryCallback implements MediaLibrarySession.Callback {
  static final String ROOT = "coolplayer:auto:root";
  static final String LIST = ROOT + ":list:", ALBUM = ROOT + ":album:", ARTIST = ROOT + ":artist:",
      FOLDER = ROOT + ":folder:", GENRE = ROOT + ":genre:", FAV = ROOT + ":favorites", RECENT = ROOT + ":recent",
      SONGS = ROOT + ":songs", MORE = ROOT + ":more";
  /** A song together with the list it was picked from, so that the rest of the list can follow. */
  private static final String IN = "coolplayer:auto:in:", ALL = "coolplayer:auto:play:", MIX = "coolplayer:auto:mix:";
  /** Lists longer than this are split by first letter; a car cannot scroll through thousands. */
  private static final int LONG = 300;
  private static final char PART = '\u0001', SONG = '\u0002';

  private final Context context;

  AutoLibraryCallback(Context context) { this.context = context; }

  private static MediaItem folder(Library lib, String id, String title, Track cover, boolean grid, int type) {
    MediaMetadata.Builder m = new MediaMetadata.Builder().setTitle(AppLanguage.text(lib.context, title))
        .setIsBrowsable(true).setIsPlayable(false).setMediaType(type);
    if (cover != null && !cover.art.isEmpty()) m.setArtworkUri(ArtworkProvider.uri(cover.id));
    if (grid) {
      Bundle style = new Bundle();
      style.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM);
      m.setExtras(style);
    }
    return new MediaItem.Builder().setMediaId(id).setMediaMetadata(m.build()).build();
  }

  private static MediaItem command(Library lib, String id, String title) {
    return new MediaItem.Builder().setMediaId(id).setMediaMetadata(new MediaMetadata.Builder()
        .setTitle(AppLanguage.text(lib.context, title)).setIsBrowsable(false).setIsPlayable(true)
        .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST).build()).build();
  }

  /** Groups of one kind by name, or null when {@code parent} is not a kind. */
  private static Map<String, List<Track>> groups(Library lib, String kind) {
    if (kind.equals(ALBUM)) return lib.albums();
    Map<String, List<Track>> out = kind.equals(LIST) ? new LinkedHashMap<>() : new TreeMap<>(SongOrder::natural);
    if (kind.equals(LIST)) for (String name : lib.playlists.keySet()) out.put(name, lib.playlist(name));
    else if (kind.equals(ARTIST) || kind.equals(FOLDER) || kind.equals(GENRE))
      for (Track t : lib.page(0, lib.tracks.size()))
        out.computeIfAbsent(kind.equals(ARTIST) ? SongBrowser.artist(t) : kind.equals(FOLDER) ? SongBrowser.folder(t) : SongBrowser.genre(t),
            k -> new ArrayList<>()).add(t);
    else return null;
    return out;
  }

  @Override
  public MediaSession.ConnectionResult onConnect(MediaSession session, MediaSession.ControllerInfo controller) {
    SessionCommands.Builder commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon();
    for (SessionCommand one : SessionKeys.ALL) commands.add(one);
    return new MediaSession.ConnectionResult.AcceptedResultBuilder(session).setAvailableSessionCommands(commands.build())
        .setMediaButtonPreferences(SessionKeys.buttons(context, session.getPlayer())).build();
  }

  @Override
  public ListenableFuture<SessionResult> onCustomCommand(MediaSession session, MediaSession.ControllerInfo controller,
      SessionCommand command, Bundle args) {
    PlaybackService service = PlaybackService.active();
    boolean done = service != null && SessionKeys.run(service, command);
    return Futures.immediateFuture(new SessionResult(done ? SessionResult.RESULT_SUCCESS : SessionError.ERROR_NOT_SUPPORTED));
  }

  private static String kind(String parent) {
    for (String kind : new String[] {LIST, ALBUM, ARTIST, FOLDER, GENRE}) if (parent.startsWith(kind)) return kind;
    return "";
  }

  /** The songs heard when {@code parent} is played, in that order. */
  static List<Track> songs(Library lib, String parent) {
    List<Track> all = lib.page(0, lib.tracks.size()), out = new ArrayList<>();
    if (parent.startsWith(LIST)) return lib.playlist(parent.substring(LIST.length()));
    if (parent.equals(RECENT)) {
      for (int i = all.size() - 1; i >= 0 && out.size() < 100; i--) out.add(all.get(i));
      return out;
    }
    if (parent.equals(FAV) || parent.startsWith(SONGS)) {
      String part = parent.indexOf(PART) < 0 ? "" : parent.substring(parent.indexOf(PART) + 1);
      for (Track t : all)
        if (parent.equals(FAV) ? t.favorite : part.isEmpty() || SongOrder.section(t.title).equals(part)) out.add(t);
      SongOrder.sort(out, SongOrder.TITLE, false);
      return out;
    }
    String kind = kind(parent);
    if (kind.isEmpty()) return out;
    lib.shelve();
    String name = parent.substring(kind.length());
    for (Track t : all)
      if (kind.equals(ALBUM) ? t.albumLabel().equals(name) : kind.equals(ARTIST) ? SongBrowser.artist(t).equalsIgnoreCase(name)
          : kind.equals(FOLDER) ? SongBrowser.folder(t).equals(name) : SongBrowser.genre(t).equalsIgnoreCase(name)) out.add(t);
    SongOrder.sort(out, kind.equals(ALBUM) || kind.equals(FOLDER) ? SongOrder.NUMBER : SongOrder.ALBUM, false);
    return out;
  }

  private static List<MediaItem> parts(Library lib, String parent, Iterable<String> names, int type) {
    LinkedHashSet<String> marks = new LinkedHashSet<>();
    for (String name : names) marks.add(SongOrder.section(name));
    List<MediaItem> out = new ArrayList<>();
    for (String mark : marks) out.add(folder(lib, parent + PART + mark, mark, null, false, type));
    return out;
  }

  private static List<MediaItem> children(Library lib, String parent) {
    List<MediaItem> out = new ArrayList<>();
    int mixed = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED;
    if (parent.equals(ROOT)) { // Cars show four tabs at most.
      out.add(folder(lib, LIST, "재생목록", null, false, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS));
      out.add(folder(lib, ALBUM, "앨범", null, true, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS));
      out.add(folder(lib, ARTIST, "가수", null, false, MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS));
      out.add(folder(lib, MORE, "전체", null, false, mixed));
      return out;
    }
    if (parent.equals(MORE)) {
      out.add(folder(lib, SONGS, "전체 곡", null, false, mixed));
      out.add(folder(lib, FOLDER, "폴더", null, false, mixed));
      out.add(folder(lib, GENRE, "장르", null, false, MediaMetadata.MEDIA_TYPE_FOLDER_GENRES));
      return out;
    }
    int cut = parent.indexOf(PART);
    String base = cut < 0 ? parent : parent.substring(0, cut), part = cut < 0 ? "" : parent.substring(cut + 1);
    Map<String, List<Track>> groups = groups(lib, base);
    if (groups != null) {
      if (base.equals(LIST)) {
        out.add(folder(lib, FAV, "즐겨찾기", null, false, MediaMetadata.MEDIA_TYPE_PLAYLIST));
        out.add(folder(lib, RECENT, "최근 추가", null, false, MediaMetadata.MEDIA_TYPE_PLAYLIST));
      } else if (part.isEmpty() && groups.size() > LONG) return parts(lib, base, groups.keySet(), mixed);
      for (Map.Entry<String, List<Track>> e : groups.entrySet()) {
        if (!part.isEmpty() && !SongOrder.section(e.getKey()).equals(part)) continue;
        Track cover = null;
        for (Track t : e.getValue()) if (!t.art.isEmpty()) { cover = t; break; }
        out.add(folder(lib, base + e.getKey(), base.equals(FOLDER) ? SongBrowser.name(e.getKey()) : e.getKey(), cover, false,
            base.equals(ALBUM) ? MediaMetadata.MEDIA_TYPE_ALBUM : base.equals(ARTIST) ? MediaMetadata.MEDIA_TYPE_ARTIST
                : MediaMetadata.MEDIA_TYPE_PLAYLIST));
      }
      return out;
    }
    List<Track> songs = songs(lib, parent);
    if (parent.equals(SONGS) && songs.size() > LONG) {
      List<String> titles = new ArrayList<>();
      for (Track t : songs) titles.add(t.title);
      out.add(command(lib, MIX + parent, "섞어서 재생"));
      out.addAll(parts(lib, SONGS, titles, mixed));
      return out;
    }
    if (songs.size() > 1) {
      out.add(command(lib, ALL + parent, "전체 재생"));
      out.add(command(lib, MIX + parent, "섞어서 재생"));
    }
    for (Track t : songs) out.add(t.media().buildUpon().setMediaId(IN + parent + SONG + t.id).build());
    return out;
  }

  static List<MediaItem> browse(Library lib, String parent, int page, int size) {
    if (page < 0 || size < 1) return new ArrayList<>();
    List<MediaItem> all = children(lib, parent);
    long start = (long) page * size;
    return new ArrayList<>(all.subList((int) Math.min(start, all.size()), (int) Math.min(start + size, all.size())));
  }

  /** What a request turns into: the songs, where to begin, and whether to shuffle (null leaves that alone). */
  static final class Pick {
    List<Track> songs = new ArrayList<>();
    int start;
    Boolean mix;
  }

  static Pick pick(Library lib, MediaItem item) {
    Pick out = new Pick();
    String id = item.mediaId;
    if (id.startsWith(ALL) || id.startsWith(MIX)) {
      out.mix = id.startsWith(MIX);
      out.songs = songs(lib, id.substring((out.mix ? MIX : ALL).length()));
      if (out.mix && !out.songs.isEmpty()) out.start = new Random().nextInt(out.songs.size());
      return out;
    }
    if (id.startsWith(IN) && id.indexOf(SONG) > 0) {
      out.songs = songs(lib, id.substring(IN.length(), id.indexOf(SONG)));
      id = id.substring(id.indexOf(SONG) + 1);
    } else {
      Track track = lib.find(id);
      if (track != null) {
        lib.shelve();
        out.songs = songs(lib, ALBUM + track.albumLabel());
      } else if (id.startsWith(ROOT)) out.songs = songs(lib, id);
      else if (item.requestMetadata.searchQuery != null) out.songs = search(lib, item.requestMetadata.searchQuery, true);
    }
    for (int i = 0; i < out.songs.size(); i++) if (out.songs.get(i).id.equals(id)) { out.start = i; return out; }
    Track track = lib.find(id);
    if (track != null) {
      out.songs = new ArrayList<>(Collections.singletonList(track));
      out.start = 0;
    }
    return out;
  }

  /** @param whole a spoken name of a list, an artist or an album stands for all of its songs. */
  static List<Track> search(Library lib, String query, boolean whole) {
    String term = Studio.compact(query);
    if (whole) for (String kind : new String[] {LIST, ARTIST, ALBUM}) {
      Map<String, List<Track>> groups = groups(lib, kind);
      for (Map.Entry<String, List<Track>> e : groups.entrySet()) {
        String name = kind.equals(ALBUM) ? e.getValue().isEmpty() ? "" : e.getValue().get(0).album : e.getKey();
        if (!term.isEmpty() && Studio.compact(name).equals(term) && !e.getValue().isEmpty()) return songs(lib, kind + e.getKey());
      }
    }
    java.util.function.Predicate<Track> named = Studio.named(query);
    List<Track> result = new ArrayList<>(), others = new ArrayList<>();
    for (Track t : lib.page(0, lib.tracks.size()))
      if (Studio.compact(t.title).contains(term)) result.add(t);
      else if (named.test(t)) others.add(t);
    result.addAll(others);
    return result;
  }

  private static <T> ListenableFuture<LibraryResult<T>> wrong() {
    return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE));
  }

  @Override public ListenableFuture<LibraryResult<MediaItem>> onGetLibraryRoot(
      MediaLibrarySession session, MediaSession.ControllerInfo browser, LibraryParams params) {
    Library lib = Library.catalog(context);
    return Futures.immediateFuture(LibraryResult.ofItem(
        folder(lib, ROOT, "Cool Player", null, false, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED), params));
  }

  @Override public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> onGetChildren(MediaLibrarySession session,
      MediaSession.ControllerInfo browser, String parent, int page, int size, LibraryParams params) {
    if (!parent.startsWith(ROOT) || page < 0 || size < 1) return wrong();
    return Futures.immediateFuture(LibraryResult.ofItemList(browse(Library.catalog(context), parent, page, size), params));
  }

  @Override public ListenableFuture<LibraryResult<MediaItem>> onGetItem(
      MediaLibrarySession session, MediaSession.ControllerInfo browser, String id) {
    if (ROOT.equals(id)) return onGetLibraryRoot(session, browser, null);
    Library lib = Library.catalog(context);
    if (id.startsWith(IN) && id.indexOf(SONG) > 0) {
      Track t = lib.find(id.substring(id.indexOf(SONG) + 1));
      return t == null ? wrong() : Futures.immediateFuture(LibraryResult.ofItem(t.media().buildUpon().setMediaId(id).build(), null));
    }
    if (id.startsWith(ROOT)) {
      for (String parent : new String[] {ROOT, MORE, LIST}) for (MediaItem item : children(lib, parent))
        if (item.mediaId.equals(id)) return Futures.immediateFuture(LibraryResult.ofItem(item, null));
      String name = id.indexOf(PART) >= 0 ? id.substring(id.indexOf(PART) + 1) : id.substring(kind(id).length());
      return Futures.immediateFuture(LibraryResult.ofItem(folder(lib, id, name, null, false, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED), null));
    }
    Track t = lib.find(id);
    return t == null ? wrong() : Futures.immediateFuture(LibraryResult.ofItem(t.media(), null));
  }

  @Override public ListenableFuture<LibraryResult<Void>> onSearch(
      MediaLibrarySession session, MediaSession.ControllerInfo browser, String query, LibraryParams params) {
    session.notifySearchResultChanged(browser, query, search(Library.catalog(context), query, false).size(), params);
    return Futures.immediateFuture(LibraryResult.ofVoid(params));
  }

  @Override public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> onGetSearchResult(MediaLibrarySession session,
      MediaSession.ControllerInfo browser, String query, int page, int size, LibraryParams params) {
    if (page < 0 || size < 1) return wrong();
    List<Track> found = search(Library.catalog(context), query, false);
    long start = (long) page * size;
    return Futures.immediateFuture(LibraryResult.ofItemList(PlayQueue.media(
        found.subList((int) Math.min(start, found.size()), (int) Math.min(start + size, found.size()))), params));
  }

  private boolean own(MediaSession.ControllerInfo controller) {
    return controller.getPackageName().equals(context.getPackageName());
  }

  @Override public ListenableFuture<List<MediaItem>> onAddMediaItems(
      MediaSession session, MediaSession.ControllerInfo controller, List<MediaItem> items) {
    // Browser IDs become the library's own files; another app cannot hand over addresses to open.
    Library library = Library.catalog(context);
    List<MediaItem> resolved = new ArrayList<>();
    for (MediaItem item : items) {
      String id = item.mediaId.startsWith(IN) ? item.mediaId.substring(item.mediaId.indexOf(SONG) + 1) : item.mediaId;
      Track track = library.find(id);
      if (track != null) resolved.add(track.media());
      else if (own(controller)) resolved.add(item);
      else resolved.addAll(PlayQueue.media(pick(library, item).songs));
    }
    return Futures.immediateFuture(resolved);
  }

  @Override public ListenableFuture<MediaSession.MediaItemsWithStartPosition> onSetMediaItems(MediaSession session,
      MediaSession.ControllerInfo controller, List<MediaItem> items, int index, long position) {
    if (items.size() != 1 || own(controller) && Library.catalog(context).find(items.get(0).mediaId) != null)
      return MediaLibrarySession.Callback.super.onSetMediaItems(session, controller, items, index, position);
    MediaItem asked = items.get(0);
    String query = asked.requestMetadata.searchQuery;
    // "Play some music" names nothing: carry on where listening stopped.
    if (query != null && query.trim().isEmpty() && session.getPlayer().getMediaItemCount() > 0) return Futures.immediateFuture(current(session.getPlayer()));
    Pick pick = pick(Library.catalog(context), asked);
    if (pick.songs.isEmpty()) {
      if (own(controller)) return MediaLibrarySession.Callback.super.onSetMediaItems(session, controller, items, index, position);
      return Futures.immediateFailedFuture(new UnsupportedOperationException());
    }
    if (pick.mix != null) session.getPlayer().setShuffleModeEnabled(pick.mix);
    PlaybackService service = PlaybackService.active();
    if (service != null) service.handler.post(() -> {
      ExoPlayer p = PlayQueue.player();
      if (p != null && p.getShuffleModeEnabled()) PlayQueue.mix(p);
    });
    return Futures.immediateFuture(new MediaSession.MediaItemsWithStartPosition(PlayQueue.media(pick.songs), pick.start,
        PlaybackContinuity.position(context, pick.songs.get(pick.start))));
  }

  private static MediaSession.MediaItemsWithStartPosition current(Player p) {
    List<MediaItem> items = new ArrayList<>();
    for (int i = 0; i < p.getMediaItemCount(); i++) items.add(p.getMediaItemAt(i));
    return new MediaSession.MediaItemsWithStartPosition(items, p.getCurrentMediaItemIndex(), Math.max(0, p.getCurrentPosition()));
  }

  /** Asked by an earphone button, a car or the system's player card while the app is closed. */
  @Override public ListenableFuture<MediaSession.MediaItemsWithStartPosition> onPlaybackResumption(
      MediaSession session, MediaSession.ControllerInfo controller, boolean forPlayback) {
    if (session.getPlayer().getMediaItemCount() > 0) return Futures.immediateFuture(current(session.getPlayer()));
    Library lib = Library.catalog(context);
    if (lib.tracks.isEmpty()) return Futures.immediateFailedFuture(new UnsupportedOperationException());
    return Futures.immediateFuture(new MediaSession.MediaItemsWithStartPosition(
        PlayQueue.media(lib.page(0, forPlayback ? lib.tracks.size() : 1)), 0, 0));
  }
}
