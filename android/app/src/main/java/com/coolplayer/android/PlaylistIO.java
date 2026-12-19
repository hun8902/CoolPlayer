package com.coolplayer.android;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class PlaylistIO {
  static String clean(String raw) {
    return raw.replace('\r', ' ').replace('\n', ' ');
  }

  static String file(Context c, Library.Track t) {
    String name = MusicFiles.name(c, Uri.parse(t.uri));
    if (name.isEmpty()) name = Uri.parse(t.uri).getLastPathSegment();
    if (name == null || name.isEmpty()) name = t.title;
    return clean(name.substring(name.lastIndexOf('/') + 1));
  }

  static void write(Context c, Library lib, String name, OutputStream output) throws Exception {
    try (Writer w = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8))) {
      w.write("#EXTM3U\n#PLAYLIST:" + clean(name) + "\n");
      for (String id : lib.playlists.get(name)) {
        Library.Track t = lib.find(id);
        if (t == null) continue;
        w.write(
            "#EXTINF:"
                + (t.duration / 1000)
                + ","
                + clean(t.artist + " - " + t.title)
                + "\n#COOLPLAYER:"
                + clean(id)
                + "\n");
        if (t.clip())
          w.write(
              "#EXTVLCOPT:start-time="
                  + (t.startMs / 1000.)
                  + "\n#EXTVLCOPT:stop-time="
                  + (t.endMs / 1000.)
                  + "\n");
        w.write("./" + file(c, t) + "\n");
      }
    }
  }

  final ArrayList<String> ids = new ArrayList<>();
  String title = "가져온 재생목록";
  int skipped;

  static PlaylistIO parse(Context c, Library lib, InputStream in) throws Exception {
    PlaylistIO result = new PlaylistIO();
    String raw =
        new String(Library.readBytes(in, 4000000), StandardCharsets.UTF_8).replace("\ufeff", "");
    Map<String, List<Library.Track>> byName = new HashMap<>();
    for (Library.Track t : lib.tracks)
      byName.computeIfAbsent(file(c, t).toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(t);
    String id = "", label = "";
    long start = -1, end = -1;
    for (String line : raw.split("\\r?\\n")) {
      line = line.trim();
      if (line.isEmpty()) continue;
      if (line.startsWith("#")) {
        if (line.startsWith("#COOLPLAYER:")) id = line.substring(12);
        if (line.startsWith("#PLAYLIST:")) result.title = line.substring(10);
        if (line.startsWith("#EXTINF:")) label = line.substring(line.indexOf(',') + 1);
        if (line.startsWith("#EXTVLCOPT:start-time="))
          start = Math.round(1000 * Double.parseDouble(line.substring(line.indexOf('=') + 1)));
        if (line.startsWith("#EXTVLCOPT:stop-time="))
          end = Math.round(1000 * Double.parseDouble(line.substring(line.indexOf('=') + 1)));
        continue;
      }
      String path = line.replace('\\', '/');
      String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
      List<Library.Track> entries = byName.get(name);
      if (entries == null) entries = byName.getOrDefault(Uri.decode(name), Collections.emptyList());
      Library.Track match = lib.find(id);
      if (match == null) {
        int matches = 0, labels = 0;
        Library.Track exact = null;
        for (Library.Track t : entries) {
          if (start >= 0 ? t.startMs != start || t.endMs != end : t.clip()) continue;
          match = t;
          matches++;
          if ((t.artist + " - " + t.title).equalsIgnoreCase(label)) {
            labels++;
            exact = t;
          }
        }
        if (matches != 1) match = labels == 1 ? exact : null;
      }
      if (match != null) result.ids.add(match.id);
      else result.skipped++;
      id = label = "";
      start = end = -1;
    }
    return result;
  }
}
