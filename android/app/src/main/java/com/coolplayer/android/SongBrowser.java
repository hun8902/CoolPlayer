package com.coolplayer.android;

import android.graphics.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.util.*;

/** The songs page seen by song, artist, folder or genre. Rows and playback are shared by all four. */
final class SongBrowser {
  static final String[] KINDS = {"곡", "가수", "폴더", "장르"};
  static final int SONGS = 0, ARTISTS = 1, FOLDERS = 2, GENRES = 3;
  private final MainActivity a;
  int kind;
  /** Folders opened one inside the other; artists and genres are one level deep. */
  final ArrayList<String> trail = new ArrayList<>();

  SongBrowser(MainActivity a) { this.a = a; }

  boolean active() {
    return a.tab.equals("곡") && a.albumFilter.isEmpty() && a.playlistFilter.isEmpty();
  }

  boolean inside() { return active() && kind != SONGS && !trail.isEmpty(); }

  String key() { return trail.isEmpty() ? "" : trail.get(trail.size() - 1); }

  String title() { return a.tr(kind == FOLDERS ? name(key()) : key()); }

  String state() { return kind + ":" + String.join("\n", trail); }

  void restore(String state) {
    if (state == null || !state.matches("(?s)[0-3]:.*")) return;
    kind = state.charAt(0) - '0';
    trail.clear();
    if (state.length() > 2) trail.addAll(Arrays.asList(state.substring(2).split("\n")));
  }

  void back() {
    trail.remove(trail.size() - 1);
    a.query = "";
    a.render();
  }

  void open(int kind, String key) {
    a.now = a.fullLyrics = a.pages.inTools = a.pages.inLyrics = false;
    a.tab = "곡";
    a.query = a.albumFilter = a.playlistFilter = "";
    this.kind = kind;
    trail.clear();
    trail.add(key);
    a.render();
  }

  static String folder(Track t) {
    String path = LibraryCleanup.folder(t);
    return path.isEmpty() ? "앱 안의 곡" : path;
  }

  static String artist(Track t) { return t.artist.trim().isEmpty() ? "알 수 없는 가수" : t.artist.trim(); }

  static String genre(Track t) { return t.genre.trim().isEmpty() ? "장르 없음" : t.genre.trim(); }

  static String name(String folder) {
    String path = folder.replaceFirst("^primary:", "내장 저장공간/");
    if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
    return path.substring(path.lastIndexOf('/') + 1);
  }

  boolean matches(Track t) {
    if (!inside()) return true;
    if (kind == ARTISTS) return artist(t).equalsIgnoreCase(key());
    if (kind == GENRES) return genre(t).equalsIgnoreCase(key());
    return folder(t).equals(key());
  }

  /** What to list instead of songs: every group, or the folders inside this one. */
  TreeMap<String, List<Track>> groups() {
    TreeMap<String, List<Track>> out = new TreeMap<>(SongOrder::natural);
    if (kind == SONGS || kind != FOLDERS && !trail.isEmpty()) return out;
    if (kind != FOLDERS) {
      for (Track t : a.library.tracks)
        out.computeIfAbsent(kind == ARTISTS ? artist(t) : genre(t), k -> new ArrayList<>()).add(t);
      return out;
    }
    String parent = key();
    for (Track t : a.library.tracks) {
      String path = folder(t);
      String child = child(parent, path);
      if (child != null) out.computeIfAbsent(child, k -> new ArrayList<>()).add(t);
    }
    // A chain of folders holding nothing but the next folder is one step, not many.
    TreeMap<String, List<Track>> joined = new TreeMap<>(SongOrder::natural);
    for (Map.Entry<String, List<Track>> e : out.entrySet()) {
      String path = e.getKey();
      while (true) {
        String next = null;
        boolean single = true;
        for (Track t : e.getValue()) {
          String deeper = child(path, folder(t));
          if (deeper == null || next != null && !next.equals(deeper)) { single = false; break; }
          next = deeper;
        }
        if (!single || next == null) break;
        path = next;
      }
      joined.put(path, e.getValue());
    }
    return joined;
  }

