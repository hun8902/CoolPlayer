package com.coolplayer.android;

import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** Secondary library destinations share the player's controller and keep their own navigation state. */
final class LibraryPages {
  final MainActivity a;
  final LyricsLibraryPage lyrics;
  boolean inTools, inLyrics, returnPlayer, returnFull;
  String category = "", term = "";
  int toolScroll;

  LibraryPages(MainActivity a) {
    this.a = a;
    lyrics = new LyricsLibraryPage(a);
  }

  boolean active() { return inTools || inLyrics; }

  private void enter() {
    if (!active()) {
      returnPlayer = a.now;
      returnFull = a.fullLyrics;
    }
    a.fullLyrics = a.now = false;
  }

  void tools() {
    enter();
    inTools = true;
    inLyrics = false;
    category = term = "";
    toolScroll = 0;
    a.render();
  }

  void manage(String scope, List<Library.Track> source, boolean progress) {
    enter();
    if (!inLyrics || source != null) lyrics.reset(scope, source);
    inLyrics = true;
    lyrics.progress = progress;
    a.render();
  }

  void back() {
    if (inLyrics) {
      if (lyrics.progress) {
        lyrics.progress = false;
        a.render();
        return;
      }
      if (!lyrics.query.isEmpty()) { lyrics.query = ""; a.render(); return; }
      inLyrics = false;
    } else if (!term.isEmpty()) {
      term = "";
      toolScroll = 0;
      a.render();
      return;
    } else if (!category.isEmpty()) {
      term = category = "";
      toolScroll = 0;
      a.render();
      return;
    } else inTools = false;
    if (!active()) {
      a.now = returnPlayer && a.current() != null;
      a.fullLyrics = a.now && returnFull;
    }
    a.render();
  }

  void save(Bundle b) {
    if (!active()) return;
    b.putBoolean("toolsPage", inTools);
    b.putBoolean("lyricsPage", inLyrics);
    b.putBoolean("returnPlayer", returnPlayer);
    b.putBoolean("returnFull", returnFull);
    b.putString("toolsCategory", category);
    b.putString("toolsTerm", term);
    b.putBoolean("lyricsProgress", lyrics.progress);
    b.putString("lyricsFilter", lyrics.filter);
    b.putString("lyricsTerm", lyrics.query);
  }

  void restore(Bundle b) {
    inTools = b.getBoolean("toolsPage");
    inLyrics = b.getBoolean("lyricsPage");
    returnPlayer = b.getBoolean("returnPlayer");
    returnFull = b.getBoolean("returnFull");
    category = b.getString("toolsCategory", "");
    term = b.getString("toolsTerm", "");
    lyrics.progress = b.getBoolean("lyricsProgress");
    lyrics.filter = b.getString("lyricsFilter", "");
    lyrics.query = b.getString("lyricsTerm", "");
  }

  void render() {
    LinearLayout header = a.row();
    header.addView(a.icon("left", a.tr("뒤로"), this::back));
    TextView heading = a.text(inLyrics ? "가사 관리" : "도구 모음", 22, a.ink);
    heading.setTypeface(null, Typeface.BOLD);
    header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
    if (inLyrics) header.addView(link("settings", "가사 설정", a.lyricTools::options));
    a.root.addView(header);
    a.space(a.root, 10);
    a.body = a.column();
    a.root.addView(a.body, new LinearLayout.LayoutParams(-1, 0, 1));
    if (inLyrics) lyrics.render(a.body);
    else new ToolDirectory(a.studio).render(a.body);
    a.space(a.root, 8);
    a.buildMini();
    a.updatePlayback();
  }

  RippleDrawable ripple(int radius) {
    return new RippleDrawable(ColorStateList.valueOf(0x287788aa), null, a.shape(Color.WHITE, radius));
  }

  TextView link(String icon, String title, Runnable run) {
    TextView v = a.shortcut(title, run);
    v.setTextColor(a.ink);
    v.setPadding(a.dp(7), 0, a.dp(7), 0);
    v.setCompoundDrawablePadding(a.dp(5));
    v.setCompoundDrawablesRelativeWithIntrinsicBounds(new PlayerGlyph(icon, a.accent, a.dp(19)), null, null, null);
    PlayerGlyph.centerStartIcon(v);
    v.setBackground(ripple(14));
    return v;
  }

