package com.coolplayer.android;

import android.content.SharedPreferences;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;

/** How the app looks, with the result in view while it is being chosen. */
final class Appearance {
  private static final String[] MODES = {"system", "light", "dark"}, NAMES = {"기기 설정", "라이트", "다크"};
  private static final String[] COLORS = {"", "#149B81", "#9969DD", "#DC6852", "#BB862C", "#3F7BD9", "#D0588E"};
  private static final String[] COLOR_NAMES = {"기본", "민트", "바이올렛", "코랄", "골드", "블루", "핑크"};

  private static SharedPreferences prefs(MainActivity a) { return a.getSharedPreferences("settings", 0); }

  private static int chosen(MainActivity a) {
    return Math.max(0, Arrays.asList(MODES).indexOf(prefs(a).getString("theme", "system")));
  }

  static String mode(MainActivity a) { return NAMES[chosen(a)]; }

  /** The lines around the one being sung, at the size they will have. */
  static void lyricSize(MainActivity a) {
    Library.Track t = a.current();
    List<String> words = new ArrayList<>();
    int at = 0;
    if (t != null) {
      List<Lyrics.Line> lines = Lyrics.parse(t.lyrics);
      int now = a.player == null ? 0 : Math.max(0, Lyrics.active(lines, a.player.getCurrentPosition()));
      for (int i = now; i < lines.size() && words.size() < 3; i++) {
        String line = lines.get(i).text.split("\n", 2)[0].trim();
        if (!line.isEmpty()) words.add(line);
      }
    }
    if (words.size() < 3) {
      words = Arrays.asList(a.tr("지금 부르는 가사는 이렇게 보입니다"), a.tr("다음 가사는 조금 흐리게 보입니다"), a.tr("가사를 누르면 그곳부터 들립니다"));
    }
    Panel panel = new Panel(a, "가사 글자 크기");
    LinearLayout stage = a.column();
    stage.setBackground(a.shape(a.bg, 18));
    stage.setPadding(a.dp(20), a.dp(10), a.dp(20), a.dp(10));
    stage.setMinimumHeight(a.dp(230));
    stage.setGravity(Gravity.CENTER_VERTICAL);
    TextView[] rows = new TextView[3];
    for (int i = 0; i < 3; i++) {
      rows[i] = a.text(words.get(i), a.lyricFontSize(), i == at ? a.accent : a.muted);
      rows[i].setTypeface(null, Typeface.BOLD);
      rows[i].setAlpha(i == at ? 1 : .72f);
      rows[i].setPadding(0, a.dp(12), 0, a.dp(12));
      stage.addView(rows[i]);
    }
    panel.view(stage);
    Panel.Dial dial = panel.slider("글자 크기", a.lyricFontSize(), 14, 44, String::valueOf, size -> {
      prefs(a).edit().putInt("lyricFontSize", size).apply();
      for (TextView row : rows) row.setTextSize(size);
    });
    Panel.Flow keys = new Panel.Flow(a);
    String[] names = {"작게", "보통", "큰 글자", "아주 큰 글자"};
    int[] sizes = {18, 24, 30, 38};
    for (int i = 0; i < sizes.length; i++) {
      int size = sizes[i];
      keys.addView(a.button(names[i], () -> dial.bar.setProgress(size - dial.min)));
    }
    panel.view(keys);
    panel.onClose(a::render).show();
  }

  static void look(Studio s) {
    MainActivity a = s.a;
    Panel panel = new Panel(a, "화면 꾸미기");
    LinearLayout stage = a.column();
    panel.view(stage);
    Runnable draw = () -> {
      a.colors();
      stage.removeAllViews();
      stage.addView(sample(a), new LinearLayout.LayoutParams(-1, -2));
    };
    Runnable again = () -> {
      panel.dismiss();
      a.colors();
      a.render();
      look(s);
    };
    draw.run();
    panel.choice("화면 모드", NAMES, chosen(a), i -> {
      prefs(a).edit().putString("theme", MODES[i]).apply();
      again.run();
    });
    if (a.darkTheme) panel.toggle("완전히 검은 배경", s.on("black"), on -> {
      s.put("black", on ? "1" : "");
      draw.run();
    });
    panel.section("강조색");
    Panel.Flow swatches = new Panel.Flow(a);
    Runnable[] paint = {null};
    paint[0] = () -> {
      swatches.removeAllViews();
      String now = s.get("accent");
      List<String> colors = new ArrayList<>(Arrays.asList(COLORS));
      if (!now.isEmpty() && !colors.contains(now.toUpperCase(Locale.ROOT))) colors.add(now);
      for (int i = 0; i < colors.size(); i++) {
        String color = colors.get(i);
        boolean on = color.equalsIgnoreCase(now);
        View dot = swatch(a, color.isEmpty() ? standard(a) : Color.parseColor(color), on);
        dot.setContentDescription(a.tr(i < COLOR_NAMES.length ? COLOR_NAMES[i] : "직접 고른 색"));
        dot.setSelected(on);
        dot.setOnClickListener(v -> {
          s.put("accent", color);
          draw.run();
          paint[0].run();
        });
        swatches.addView(dot);
      }
    };
    paint[0].run();
    panel.view(swatches);
    int start = a.accent;
    float[] hsv = new float[3];
    Color.colorToHSV(start, hsv);
    panel.slider("다른 색 고르기", Math.round(hsv[0]), 0, 359, v -> "", hue -> {
      s.put("accent", String.format(Locale.ROOT, "#%06X",
          0xffffff & Color.HSVToColor(new float[] {hue, a.darkTheme ? .42f : .68f, a.darkTheme ? .92f : .68f})));
      draw.run();
      paint[0].run();
    });
    panel.section("재생 화면");
    panel.toggle("표지 색상으로 배경 꾸미기", !s.on("plain"), on -> { s.put("plain", on ? "" : "1"); draw.run(); });
    panel.toggle("원형 앨범 표지", s.on("disc"), on -> { s.put("disc", on ? "1" : ""); draw.run(); });
    panel.also("처음 상태로", () -> {
      for (String k : Studio.parts("plain|disc|accent|black")) s.put(k, "");
      prefs(a).edit().putString("theme", "system").apply();
      again.run();
    });
    panel.onClose(() -> { a.colors(); a.render(); }).show();
  }

