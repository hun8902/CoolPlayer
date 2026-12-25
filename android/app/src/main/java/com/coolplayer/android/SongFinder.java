package com.coolplayer.android;

import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.util.*;

/** One box for names, a line of the lyrics or a whole sentence; the ways to look around stand below it. */
final class SongFinder {
  private static final int ROWS = 40;
  private static final String[] EXAMPLES =
      {"비 오는 날 조용한 곡", "운전하면서 자주 들은 신나는 곡 1시간", "최근 한 달 동안 안 들은 즐겨찾기", "별점 4 이상 발라드"};

  /** The words of a lyric line, without its times. */
  static String line(Track t, String term) {
    if (t.lyrics.isEmpty() || term.length() < 2 || !Studio.compact(t.lyrics).contains(term)) return null;
    for (String line : t.lyrics.split("\n")) {
      String text = line.replaceAll("\\[[^\\]]*]|<[0-9:.]+>", "").trim();
      if (Studio.compact(text).contains(term)) return text;
    }
    return "";
  }

  static void show(Studio s, String first) {
    MainActivity a = s.a;
    LinearLayout box = a.column(), body = a.column();
    ScrollView scroll = new ScrollView(a);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.addView(body);
    SheetDialog[] sheet = {null};
    int[] turn = {0};
    java.util.function.Consumer<String> draw = words -> {
      int now = ++turn[0];
      scroll.scrollTo(0, 0);
      if (words.trim().isEmpty()) {
        around(s, body, sheet);
        return;
      }
      results(s, body, sheet, words, Collections.emptyMap());
      String term = Studio.compact(words);
      List<Track> songs = new ArrayList<>(a.library.tracks);
      java.util.function.Predicate<Track> named = Studio.named(words);
      a.handler.postDelayed(() -> {
        if (now != turn[0] || a.destroyed) return;
        a.searchIo.execute(() -> {
          Map<String, String> lines = new HashMap<>();
          for (Track t : songs) {
            if (now != turn[0]) return;
            if (named.test(t)) continue;
            String found = line(t, term);
            if (found != null) lines.put(t.id, found);
          }
          if (!lines.isEmpty()) a.organizer.ui(() -> {
            if (now == turn[0] && sheet[0].isShowing()) results(s, body, sheet, words, lines);
          });
        });
      }, 260);
    };
    a.pages.search(box, "제목, 가수, 가사 한 줄, 듣고 싶은 음악", first, draw);
    a.space(box, 10);
    box.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    sheet[0] = new SheetDialog.Builder(a).setTitle("곡 찾기").setFlexibleView(box).create();
    draw.accept(first);
    sheet[0].setOnDismissListener(d -> turn[0]++);
    sheet[0].show();
  }

  private static void caption(MainActivity a, LinearLayout body, String words) {
    TextView v = a.text(words, 13, a.muted);
    v.setPadding(a.dp(6), a.dp(body.getChildCount() == 0 ? 2 : 18), a.dp(6), a.dp(8));
    if (android.os.Build.VERSION.SDK_INT >= 28) v.setAccessibilityHeading(true);
    body.addView(v);
  }

  private static void around(Studio s, LinearLayout body, SheetDialog[] sheet) {
    MainActivity a = s.a;
    body.removeAllViews();
    caption(a, body, "이렇게 적어도 찾습니다");
    Panel.Flow keys = new Panel.Flow(a);
    for (String example : EXAMPLES)
      keys.addView(a.button(example, () -> {
        EditText field = sheet[0].findViewById(android.R.id.content).findViewWithTag("search-field");
        field.setText(a.tr(example));
        field.setSelection(field.length());
      }));
    body.addView(keys);
    caption(a, body, "모아 보기");
    LinearLayout some = a.pages.card();
    body.addView(some);
    row(s, some, sheet, "history", "최근 재생", 9);
    row(s, some, sheet, "add", "최근 추가", 8);
    row(s, some, sheet, "heart", "즐겨찾기", 10);
    row(s, some, sheet, "lyrics", "가사 없음", 11);
    row(s, some, sheet, "album", "표지 없음", 12);
    row(s, some, sheet, "link", "연결 끊김", 14);
    row(s, some, sheet, "music", "대표 버전만", 17);
    caption(a, body, "나누어 보기");
    LinearLayout by = a.pages.card();
    body.addView(by);
    for (int kind : new int[] {SongBrowser.ARTISTS, SongBrowser.FOLDERS, SongBrowser.GENRES})
      a.pages.row(by, new String[] {"", "music", "folder", "wave"}[kind], SongBrowser.KINDS[kind], "", a.accent, () -> {
        sheet[0].dismiss();
        a.browser.open(kind, "");
        a.browser.trail.clear();
        a.render();
      });
    row(s, by, sheet, "album", "앨범 아티스트", 2);
    row(s, by, sheet, "edit", "작곡가", 4);
    row(s, by, sheet, "clock", "연도", 5);
    row(s, by, sheet, "bookmark", "태그", 6);
    row(s, by, sheet, "heart", "별점", 7);
    row(s, by, sheet, "info", "파일 형식", 15);
    row(s, by, sheet, "download", "가져온 위치", 16);
    row(s, by, sheet, "remove", "자동으로 가져오지 않는 폴더", 18);
    a.space(body, 24);
  }