  /** The folder directly below {@code parent} on the way to {@code path}, or null when it is not below. */
  static String child(String parent, String path) {
    if (path.equals(parent)) return null;
    String rest = path;
    if (!parent.isEmpty()) {
      String start = parent.endsWith(":") ? parent : parent + "/";
      if (!path.startsWith(start)) return null;
      rest = path.substring(start.length());
    }
    int from = parent.isEmpty() ? rest.indexOf(':') + 1 : 0;
    int end = rest.indexOf('/', from);
    return path.substring(0, path.length() - rest.length()) + (end < 0 ? rest : rest.substring(0, end));
  }

  boolean listing() {
    if (!active() || kind == SONGS) return false;
    if (trail.isEmpty()) return true;
    if (kind != FOLDERS) return false;
    for (Track t : a.library.tracks) if (folder(t).equals(key())) return false;
    return true;
  }

  void segments(LinearLayout parent) {
    LinearLayout bar = a.row();
    bar.setPadding(a.dp(3), a.dp(3), a.dp(3), a.dp(3));
    bar.setBackground(a.shape(a.card, 15));
    for (int i = 0; i < KINDS.length; i++) {
      int index = i;
      TextView key = a.button(KINDS[i], () -> {
        if (kind == index) return;
        kind = index;
        trail.clear();
        a.query = "";
        a.render();
      });
      key.setTextSize(14);
      key.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
      key.setMinimumHeight(a.dp(44));
      key.setSelected(i == kind);
      key.setBackground(i == kind ? a.dockSurface(13) : a.pages.ripple(13));
      key.setTextColor(i == kind ? a.accent : a.ink);
      bar.addView(key, new LinearLayout.LayoutParams(0, -2, 1));
    }
    parent.addView(bar);
  }

  void renderGroups() {
    TreeMap<String, List<Track>> groups = groups();
    LinearLayout head = a.row();
    LinearLayout names = a.column();
    a.heading(names, trail.isEmpty() ? KINDS[kind] : title(), a.tr("전체") + " " + groups.size());
    head.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
    if (trail.isEmpty()) head.addView(a.pages.link("folder", "보관함 정리", a.cleanup::menu));
    a.body.addView(head);
    if (trail.isEmpty()) {
      segments(a.body);
      a.space(a.body, 8);
    }
    List<String> shown = new ArrayList<>(groups.keySet());
    ListView list = a.list = new ListView(a);
    a.adapter = null;
    a.visible.clear();
    list.setDivider(null);
    BaseAdapter rows = new BaseAdapter() {
      public int getCount() { return shown.size(); }
      public String getItem(int i) { return shown.get(i); }
      public long getItemId(int i) { return i; }
      public View getView(int i, View old, ViewGroup parent) { return row(shown.get(i), groups.get(shown.get(i))); }
    };
    list.setAdapter(rows);
    a.pages.search(a.body, kind == ARTISTS ? "가수 검색" : kind == FOLDERS ? "폴더 검색" : "장르 검색", a.query, value -> {
      a.query = value;
      String term = Studio.compact(value);
      shown.clear();
      for (String key : groups.keySet())
        if (term.isEmpty() || Studio.compact(key).contains(term) || Studio.initials(Studio.compact(key)).contains(term)) shown.add(key);
      rows.notifyDataSetChanged();
    });
    a.space(a.body, 6);
    SongStack stack = new SongStack(a, list);
    a.body.addView(stack, new LinearLayout.LayoutParams(-1, 0, 1));
    TextView empty = a.text("표시할 항목이 없습니다", 15, a.muted);
    empty.setGravity(Gravity.CENTER);
    stack.empty(empty);
    if (kind != FOLDERS) stack.index(() -> shown);
    if (!a.query.isEmpty()) {
      String term = Studio.compact(a.query);
      shown.removeIf(key -> !Studio.compact(key).contains(term) && !Studio.initials(Studio.compact(key)).contains(term));
      rows.notifyDataSetChanged();
    }
    a.restorePosition(list, "groups:" + state());
  }

  private Track cover(List<Track> songs) {
    for (Track t : songs) if (!t.art.isEmpty()) return t;
    return songs.isEmpty() ? null : songs.get(0);
  }

