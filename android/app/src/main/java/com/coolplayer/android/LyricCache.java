package com.coolplayer.android;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Answers already received from the lyrics services, so that no question is asked twice. */
final class LyricCache {
  static final long DAY = 86_400_000L, FOUND = 14 * DAY, EMPTY = 3 * DAY;
  private static final int FILES = 1200;
  private static final long BYTES = 24_000_000;
  private static int writes;

  static File folder(Context c) { return new File(c.getCacheDir(), "lyric-answers"); }

  private static File file(Context c, String url) {
    return new File(folder(c), FolderSync.signature(url).replaceAll("[^A-Za-z0-9]", "_"));
  }

  /** @return the stored answer, "" for a stored "nothing found", or null when the service must be asked. */
  static String get(Context c, String url, long maxAge) {
    File f = file(c, url);
    long age = System.currentTimeMillis() - f.lastModified();
    if (f.lastModified() == 0 || age < 0 || age > maxAge) return null;
    try {
      String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
      if (!text.startsWith(url + "\n")) return null;
      String body = text.substring(url.length() + 1);
      return age > EMPTY && (body.isEmpty() || body.trim().equals("[]")) ? null : body;
    } catch (IOException e) {
      return null;
    }
  }

  static synchronized void put(Context c, String url, String body) {
    if (body.length() > 400_000) return;
    File folder = folder(c), f = file(c, url), part = new File(f.getPath() + ".part");
    if (!folder.isDirectory() && !folder.mkdirs()) return;
    try {
      Files.write(part.toPath(), (url + "\n" + body).getBytes(StandardCharsets.UTF_8));
      Files.move(part.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException e) {
      part.delete();
    }
    if (++writes % 40 == 1) trim(folder);
  }

  static void trim(File folder) {
    File[] files = folder.listFiles();
    if (files == null) return;
    Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
    long total = 0;
    for (int i = 0; i < files.length; i++) {
      total += files[i].length();
      if (i >= FILES || total > BYTES) files[i].delete();
    }
  }
}
