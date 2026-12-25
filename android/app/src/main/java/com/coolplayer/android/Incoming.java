package com.coolplayer.android;

import android.content.*;
import android.net.Uri;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Music opened from a file manager, a messenger or another app. */
final class Incoming {
  static final String FOLDER = "received";
  private static final int MOST = 200;

  static List<Uri> files(Intent in) {
    LinkedHashSet<Uri> out = new LinkedHashSet<>();
    if (in == null || in.getAction() == null || (in.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return new ArrayList<>();
    switch (in.getAction()) {
      case Intent.ACTION_VIEW:
        if (in.getData() != null) out.add(in.getData());
        break;
      case Intent.ACTION_SEND:
        Uri one = in.getParcelableExtra(Intent.EXTRA_STREAM);
        if (one != null) out.add(one);
        break;
      case Intent.ACTION_SEND_MULTIPLE:
        ArrayList<Uri> many = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
        if (many != null) out.addAll(many);
        break;
      default:
        return new ArrayList<>();
    }
    // Another app may name any path; only what it was allowed to hand over is read.
    out.removeIf(u -> !"content".equals(u.getScheme()));
    return new ArrayList<>(out);
  }

  /** Plays right away. A file that would be out of reach later is copied, because the permission ends with the visit. */
  static void open(MainActivity a, Intent in) {
    if (Intent.ACTION_VIEW.equals(in.getAction()) && MacPair.link(in.getData())) {
      Uri link = in.getData();
      in.setAction(null);
      MacPair.open(a.studio, link);
      return;
    }
    List<Uri> uris = files(in);
    if (uris.isEmpty()) return;
    in.setAction(null); // Turning the screen must not play it again.
    if (uris.size() > MOST) { a.toast("한 번에 200개까지 열 수 있습니다"); return; }
    boolean lasting = (in.getFlags() & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0;
    if (uris.size() > 3) a.toast("파일을 여는 중입니다");
    a.io.execute(() -> {
      Library read = Library.empty(a);
      List<String> ids = new ArrayList<>();
      for (Uri uri : uris) {
        Track known = a.library.byDocument(uri.toString());
        if (known != null) { ids.add(known.id); continue; }
        File copy = null;
        try {
          Uri keep = uri;
          if (!lasting || !hold(a, uri)) keep = Uri.fromFile(copy = copy(a, uri));
          Track t = read.add(keep);
          ids.add(t.id);
        } catch (Exception | OutOfMemoryError e) {
          if (copy != null) copy.delete();
          read.failed(uri, e);
        }
      }
      a.organizer.ui(() -> {
        List<Track> songs = new ArrayList<>(), fresh = new ArrayList<>();
        for (Track t : read.tracks) {
          Track same = twin(a.library, t);
          if (same != null) {
            // The very same song is here already; keep one.
            drop(a, t);
            ids.replaceAll(id -> id.equals(t.id) ? same.id : id);
          } else {
            a.library.append(t);
            fresh.add(t);
          }
        }
        for (String id : ids) if (a.library.find(id) != null) songs.add(a.library.find(id));
        if (!read.failedFiles.isEmpty()) new SheetDialog.Builder(a).setTitle("열 수 없는 파일")
            .setMessage(String.join("\n\n", read.failedFiles)).setPositiveButton("확인", null).show();
        if (songs.isEmpty()) return;
        if (!fresh.isEmpty()) a.library.save();
        Runnable play = new Runnable() {
          int tries;
          public void run() {
            if (a.destroyed) return;
            if (a.player == null && tries++ < 50) { a.handler.postDelayed(this, 100); return; }
            a.play(songs, 0);
            a.now = true;
            a.render();
            if (!fresh.isEmpty()) a.undo.show(fresh.size() == 1 ? a.tr("보관함에 넣었습니다")
                : String.format(a.tr("%d곡을 보관함에 넣었습니다"), fresh.size()), () -> LibraryUndo.remove(a, fresh));
          }
        };
        play.run();
      });
    });
  }

  static Track twin(Library lib, Track t) {
    if (t.duration <= 0) return null;
    for (Track one : lib.tracks)
      if (!one.missing && !one.clip() && one.duration == t.duration && one.title.equals(t.title) && one.artist.equals(t.artist)
          && one.album.equals(t.album) && one.format.equals(t.format)) return one;
    return null;
  }

  private static boolean hold(Context c, Uri uri) {
    try {
      c.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
      return true;
    } catch (SecurityException e) {
      return false;
    }
  }

  static File folder(Context c) { return new File(c.getFilesDir(), FOLDER); }

  private static File copy(Context c, Uri uri) throws Exception {
    File dir = folder(c);
    if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException();
    String name = MusicFiles.name(c, uri);
    name = AudioExport.safeName(name == null || name.isEmpty() ? "음원" : name);
    File own = new File(dir, UUID.randomUUID().toString().substring(0, 8));
    if (!own.mkdirs()) throw new IOException();
    File out = new File(own, name);
    try (InputStream in = c.getContentResolver().openInputStream(uri)) {
      if (in == null) throw new FileNotFoundException();
      if (dir.getUsableSpace() < 50_000_000L) throw new IOException("ENOSPC");
      Files.copy(in, out.toPath(), StandardCopyOption.REPLACE_EXISTING);
      return out;
    } catch (IOException | RuntimeException e) {
      out.delete();
      own.delete();
      throw e;
    }
  }

  static void drop(Context c, Track t) {
    File f = new File(String.valueOf(Uri.parse(t.uri).getPath()));
    if (!"file".equals(Uri.parse(t.uri).getScheme()) || !f.getPath().startsWith(folder(c).getPath() + "/")) return;
    f.delete();
    f.getParentFile().delete();
    if (!t.art.isEmpty()) new File(t.art).delete();
  }

  /** Copies whose song has left the library. */
  static long sweep(Context c, Set<String> used, boolean clean) {
    long freed = 0;
    File[] all = folder(c).listFiles();
    if (all == null || !clean) return 0;
    for (File own : all) {
      File[] inside = own.listFiles();
      if (System.currentTimeMillis() - own.lastModified() < 86_400_000L) continue;
      boolean needed = false;
      if (inside != null) for (File f : inside) needed |= used.contains(Uri.fromFile(f).toString());
      if (needed) continue;
      if (inside != null) for (File f : inside) { long size = f.length(); if (f.delete()) freed += size; }
      own.delete();
    }
    return freed;
  }
}