  private View row(String key, List<Track> songs) {
    LinearLayout row = a.row();
    row.setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8));
    row.setBackground(a.pages.ripple(14));
    ImageView art = new ImageView(a);
    art.setScaleType(ImageView.ScaleType.CENTER_CROP);
    art.setBackground(a.shape(a.card, kind == ARTISTS ? 26 : 10));
    art.setClipToOutline(true);
    if (kind == FOLDERS) {
      art.setScaleType(ImageView.ScaleType.CENTER);
      art.setImageDrawable(new PlayerGlyph("folder", a.accent, a.dp(24)));
    } else a.artwork(art, cover(songs));
    row.addView(art, new LinearLayout.LayoutParams(a.dp(52), a.dp(52)));
    LinearLayout labels = a.column();
    labels.setPadding(a.dp(12), 0, a.dp(8), 0);
    TextView title = a.text(a.tr(kind == FOLDERS ? name(key) : key), 15, a.ink);
    title.setSingleLine();
    title.setEllipsize(TextUtils.TruncateAt.END);
    labels.addView(title);
    String detail = String.format(a.tr("%d곡"), songs.size());
    if (kind == ARTISTS) {
      Set<String> albums = new HashSet<>();
      for (Track t : songs) albums.add(t.albumLabel());
      detail = a.tr("앨범") + " " + albums.size() + " · " + detail;
    }
    TextView count = a.text(detail, 12, a.muted);
    count.setPadding(0, a.dp(4), 0, 0);
    labels.addView(count);
    row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
    ImageView arrow = new ImageView(a);
    arrow.setImageDrawable(new PlayerGlyph("right", a.muted, a.dp(16)));
    row.addView(arrow);
    row.setOnClickListener(v -> {
      a.query = "";
      trail.add(key);
      a.render();
    });
    return row;
  }

  /** Above the songs of an artist come the albums; above the songs of a folder, the folders inside it. */
  View header() {
    if (!inside() || kind == GENRES) return null;
    LinearLayout box = a.column();
    if (kind == FOLDERS) {
      for (Map.Entry<String, List<Track>> e : groups().entrySet()) box.addView(row(e.getKey(), e.getValue()));
      return box.getChildCount() == 0 ? null : box;
    }
    List<Track> songs = new ArrayList<>();
    for (Track t : a.library.tracks) if (matches(t)) songs.add(t);
    TreeMap<String, List<Track>> albums = SongOrder.albums(songs);
    if (albums.size() < 2) return null;
    TextView caption = a.text(a.tr("앨범") + " " + albums.size(), 14, a.muted);
    caption.setPadding(a.dp(8), a.dp(4), 0, a.dp(8));
    box.addView(caption);
    HorizontalScrollView scroll = new HorizontalScrollView(a);
    scroll.setHorizontalScrollBarEnabled(false);
    LinearLayout strip = a.row();
    strip.setGravity(Gravity.TOP);
    scroll.addView(strip);
    for (Map.Entry<String, List<Track>> e : albums.entrySet()) {
      LinearLayout tile = a.column();
      tile.setPadding(a.dp(6), a.dp(4), a.dp(6), a.dp(8));
      tile.setBackground(a.pages.ripple(14));
      ImageView art = new ImageView(a);
      art.setScaleType(ImageView.ScaleType.CENTER_CROP);
      art.setBackground(a.shape(a.card, 12));
      art.setClipToOutline(true);
      a.artwork(art, cover(e.getValue()));
      tile.addView(art, new LinearLayout.LayoutParams(a.dp(112), a.dp(112)));
      TextView name = a.text(e.getValue().get(0).album, 13, a.ink);
      name.setMaxLines(2);
      name.setEllipsize(TextUtils.TruncateAt.END);
      name.setPadding(a.dp(2), a.dp(7), 0, 0);
      tile.addView(name, new LinearLayout.LayoutParams(a.dp(112), -2));
      tile.setOnClickListener(v -> {
        a.query = "";
        a.albumFilter = e.getKey();
        a.render();
      });
      strip.addView(tile);
    }
    box.addView(scroll);
    TextView below = a.text("곡", 14, a.muted);
    below.setPadding(a.dp(8), a.dp(10), 0, a.dp(4));
    box.addView(below);
    return box;
  }
}
