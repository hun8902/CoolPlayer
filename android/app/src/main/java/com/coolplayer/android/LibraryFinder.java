package com.coolplayer.android;

import android.view.*;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.util.*;

/** One search for the whole library: artists, albums, folders and genres stand above the songs that fit. */
final class LibraryFinder {
  private static final int FEW = 3;
  static final String[] ICONS = {"album", "music", "folder", "wave"};
  private final MainActivity a;
  private String[] from;
  private String opened = "", wide = "";

  LibraryFinder(MainActivity a) { this.a = a; }

  static final class Place {
    final int kind;
    final String key, name;
    final List<Track> songs = new ArrayList<>();
    Place(int kind, String key, String name) { this.kind = kind; this.key = key; this.name = name; }
  }

  /** {@link SongBrowser}'s kinds; an album takes the place of the songs. */
  List<Place> find(String words) {
    String term = Studio.compact(words);
    List<Place> out = new ArrayList<>();
    if (term.isEmpty()) return out;
    LinkedHashMap<String, Place> all = new LinkedHashMap<>();
    for (Track t : a.library.tracks) {
      add(all, SongBrowser.ARTISTS, SongBrowser.artist(t), SongBrowser.artist(t), t);
      add(all, SongBrowser.SONGS, t.albumLabel(), t.album, t);
      add(all, SongBrowser.GENRES, SongBrowser.genre(t), SongBrowser.genre(t), t);
      String folder = SongBrowser.folder(t);
      add(all, SongBrowser.FOLDERS, folder, SongBrowser.name(folder), t);
    }
    for (Place p : all.values()) {
      String name = Studio.compact(p.name);
      if (!name.isEmpty() && (name.contains(term) || Studio.initials(name).contains(term))) out.add(p);
    }
    int[] order = {1, 0, 3, 2};
    out.sort(Comparator.comparingInt((Place p) -> order[p.kind])
        .thenComparingInt(p -> Studio.compact(p.name).startsWith(term) ? 0 : 1)
        .thenComparing(p -> p.name, SongOrder::natural));
    return out;
  }

  private static void add(Map<String, Place> all, int kind, String key, String name, Track t) {
    all.computeIfAbsent(kind + key.toLowerCase(Locale.ROOT), k -> new Place(kind, key, name)).songs.add(t);
  }

  /** @return whether anything was found. */
  boolean places(LinearLayout box) {
    box.removeAllViews();
    List<Place> found = find(a.query);
    // One word is a name first; it is a wish only when no song is called that.
    MusicQuery wish = a.visible.isEmpty() || a.query.trim().contains(" ") ? MusicQuery.of(a.query) : null;
    if (found.isEmpty() && wish == null) return false;
    a.space(box, 4);
    LinearLayout card = a.pages.card();
    box.addView(card);
    if (wish != null) {
      String words = a.query;
      a.pages.row(card, "search", "이 조건으로 찾기", wish.describe(a), a.accent, () -> MusicQuery.run(a.studio, words));
    }
    boolean open = wide.equals(a.query);
    int[] seen = new int[4];
    int left = 0;
    for (Place p : found) {
      if (!open && seen[p.kind]++ >= FEW) { left++; continue; }
      a.pages.row(card, ICONS[p.kind], a.tr(p.name), detail(p), a.accent, () -> open(p));
    }
    if (left > 0) {
      TextView more = a.pages.link("down", String.format(a.tr("%d개 더 보기"), left), () -> {
        wide = a.query;
        places(box);
      });
      box.addView(more);
    }
    TextView below = a.text("곡", 14, a.muted);
    below.setPadding(a.dp(8), a.dp(12), 0, a.dp(4));
    if (!a.visible.isEmpty()) box.addView(below);
    return true;
  }

  String detail(Place p) {
    return a.tr(p.kind == SongBrowser.SONGS ? "앨범" : SongBrowser.KINDS[p.kind])
        + (p.kind == SongBrowser.SONGS ? " · " + p.songs.get(0).artist : "") + " · " + String.format(a.tr("%d곡"), p.songs.size());
  }

  private String here() { return a.tab + "\n" + a.albumFilter + "\n" + a.browser.state(); }

  void open(Place p) {
    String[] now = {a.tab, a.browser.state(), a.query};
    if (p.kind == SongBrowser.SONGS) {
      a.query = "";
      a.albumFilter = p.key;
      a.render();
    } else a.browser.open(p.kind, p.key);
    from = now;
    opened = here();
  }

  /** Leaving what a search result opened goes back to that search. */
  boolean back() {
    if (from == null || !opened.equals(here())) return false;
    a.tab = from[0];
    a.albumFilter = "";
    a.browser.trail.clear();
    a.browser.restore(from[1]);
    a.query = from[2];
    from = null;
    a.render();
    return true;
  }
}
