package com.coolplayer.android;

import android.view.*;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.util.*;

/** Several songs picked in the list itself, with what can be done to them at the bottom of the screen. */
final class SongSelection {
  private final MainActivity a;
  final LinkedHashSet<String> ids = new LinkedHashSet<>();
  boolean active;
  private TextView count, all;

  SongSelection(MainActivity a) { this.a = a; }

  void begin(Track first) {
    active = true;
    ids.clear();
    if (first != null) ids.add(first.id);
    a.render();
  }

  void end() {
    if (!active) return;
    active = false;
    ids.clear();
    a.render();
  }

  boolean has(Track t) { return ids.contains(t.id); }

  void toggle(Track t) {
    if (!ids.remove(t.id)) ids.add(t.id);
    refresh();
  }

  void refresh() {
    if (count != null) count.setText(ids.isEmpty() ? a.tr("곡을 선택하세요") : String.format(Locale.getDefault(), a.tr("%d곡 선택"), ids.size()));
    if (all != null) all.setText(a.tr(everything() ? "모두 해제" : "모두 선택"));
    if (a.adapter != null) a.adapter.notifyDataSetChanged();
  }

  private boolean everything() {
    if (a.visible.isEmpty()) return false;
    for (Track t : a.visible) if (!ids.contains(t.id)) return false;
    return true;
  }

  List<Track> songs() {
    LinkedHashSet<Track> out = new LinkedHashSet<>();
    for (Track t : a.visible) if (ids.contains(t.id)) out.add(t);
    for (String id : ids) {
      Track t = a.library.find(id);
      if (t != null) out.add(t);
    }
    return new ArrayList<>(out);
  }

  void header(LinearLayout parent) {
    LinearLayout row = a.row();
    row.addView(a.icon("close", a.tr("선택 끝내기"), this::end));
    count = a.text("", 19, a.ink);
    count.setTypeface(null, android.graphics.Typeface.BOLD);
    count.setPadding(a.dp(6), 0, 0, 0);
    count.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    row.addView(count, new LinearLayout.LayoutParams(0, -2, 1));
    all = a.pages.link("list", "모두 선택", () -> {
      if (everything()) for (Track t : a.visible) ids.remove(t.id);
      else for (Track t : a.visible) ids.add(t.id);
      refresh();
    });
    all.setCompoundDrawablesRelative(null, null, null, null);
    all.setTextColor(a.accent);
    row.addView(all);
    parent.addView(row);
  }

  /** Runs on what is picked, then leaves the mode. */
  private void with(java.util.function.Consumer<List<Track>> action) {
    List<Track> songs = songs();
    if (songs.isEmpty()) { a.toast("먼저 곡을 선택하세요"); return; }
    end();
    action.accept(songs);
  }

  View bar() {
    LinearLayout bar = a.row();
    bar.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
    bar.setBackground(a.dockSurface(24));
    bar.setElevation(a.dp(6));
    a.pages.quick(bar, "next", "다음에 재생", () -> with(a.queuePanel::next));
    a.pages.quick(bar, "queue", "대기열에 추가", () -> with(a.queuePanel::append));
    a.pages.quick(bar, "playlist", "목록에 담기", () -> with(a::addPlaylist));
    a.pages.quick(bar, "more", "더보기", () -> {
      List<Track> songs = songs();
      if (songs.isEmpty()) { a.toast("먼저 곡을 선택하세요"); return; }
      a.studio.act(songs, a.playlistFilter);
    });
    return bar;
  }
}
