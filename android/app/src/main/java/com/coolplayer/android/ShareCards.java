package com.coolplayer.android;

import android.graphics.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.util.*;

/** Pictures made for sending on: a few lines of a song, or what was listened to. */
final class ShareCards {
  private static final int WIDTH = 1080, EDGE = 96;

  static void lyrics(MainActivity a, Track t) {
    List<String> lines = new ArrayList<>();
    List<Lyrics.Line> timed = Lyrics.parse(t.lyrics);
    int now = timed.isEmpty() || a.current() != t || a.player == null ? 0
        : Math.max(0, Lyrics.active(timed, a.player.getCurrentPosition() - a.getSharedPreferences("settings", 0).getLong("offset:" + t.id, 0)));
    int[] pick = {0, 2};
    if (timed.isEmpty()) {
      for (String line : t.lyrics.split("\\r?\\n")) if (!line.trim().isEmpty() && !LyricData.META.matcher(line.trim()).matches()) lines.add(line.trim());
    } else for (int i = 0; i < timed.size(); i++) {
      if (timed.get(i).text.trim().isEmpty()) continue;
      if (i <= now) pick[0] = lines.size();
      lines.add(timed.get(i).text.trim());
    }
    if (lines.isEmpty()) { a.toast("가사가 없습니다"); return; }
    Panel panel = new Panel(a, "가사 이미지 공유");
    ImageView view = new ImageView(a);
    view.setAdjustViewBounds(true);
    view.setBackground(a.shape(a.card, 20));
    view.setClipToOutline(true);
    LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, a.dp(300));
    panel.box.addView(view, place);
    Bitmap cover = t.art.isEmpty() ? null : CoverLoader.decode(t.art, 900);
    Bitmap[] made = {null};
    Runnable draw = () -> {
      int end = Math.min(lines.size(), pick[0] + pick[1]);
      List<String> words = lines.subList(pick[0], end);
      made[0] = card(words, t.title, t.artist, cover);
      view.setImageBitmap(made[0]);
      view.setContentDescription(String.join("\n", words));
    };
    if (lines.size() > 1) panel.slider("시작할 줄", pick[0], 0, lines.size() - 1, v -> v + 1 + " / " + lines.size(), v -> { pick[0] = v; draw.run(); });
    panel.slider("줄 수", pick[1], 1, 4, v -> String.format(a.tr("%d줄"), v), v -> { pick[1] = v; draw.run(); });
    draw.run();
    panel.show("공유", () -> {
      ShareFiles.picture(a, made[0], AudioExport.safeName(t.title));
      return null;
    });
  }

  private static TextPaint paint(int size, int color, boolean bold) {
    TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    p.setTextSize(size);
    p.setColor(color);
    p.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
    return p;
  }

  private static StaticLayout text(String words, TextPaint p, int width, int most) {
    return StaticLayout.Builder.obtain(words, 0, words.length(), p, width).setLineSpacing(0, 1.18f)
        .setMaxLines(most).setEllipsize(TextUtils.TruncateAt.END).build();
  }

  private static float draw(Canvas c, StaticLayout words, float x, float y) {
    c.save();
    c.translate(x, y);
    words.draw(c);
    c.restore();
    return y + words.getHeight();
  }

  /** The cover, enlarged and darkened until white text can be read on any of it. */
  private static void backdrop(Canvas c, Bitmap cover, int height) {
    Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    if (cover == null) {
      p.setShader(new LinearGradient(0, 0, WIDTH, height, 0xff33456e, 0xff171c2b, Shader.TileMode.CLAMP));
      c.drawRect(0, 0, WIDTH, height, p);
      return;
    }
    // Shrinking to a few points and back is a soft blur that needs no graphics hardware.
    Bitmap small = Bitmap.createScaledBitmap(cover, 12, 12, true), soft = Bitmap.createScaledBitmap(small, 96, 96, true);
    float side = Math.max(WIDTH, height);
    c.drawBitmap(soft, null, new RectF((WIDTH - side) / 2, (height - side) / 2, (WIDTH + side) / 2, (height + side) / 2), p);
    c.drawColor(0x99101420);
  }

  private static void square(Canvas c, Bitmap cover, float x, float y, float side, float radius) {
    Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    if (cover == null) {
      p.setColor(0x33ffffff);
      c.drawRoundRect(x, y, x + side, y + side, radius, radius, p);
      return;
    }
    int cut = Math.min(cover.getWidth(), cover.getHeight());
    BitmapShader fill = new BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
    Matrix m = new Matrix();
    m.setTranslate(-(cover.getWidth() - cut) / 2f, -(cover.getHeight() - cut) / 2f);
    m.postScale(side / cut, side / cut);
    m.postTranslate(x, y);
    fill.setLocalMatrix(m);
    p.setShader(fill);
    c.drawRoundRect(x, y, x + side, y + side, radius, radius, p);
  }

  static Bitmap card(List<String> words, String title, String artist, Bitmap cover) {
    int inside = WIDTH - EDGE * 2;
    int size = 68;
    StaticLayout body = text(String.join("\n", words), paint(size, Color.WHITE, true), inside, 16);
    while (body.getHeight() > 820 && size > 34) body = text(String.join("\n", words), paint(size -= 4, Color.WHITE, true), inside, 16);
    int height = 1350;
    Bitmap out = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(out);
    backdrop(c, cover, height);
    square(c, cover, EDGE, EDGE, 168, 26);
    StaticLayout name = text(title, paint(42, Color.WHITE, true), inside - 204, 2), by = text(artist, paint(34, 0xccffffff, false), inside - 204, 1);
    float top = EDGE + (168 - name.getHeight() - by.getHeight()) / 2f;
    draw(c, by, EDGE + 204, draw(c, name, EDGE + 204, top) + 4);
    draw(c, body, EDGE, EDGE + 168 + (height - EDGE * 2 - 168 - 60 - body.getHeight()) / 2f);
    c.drawText("Cool Player", EDGE, height - EDGE, paint(30, 0xaaffffff, false));
    return out;
  }

  /** @param lists a heading followed by its lines, for each block */
  static Bitmap recap(MainActivity a, String period, String total, String detail, List<List<String>> lists, List<Track> covers) {
    int height = 1920, inside = WIDTH - EDGE * 2;
    Bitmap out = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(out);
    List<Bitmap> art = new ArrayList<>();
    for (Track t : covers) if (art.size() < 3 && !t.art.isEmpty()) {
      Bitmap one = CoverLoader.decode(t.art, 600);
      if (one != null) art.add(one);
    }
    backdrop(c, art.isEmpty() ? null : art.get(0), height);
    float y = draw(c, text(String.format(a.tr("%s · 내가 들은 음악"), period), paint(40, 0xddffffff, false), inside, 2), EDGE, EDGE) + 18;
    y = draw(c, text(total, paint(104, Color.WHITE, true), inside, 2), EDGE, y);
    y = draw(c, text(detail, paint(36, 0xccffffff, false), inside, 2), EDGE, y + 6) + 44;
    if (!art.isEmpty()) {
      float gap = 24, side = (inside - gap * 2) / 3;
      for (int i = 0; i < art.size(); i++) square(c, art.get(i), EDGE + i * (side + gap), y, side, 28);
      y += side + 48;
    }
    for (List<String> list : lists) {
      if (list.size() < 2) continue;
      StaticLayout head = text(list.get(0), paint(36, 0xccffffff, false), inside, 1);
      if (y + head.getHeight() + 70 > height - EDGE - 50) break;
      y = draw(c, head, EDGE, y) + 10;
      for (int i = 1; i < list.size(); i++) {
        StaticLayout row = text(list.get(i), paint(44, Color.WHITE, true), inside, 1);
        if (y + row.getHeight() > height - EDGE - 50) break;
        y = draw(c, row, EDGE, y) + 6;
      }
      y += 36;
    }
    c.drawText("Cool Player", EDGE, height - EDGE + 10, paint(30, 0xaaffffff, false));
    return out;
  }
}
