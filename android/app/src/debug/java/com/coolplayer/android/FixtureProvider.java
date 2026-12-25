package com.coolplayer.android;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.*;

/**
 * Debug-only, private tree with one synthetic read-only document backed by the bundled demo.
 * Documents created in it land in the cache folder, so that exports can be tested.
 */
public final class FixtureProvider extends ContentProvider {
  public static volatile String entry = "A.mp3";
  public static volatile long modified = 1;

  public boolean onCreate() {
    return true;
  }

  static File folder(Context c) { return new File(c.getCacheDir(), "fixture-out"); }

  /** The file behind a created document, or null for the demo. */
  private File made(Uri uri) {
    String id = uri.getLastPathSegment();
    return id != null && id.startsWith("out:") ? new File(folder(getContext()), id.substring(4)) : null;
  }

  @Override
  public Bundle call(String method, String arg, Bundle extras) {
    Uri at = extras == null ? null : extras.getParcelable("uri");
    Bundle answer = new Bundle();
    if (method.equals("android:createDocument")) {
      String name = extras.getString(Document.COLUMN_DISPLAY_NAME);
      folder(getContext()).mkdirs();
      try {
        if (!new File(folder(getContext()), name).createNewFile()) return null;
      } catch (IOException e) {
        return null;
      }
      answer.putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(at, "out:" + name));
    } else if (method.equals("android:deleteDocument") && made(at) != null) made(at).delete();
    return answer;
  }

  public Cursor query(Uri uri, String[] projection, String where, String[] args, String order) {
    boolean children = "children".equals(uri.getLastPathSegment());
    File made = made(uri);
    if (projection == null)
      projection = new String[] {Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE};
    MatrixCursor cursor = new MatrixCursor(projection);
    if (made != null && made.isFile()) {
      MatrixCursor.RowBuilder row = cursor.newRow();
      for (String k : projection)
        row.add(k.equals(Document.COLUMN_SIZE) ? (Object) made.length()
            : k.equals(Document.COLUMN_LAST_MODIFIED) ? (Object) made.lastModified() : made.getName());
      return cursor;
    }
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
    if (made(uri) != null) return ParcelFileDescriptor.open(made(uri), ParcelFileDescriptor.parseMode(mode));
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
