package com.coolplayer.android;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.system.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** File identity, validation and deletion are independent of the displayed title. */
final class MusicFiles {
  static String key(String address) {
    if (address == null || address.isEmpty()) return "";
    Uri u = Uri.parse(address);
    if ("content".equals(u.getScheme()))
      try {
        return u.getAuthority() + "\n" + DocumentsContract.getDocumentId(u);
      } catch (IllegalArgumentException ignored) {
      }
    return address;
  }

  static String fileId(ContentResolver resolver, Uri uri) {
    try (ParcelFileDescriptor fd = resolver.openFileDescriptor(uri, "r")) {
      if (fd == null) return null;
      StructStat st = Os.fstat(fd.getFileDescriptor());
      if (!OsConstants.S_ISREG(st.st_mode) || st.st_ino == 0) return null;
      return st.st_dev + ":" + st.st_ino;
    } catch (Exception e) {
      return null;
    }
  }

  static String name(Context c, Uri u) {
    if ("file".equals(u.getScheme())) return u.getLastPathSegment();
    try (Cursor row =
        c.getContentResolver()
            .query(u, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
      if (row != null && row.moveToFirst() && !row.isNull(0)) return row.getString(0);
    } catch (RuntimeException ignored) {
    }
    return "";
  }

  static boolean lyricName(String filename) {
    String lower = filename.toLowerCase(Locale.ROOT);
    return lower.endsWith(".lrc") || lower.endsWith(".txt");
  }

  static String validText(String text) throws IOException {
    if (text.trim().isEmpty()
        || text.indexOf(0) >= 0
        || text.indexOf('\uFFFD') >= 0
        || text.getBytes(StandardCharsets.UTF_8).length > 2_000_000)
      throw new IOException("Invalid text");
    return text;
  }

  static final class Plan {
    final ArrayList<Library.Track> targets = new ArrayList<>();
    final HashSet<String> audio = new HashSet<>();
    final LinkedHashMap<String, String> lyrics = new LinkedHashMap<>();
    final HashSet<String> keep = new HashSet<>();
    int blocked;
    final ArrayList<String> labels = new ArrayList<>();

    Plan(Collection<Library.Track> all, Set<String> selected) {
      // A virtual track never owns the original. Require removing its references first.
      Set<String> shared = new HashSet<>();
      for (Library.Track t : all) if (t.clip()) shared.add(key(t.uri));
      for (Library.Track t : all) {
        if (!selected.contains(t.id)) continue;
        if (t.clip() || shared.contains(key(t.uri))) {
          blocked++;
          continue;
        }
        if (audio.add(key(t.uri))) targets.add(t.copy());
      }
      for (Library.Track t : all) {
        keep.add(key(t.uri));
        if (!audio.contains(key(t.uri))) keep.add(key(t.lyricUri));
      }
    }

    void describe(Context context) {
      for (Library.Track t : targets) {
        Uri audio = Uri.parse(t.uri);
        labels.add(t.title + "\n" + name(context, audio) + "\n" + Uri.decode(t.uri));
        if (t.lyricUri.isEmpty() || keep.contains(key(t.lyricUri))) continue;
        Uri lyric = Uri.parse(t.lyricUri);
        String filename = name(context, lyric);
        if (lyricName(filename) && DocumentsContract.isDocumentUri(context, lyric))
          lyrics.put(key(t.lyricUri), t.lyricUri);
      }
    }
  }

  static final class Outcome {
    final Set<String> removed = new HashSet<>();
    int failed;
  }

  static Outcome delete(Context c, Plan plan, boolean includeLyrics) {
    Outcome out = new Outcome();
    if (LibraryStore.get(c).failure != null) {
      out.failed = plan.targets.size();
      return out;
    }
    Library catalog = Library.catalog(c);
    Set<String> linked = new HashSet<>(), identities = new HashSet<>();
    for (Library.Track other : catalog.page(0, catalog.tracks.size()))
      if (other.clip() && linked.add(key(other.uri))) {
        String file = fileId(c.getContentResolver(), Uri.parse(other.uri));
        if (file != null) identities.add(file);
      }
    for (Library.Track t : plan.targets) {
      try {
        if (linked.contains(key(t.uri))
            || (!identities.isEmpty()
                && identities.contains(fileId(c.getContentResolver(), Uri.parse(t.uri)))))
          throw new IOException("Shared video");
        remove(c, t.uri);
        out.removed.add(key(t.uri));
      } catch (Exception e) {
        out.failed++;
      }
    }
    if (includeLyrics) {
      Set<String> protectedFiles = new HashSet<>();
      Library current = Library.catalog(c);
      for (Library.Track t : current.page(0, current.tracks.size())) {
        protectedFiles.add(key(t.uri));
        if (!out.removed.contains(key(t.uri))) protectedFiles.add(key(t.lyricUri));
      }
      for (String address : plan.lyrics.values()) {
        if (protectedFiles.contains(key(address))) continue;
        try {
          if (!lyricName(name(c, Uri.parse(address)))) throw new IOException();
          remove(c, address);
        } catch (Exception e) {
          out.failed++;
        }
      }
    }
    return out;
  }

  private static void remove(Context c, String location) throws Exception {
    Uri uri = Uri.parse(location);
    if ("file".equals(uri.getScheme())) {
      File f = new File(uri.getPath()).getCanonicalFile();
      if (!new File(c.getFilesDir(), "experience").getCanonicalFile().equals(f.getParentFile())
              && !f.getPath().startsWith(Incoming.folder(c).getCanonicalPath() + "/")
              && !RemoteSaver.owns(c, f)
          || !f.isFile()
          || !f.delete()) throw new IOException("Cannot delete bundled file");
    } else if (!DocumentsContract.isDocumentUri(c, uri)
        || !DocumentsContract.deleteDocument(c.getContentResolver(), uri))
      throw new IOException("Delete unsupported");
  }
}
