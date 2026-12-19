package com.coolplayer.android;

import android.content.Context;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.session.*;
import androidx.media3.session.MediaLibraryService.LibraryParams;
import androidx.media3.session.MediaLibraryService.MediaLibrarySession;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.ArrayList;
import java.util.List;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class AutoLibraryCallback implements MediaLibrarySession.Callback {
  private static final String ROOT = "coolplayer:auto:root";
  private static final String LIST = ROOT + ":list:",
      ALBUM = ROOT + ":album:",
      FAV = ROOT + ":favorites";

  private static MediaItem folder(String id, String title) {
    return new MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            new MediaMetadata.Builder()
                .setTitle(title)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                .build())
        .build();
  }

  static List<MediaItem> browse(Library lib, String parent, int page, int size) {
    List<MediaItem> out = new ArrayList<>();
    if (page < 0 || size < 1) return out;
    long start = (long) page * size, end = start + size;
    if (parent.equals(ROOT)) {
      MediaItem[] menus = {folder(LIST, "재생목록"), folder(ALBUM, "앨범"), folder(FAV, "즐겨찾기")};
      for (int i = 0; i < menus.length; i++) if (i >= start && i < end) out.add(menus[i]);
      int from = (int) Math.min(lib.tracks.size(), Math.max(0, start - menus.length)),
          to = (int) Math.min(lib.tracks.size(), Math.max(0, end - menus.length));
      for (Library.Track t : lib.page(from, to)) out.add(t.media());
    } else if (parent.equals(LIST) || parent.equals(ALBUM)) {
      java.util.Set<String> labels = new java.util.LinkedHashSet<>();
      if (parent.equals(LIST)) labels.addAll(lib.playlists.keySet());
      else for (Library.Track t : lib.tracks) labels.add(t.albumLabel());
      int i = 0;
      for (String label : labels) {
        if (i >= start && i < end) out.add(folder(parent + label, label));
        i++;
        if (i >= end) break;
      }
    } else {
      int i = 0;
      for (Library.Track t :
          parent.startsWith(LIST) ? lib.playlist(parent.substring(LIST.length())) : lib.tracks) {
        if (parent.equals(FAV) && !t.favorite
            || parent.startsWith(ALBUM) && !parent.equals(ALBUM + t.albumLabel())) continue;
        if (i >= start && i < end) out.add(t.media());
        i++;
        if (i >= end) break;
      }
    }
    return out;
  }

  private final Context context;

  AutoLibraryCallback(Context context) {
    this.context = context;
  }

  @Override
  public ListenableFuture<LibraryResult<MediaItem>> onGetLibraryRoot(
      MediaLibrarySession session, MediaSession.ControllerInfo browser, LibraryParams params) {
    MediaItem root =
        new MediaItem.Builder()
            .setMediaId(ROOT)
            .setMediaMetadata(
                new MediaMetadata.Builder()
                    .setTitle("Cool Player")
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build())
            .build();
    return Futures.immediateFuture(LibraryResult.ofItem(root, params));
  }

  @Override
  public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> onGetChildren(
      MediaLibrarySession session,
      MediaSession.ControllerInfo browser,
      String parentId,
      int page,
      int pageSize,
      LibraryParams params) {
    if (!(ROOT.equals(parentId)
            || FAV.equals(parentId)
            || parentId.startsWith(LIST)
            || parentId.startsWith(ALBUM))
        || page < 0
        || pageSize < 1)
      return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE));
    List<MediaItem> items = browse(Library.catalog(context), parentId, page, pageSize);
    return Futures.immediateFuture(LibraryResult.ofItemList(items, params));
  }

  @Override
  public ListenableFuture<LibraryResult<MediaItem>> onGetItem(
      MediaLibrarySession session, MediaSession.ControllerInfo browser, String mediaId) {
    if (ROOT.equals(mediaId)) return onGetLibraryRoot(session, browser, null);
    if (mediaId.startsWith(LIST) || mediaId.startsWith(ALBUM) || mediaId.equals(FAV))
      return Futures.immediateFuture(
          LibraryResult.ofItem(
              folder(
                  mediaId,
                  mediaId.equals(FAV)
                      ? "즐겨찾기"
                      : mediaId.equals(ALBUM)
                          ? "앨범"
                          : mediaId.equals(LIST)
                              ? "재생목록"
                              : mediaId.substring(
                                  mediaId.startsWith(LIST) ? LIST.length() : ALBUM.length())),
              null));
    Library.Track track = Library.catalog(context).find(mediaId);
    return Futures.immediateFuture(
        track == null
            ? LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            : LibraryResult.ofItem(track.media(), null));
  }

  private List<Library.Track> search(String query) {
    String term = query.trim().toLowerCase(java.util.Locale.ROOT);
    List<Library.Track> result = new ArrayList<>();
    Library catalog = Library.catalog(context);
    for (Library.Track track : catalog.page(0, catalog.tracks.size())) {
      if (track.searchText().contains(term)) result.add(track);
    }
    return result;
  }

  @Override
  public ListenableFuture<LibraryResult<Void>> onSearch(
      MediaLibrarySession session,
      MediaSession.ControllerInfo browser,
      String query,
      LibraryParams params) {
    session.notifySearchResultChanged(browser, query, search(query).size(), params);
    return Futures.immediateFuture(LibraryResult.ofVoid(params));
  }

  @Override
  public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> onGetSearchResult(
      MediaLibrarySession session,
      MediaSession.ControllerInfo browser,
      String query,
      int page,
      int pageSize,
      LibraryParams params) {
    if (page < 0 || pageSize < 1)
      return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE));
    List<Library.Track> items = search(query);
    long start = (long) page * pageSize;
    List<MediaItem> pageItems = new ArrayList<>();
    for (Library.Track t :
        items.subList(
            (int) Math.min(start, items.size()), (int) Math.min(start + pageSize, items.size())))
      pageItems.add(t.media());
    return Futures.immediateFuture(LibraryResult.ofItemList(pageItems, params));
  }

  @Override
  public ListenableFuture<List<MediaItem>> onAddMediaItems(
      MediaSession session, MediaSession.ControllerInfo controller, List<MediaItem> mediaItems) {
    // Resolve browser IDs to trusted local URIs; preserve the phone's existing queue API.
    Library library = Library.catalog(context);
    List<MediaItem> resolved = new ArrayList<>();
    for (MediaItem item : mediaItems) {
      if (item.requestMetadata.searchQuery != null) {
        for (Library.Track t : search(item.requestMetadata.searchQuery)) resolved.add(t.media());
        continue;
      }
      Library.Track track = library.find(item.mediaId);
      if (track != null) resolved.add(track.media());
      else if (controller.getPackageName().equals(context.getPackageName())) resolved.add(item);
    }
    return Futures.immediateFuture(resolved);
  }
}
