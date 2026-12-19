package com.coolplayer.android;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import java.io.*;

/** Debug-only, private, read-only tree with one synthetic document backed by the bundled demo. */
public final class FixtureProvider extends ContentProvider {
  public static volatile String entry = "A.mp3";
  public static volatile long modified = 1;

  public boolean onCreate() {
    return true;
  }

  public Cursor query(Uri uri, String[] projection, String where, String[] args, String order) {
    boolean children = "children".equals(uri.getLastPathSegment());
    if (projection == null)
      projection = new String[] {Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE};
    MatrixCursor cursor = new MatrixCursor(projection);
    if (entry == null) return cursor;
    if (!children && !entry.equals(uri.getLastPathSegment())) return cursor;
    MatrixCursor.RowBuilder row = cursor.newRow();
    for (String k : projection) {
      switch (k) {
        case Document.COLUMN_SIZE:
          row.add(100000L);
          break;
        case Document.COLUMN_LAST_MODIFIED:
          row.add(modified);
          break;
        case Document.COLUMN_MIME_TYPE:
          row.add("audio/mpeg");
          break;
        default:
          row.add(entry);
      }
    }
    return cursor;
  }

  public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    if (!"r".equals(mode) || !uri.getLastPathSegment().equals(entry))
      throw new FileNotFoundException();
    return ParcelFileDescriptor.open(
        new File(getContext().getFilesDir(), "experience/amazing-grace.mp3"),
        ParcelFileDescriptor.MODE_READ_ONLY);
  }

  public String getType(Uri u) {
    return "audio/mpeg";
  }

  public Uri insert(Uri u, ContentValues v) {
    throw new UnsupportedOperationException();
  }

  public int update(Uri u, ContentValues v, String s, String[] a) {
    throw new UnsupportedOperationException();
  }

  public int delete(Uri u, String s, String[] a) {
    throw new UnsupportedOperationException();
  }
}