  private static int standard(MainActivity a) { return Color.parseColor(a.darkTheme ? "#BDCAE9" : "#526FA7"); }

  private static View swatch(MainActivity a, int color, boolean on) {
    FrameLayout dot = new FrameLayout(a);
    dot.setMinimumWidth(a.dp(48));
    dot.setMinimumHeight(a.dp(48));
    View fill = new View(a);
    GradientDrawable circle = a.shape(color, 20);
    fill.setBackground(circle);
    dot.addView(fill, new FrameLayout.LayoutParams(a.dp(36), a.dp(36), Gravity.CENTER));
    if (on) {
      GradientDrawable ring = a.shape(Color.TRANSPARENT, 24);
      ring.setStroke(a.dp(2), color);
      dot.setBackground(ring);
    }
    dot.setClickable(true);
    dot.setFocusable(true);
    return dot;
  }

  /** A small player drawn with the colours in use. */
  private static View sample(MainActivity a) {
    Library.Track t = a.current() != null ? a.current() : a.library.tracks.isEmpty() ? null : a.library.tracks.get(0);
    LinearLayout row = a.row();
    row.setPadding(a.dp(16), a.dp(16), a.dp(16), a.dp(16));
    GradientDrawable plain = a.shape(a.bg, 20);
    plain.setStroke(a.dp(1), a.card);
    row.setBackground(plain);
    ImageView cover = new ImageView(a);
    cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
    cover.setBackground(a.shape(a.card, a.studio.on("disc") ? 42 : 9));
    cover.setClipToOutline(true);
    a.artwork(cover, t);
    row.addView(cover, new LinearLayout.LayoutParams(a.dp(84), a.dp(84)));
    LinearLayout words = a.column();
    words.setPadding(a.dp(14), 0, a.dp(8), 0);
    boolean art = !a.studio.on("plain");
    TextView title = a.text(t == null ? "곡 제목" : t.title, 16, art ? Color.WHITE : a.ink);
    title.setTypeface(null, Typeface.BOLD);
    title.setSingleLine();
    title.setEllipsize(TextUtils.TruncateAt.END);
    words.addView(title);
    TextView artist = a.text(t == null ? "가수" : t.artist, 13, art ? 0xA6FFFFFF : a.muted);
    artist.setSingleLine();
    artist.setEllipsize(TextUtils.TruncateAt.END);
    artist.setPadding(0, a.dp(3), 0, a.dp(10));
    words.addView(artist);
    ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    bar.setMax(100);
    bar.setProgress(40);
    bar.setProgressTintList(android.content.res.ColorStateList.valueOf(art ? Color.WHITE : a.accent));
    if (art) bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x66FFFFFF));
    words.addView(bar, new LinearLayout.LayoutParams(-1, a.dp(6)));
    row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    ImageView play = new ImageView(a);
    play.setScaleType(ImageView.ScaleType.CENTER);
    play.setImageDrawable(new PlayerGlyph("play", art ? Color.WHITE : a.ink, a.dp(30)));
    row.addView(play, new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));
    row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    if (art) {
      ArtworkBackdrop back = new ArtworkBackdrop(a.bg, null);
      back.album("", null);
      row.setBackground(back);
      row.setClipToOutline(true);
      row.setOutlineProvider(new ViewOutlineProvider() {
        @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), a.dp(20)); }
      });
      if (t != null && !t.art.isEmpty()) {
        String picture = t.art;
        a.covers.request(picture, 128, bitmap -> {
          if (bitmap != null && !a.destroyed) back.album(picture, bitmap);
        });
      }
    }
    return row;
  }
}
