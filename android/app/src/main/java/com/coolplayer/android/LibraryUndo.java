package com.coolplayer.android;

import com.coolplayer.android.Library.Track;
import java.util.*;

/** Runs a change that takes something away, and offers it back. Only what this change touched is restored. */
final class LibraryUndo {
  static void run(MainActivity a, String message, Runnable change) {
    Library lib = a.library;
    List<Track> songs = new ArrayList<>(lib.tracks);
    LinkedHashMap<String, ArrayList<String>> lists = copy(lib.playlists);
    change.run();
    lib.save();
    a.render();
    LinkedHashMap<String, ArrayList<String>> after = copy(lib.playlists);
    a.undo.show(message, () -> {
      Set<String> known = new HashSet<>();
      for (Track t : a.library.tracks) known.add(t.id);
      for (int i = 0; i < songs.size(); i++) {
        Track t = songs.get(i);
        if (!known.add(t.id)) continue;
        a.library.tracks.add(Math.min(i, a.library.tracks.size()), t);
        FolderSync.exclude(a, t, false);
      }
      LinkedHashMap<String, ArrayList<String>> result = new LinkedHashMap<>();
      for (Map.Entry<String, ArrayList<String>> old : lists.entrySet()) {
        ArrayList<String> now = a.library.playlists.get(old.getKey());
        if (Objects.equals(now, after.get(old.getKey()))) result.put(old.getKey(), old.getValue());
        else if (now != null) result.put(old.getKey(), now);
      }
      for (Map.Entry<String, ArrayList<String>> now : a.library.playlists.entrySet())
        if (!result.containsKey(now.getKey()) && (!after.containsKey(now.getKey()) || !now.getValue().equals(after.get(now.getKey()))))
          result.put(now.getKey(), now.getValue());
      a.library.playlists.clear();
      a.library.playlists.putAll(result);
      a.library.save();
      a.render();
    });
  }

  private static LinkedHashMap<String, ArrayList<String>> copy(Map<String, ArrayList<String>> lists) {
    LinkedHashMap<String, ArrayList<String>> out = new LinkedHashMap<>();
    for (Map.Entry<String, ArrayList<String>> e : lists.entrySet()) out.put(e.getKey(), new ArrayList<>(e.getValue()));
    return out;
  }

  /** Takes songs out of the library and out of what is playing. The files stay where they are. */
  static void remove(MainActivity a, List<Track> songs) {
    Set<String> ids = new HashSet<>(Studio.ids(songs));
    run(a, songs.size() == 1 ? String.format(a.tr("‘%s’ 보관함에서 뺐습니다"), songs.get(0).title)
        : String.format(a.tr("%d곡을 보관함에서 뺐습니다"), songs.size()), () -> {
      for (Track t : songs) FolderSync.exclude(a, t, true);
      a.library.tracks.removeIf(t -> ids.contains(t.id));
      for (ArrayList<String> list : a.library.playlists.values()) list.removeIf(ids::contains);
      PlaybackService.removeDeleted(ids);
    });
  }
}
