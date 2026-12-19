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
    if (!ROOT.equals(parentId))
      return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE));
    if (page < 0 || pageSize < 1)
      return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE));
    Library library = Library.catalog(context);
    long start = (long) page * pageSize;
    int from = (int) Math.min(start, library.tracks.size());
    int to = (int) Math.min(start + pageSize, library.tracks.size());
    List<MediaItem> items = new ArrayList<>();
    for (Library.Track track : library.page(from, to)) items.add(track.media());
    return Futures.immediateFuture(LibraryResult.ofItemList(items, params));
  }

  @Override
  public ListenableFuture<LibraryResult<MediaItem>> onGetItem(
      MediaLibrarySession session, MediaSession.ControllerInfo browser, String mediaId) {
    if (ROOT.equals(mediaId)) return onGetLibraryRoot(session, browser, null);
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