  LinearLayout card() {
    LinearLayout box = a.column();
    box.setBackground(a.dockSurface(18));
    box.setClipToOutline(true);
    return box;
  }

  LinearLayout quickRow(LinearLayout parent) {
    LinearLayout row = a.row();
    row.setBackground(a.shape(a.darkTheme ? 0xff283142 : 0xffe9eff9, 20));
    row.setPadding(a.dp(3), a.dp(4), a.dp(3), a.dp(4));
    parent.addView(row);
    return row;
  }

  void quick(LinearLayout row, String glyph, String title, Runnable run) {
    TextView key = a.button(title.equals("A–B 구간 반복") ? "구간 반복" : title, run);
    key.setContentDescription(a.tr(title));
    key.setTextSize(12);
    key.setTextColor(a.ink);
    key.setPadding(a.dp(2), a.dp(10), a.dp(2), a.dp(10));
    key.setCompoundDrawablesRelativeWithIntrinsicBounds(null, new PlayerGlyph(glyph, a.accent, a.dp(24)), null, null);
    key.setCompoundDrawablePadding(a.dp(7));
    key.setBackground(ripple(16));
    row.addView(key, new LinearLayout.LayoutParams(0, -2, 1));
  }

  void row(LinearLayout parent, String glyph, String title, String detail, int color, Runnable run) {
    if (parent.getChildCount() > 0) {
      View line = new View(a);
      line.setBackgroundColor(a.darkTheme ? 0xff353d49 : 0xffe7ebf1);
      LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, 1);
      params.leftMargin = a.dp(60);
      parent.addView(line, params);
    }
    LinearLayout row = a.row();
    row.setPadding(a.dp(12), a.dp(11), a.dp(10), a.dp(11));
    ImageView image = new ImageView(a);
    image.setImageDrawable(new PlayerGlyph(glyph, color, a.dp(21)));
    image.setScaleType(ImageView.ScaleType.CENTER);
    image.setBackground(a.shape((color & 0xffffff) | 0x19000000, 12));
    row.addView(image, new LinearLayout.LayoutParams(a.dp(36), a.dp(36)));
    LinearLayout labels = a.column();
    labels.setPadding(a.dp(12), 0, a.dp(6), 0);
    TextView name = a.text(title, 15, a.ink);
    name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    labels.addView(name);
    if (!detail.isEmpty()) {
      a.space(labels, 3);
      labels.addView(a.text(detail, 12, a.darkTheme ? a.muted : 0xff58677c));
    }
    row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
    ImageView arrow = new ImageView(a);
    arrow.setImageDrawable(new PlayerGlyph("right", a.muted, a.dp(16)));
    row.addView(arrow);
    row.setFocusable(true);
    row.setBackground(ripple(14));
    row.setOnClickListener(v -> run.run());
    parent.addView(row);
  }

  EditText search(LinearLayout parent, String hint, String initial, Consumer<String> update) {
    LinearLayout box = a.row();
    box.setBackground(a.shape(a.card, 15));
    box.setPadding(a.dp(12), 0, 0, 0);
    ImageView icon = new ImageView(a);
    icon.setImageDrawable(new PlayerGlyph("search", a.muted, a.dp(20)));
    box.addView(icon);
    EditText field = new EditText(a);
    field.setTag("search-field");
    field.setBackground(null);
    field.setPadding(a.dp(9), 0, 0, 0);
    field.setTextColor(a.ink);
    field.setHintTextColor(a.muted);
    field.setTextSize(14);
    field.setSingleLine();
    field.setHint(a.tr(hint));
    field.setText(initial);
    field.setSelection(initial.length());
    field.setMinHeight(a.dp(48));
    KeyboardDismiss.done(field);
    box.addView(field, new LinearLayout.LayoutParams(0, -2, 1));
    TextView clear = a.icon("close", a.tr("검색어 지우기"), () -> field.setText(""));
    clear.setVisibility(initial.isEmpty() ? View.GONE : View.VISIBLE);
    box.addView(clear);
    field.addTextChangedListener(new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      public void onTextChanged(CharSequence s, int start, int before, int count) {
        clear.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
        update.accept(s.toString());
      }
      public void afterTextChanged(Editable s) {}
    });
    parent.addView(box);
    return field;
  }
}