  private static void row(Studio s, LinearLayout card, SheetDialog[] sheet, String icon, String name, int which) {
    s.a.pages.row(card, icon, name, "", s.a.accent, () -> s.browse(which, name));
  }

  private static void results(Studio s, LinearLayout body, SheetDialog[] sheet, String words, Map<String, String> lines) {
    MainActivity a = s.a;
    body.removeAllViews();
    java.util.function.Predicate<Track> named = Studio.named(words);
    List<Track> songs = new ArrayList<>(), byLine = new ArrayList<>();
    for (Track t : a.library.tracks) {
      if (named.test(t)) songs.add(t);
      else if (lines.containsKey(t.id)) byLine.add(t);
    }
    SongOrder.sort(songs, SongOrder.TITLE, false);
    songs.addAll(byLine);
    MusicQuery query = MusicQuery.of(words);
    if (query != null) {
      LinearLayout card = a.pages.card();
      body.addView(card);
      a.pages.row(card, "search", "이 조건으로 찾기", query.describe(a), a.accent, () -> MusicQuery.run(s, words));
    }
    List<LibraryFinder.Place> places = a.finder.find(words);
    if (!places.isEmpty()) {
      if (body.getChildCount() > 0) a.space(body, 12);
      LinearLayout card = a.pages.card();
      body.addView(card);
      for (int i = 0; i < Math.min(5, places.size()); i++) {
        LibraryFinder.Place p = places.get(i);
        a.pages.row(card, LibraryFinder.ICONS[p.kind], a.tr(p.name), a.finder.detail(p), a.accent, () -> {
          sheet[0].dismiss();
          a.now = a.fullLyrics = a.pages.inTools = a.pages.inLyrics = false;
          if (!a.tab.equals("앨범")) a.tab = "곡";
          a.playlistFilter = "";
          a.finder.open(p);
        });
      }
    }
    if (songs.isEmpty()) {
      if (body.getChildCount() == 0) {
        TextView none = a.text("찾은 곡이 없습니다. 다른 말로 찾아 보세요.", 15, a.muted);
        none.setPadding(a.dp(8), a.dp(24), a.dp(8), a.dp(24));
        none.setGravity(Gravity.CENTER);
        none.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(none);
      }
      return;
    }
    LinearLayout head = a.row();
    TextView count = a.text(String.format(a.tr("%d곡"), songs.size()), 13, a.muted);
    count.setPadding(a.dp(6), 0, 0, 0);
    head.addView(count, new LinearLayout.LayoutParams(0, -2, 1));
    head.addView(a.pages.link("list", "모두 보기", () -> s.preview(words, songs)));
    body.addView(head);
    LinearLayout card = a.pages.card();
    body.addView(card);
    for (int i = 0; i < Math.min(ROWS, songs.size()); i++) {
      Track t = songs.get(i);
      int at = i;
      String line = lines.get(t.id);
      a.pages.row(card, line == null ? "music" : "lyrics", t.title,
          line == null || line.isEmpty() ? t.artist + " · " + t.album : t.artist + " · " + line, a.accent, () -> {
            sheet[0].dismiss();
            a.play(songs, at);
          });
    }
    a.space(body, 24);
  }
}
