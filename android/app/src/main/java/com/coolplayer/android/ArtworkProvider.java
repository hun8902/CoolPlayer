package com.coolplayer.android;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileNotFoundException;

/** Read-only artwork endpoint. Never exposes an arbitrary caller-supplied file path. */
public final class ArtworkProvider extends ContentProvider {
  static Uri uri(String trackId) {
    return new Uri.Builder()
        .scheme("content")
        .authority(BuildConfig.APPLICATION_ID + ".artwork")
        .appendPath("track")
        .appendPath(trackId)
        .build();
  }

  @Override
  public boolean onCreate() {
    return true;
  }

  @Override
  public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    if (!"r".equals(mode)
        || uri.getPathSegments().size() != 2
        || !"track".equals(uri.getPathSegments().get(0))) throw new FileNotFoundException();
    Library.Track track = Library.catalog(getContext()).find(uri.getLastPathSegment());
    if (track == null || track.art.isEmpty()) throw new FileNotFoundException();
    try {
      File path = new File(track.art).getCanonicalFile();
      File dir = getContext().getFilesDir().getCanonicalFile();
      if (!dir.equals(path.getParentFile())
          && !new File(dir, "experience").equals(path.getParentFile()))
        throw new FileNotFoundException();
      if (!path.getName().matches("(?i).+\\.(png|jpg|jpeg|webp)"))
        throw new FileNotFoundException();
      return ParcelFileDescriptor.open(path, ParcelFileDescriptor.MODE_READ_ONLY);
    } catch (java.io.IOException e) {
      throw new FileNotFoundException("No artwork");
    }
  }

  @Override
  public String getType(Uri uri) {
    return "image/*";
  }

  @Override
  public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
    return null;
  }

  @Override
  public Uri insert(Uri uri, ContentValues values) {
    throw new UnsupportedOperationException();
  }

  @Override
  public int delete(Uri uri, String selection, String[] args) {
    throw new UnsupportedOperationException();
  }

  @Override
  public int update(Uri uri, ContentValues values, String selection, String[] args) {
    throw new UnsupportedOperationException();
  }
}
