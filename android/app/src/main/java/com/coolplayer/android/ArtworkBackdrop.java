package com.coolplayer.android;

import android.animation.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;

/**
 * The colours of a cover spread over the whole player. A tiny, softened copy of the picture is drawn large in two
 * layers that turn slowly against each other, so the screen is never blurred itself and a frame costs two quads.
 */
final class ArtworkBackdrop extends Drawable {
  private static final int SIDE = 48;
  private static Shader grain;
  private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
  private final Matrix place = new Matrix();
  private final Runnable frame = this::invalidateSelf;
  private final int base;
  private Bitmap field, leaving;
  /** Null while only a small stand-in is shown. */
  private String shown;
  private float arrived = 1, clock;
  private long last;
  private boolean moving;
  private ValueAnimator blend;
  private int opacity = 255;
  private Shader seat;
  private int seatHeight;
  /** False leaves the plain colour of the theme. */
  boolean artworkEnabled = true;

  /** @param previous the backdrop this one replaces, whose colours stay until the next cover is read */
  ArtworkBackdrop(int base, ArtworkBackdrop previous) {
    this.base = base;
    if (previous != null) {
      field = previous.field;
      shown = previous.shown;
      clock = previous.clock;
    }
  }

  /** The colours drift only while music plays. */
  void play(boolean on) {
    on &= ValueAnimator.areAnimatorsEnabled();
    if (moving == on) return;
    moving = on;
    last = SystemClock.uptimeMillis();
    invalidateSelf();
  }

  /** Starts out in the colours of a small picture that is already at hand. */
  void seed(Bitmap cover) {
    if (field == null) field = field(cover);
  }

  /** @param key names the cover, so that drawing the same song again changes nothing */
  void album(String key, Bitmap cover) {
    if (key.equals(shown) && field != null) return;
    shown = key;
    Bitmap next = field(cover);
    if (blend != null) blend.cancel();
    if (field == null || !ValueAnimator.areAnimatorsEnabled()) {
      field = next;
      leaving = null;
      arrived = 1;
      invalidateSelf();
      return;
    }
    leaving = field;
    field = next;
    arrived = 0;
    blend = ValueAnimator.ofFloat(0, 1);
    blend.setDuration(900);
    blend.addUpdateListener(a -> {
      arrived = (float) a.getAnimatedValue();
      invalidateSelf();
    });
    blend.addListener(new AnimatorListenerAdapter() {
      @Override public void onAnimationEnd(Animator animation) {
        arrived = 1;
        leaving = null;
        invalidateSelf();
      }
    });
    blend.start();
  }

  void stop() {
    if (blend != null) blend.cancel();
    moving = false;
  }

  /** The picture as a field of colour: richer, never bright enough to drown white text, and without detail. */
  static Bitmap field(Bitmap cover) {
    int[] px = new int[SIDE * SIDE];
    if (cover == null) {
      // No picture: a calm blue that is the app's own.
      int[] corners = {0xff5e79b4, 0xff2c3a5c, 0xff1c2233, 0xff46578a};
      for (int y = 0; y < SIDE; y++) for (int x = 0; x < SIDE; x++) px[y * SIDE + x] = corners[(y * 2 / SIDE) * 2 + x * 2 / SIDE];
    } else {
      Bitmap small = Bitmap.createScaledBitmap(cover, SIDE * 2, SIDE * 2, true);
      Bitmap tiny = Bitmap.createScaledBitmap(small, SIDE, SIDE, true);
      if (tiny.getConfig() != Bitmap.Config.ARGB_8888) tiny = tiny.copy(Bitmap.Config.ARGB_8888, false);
      tiny.getPixels(px, 0, SIDE, 0, 0, SIDE, SIDE);
    }
    float[] hsv = new float[3];
    for (int i = 0; i < px.length; i++) {
      Color.colorToHSV(px[i], hsv);
      // Nearly black pixels have a hue only by accident.
      float sure = Math.max(0, Math.min(1, (hsv[2] - .06f) / .2f));
      hsv[1] = Math.min(.86f, hsv[1] * 1.5f) * sure;
      hsv[2] = .15f + .37f * hsv[2];
      px[i] = Color.HSVToColor(hsv);
    }
    int[] other = new int[px.length];
    for (int pass = 0; pass < 2; pass++) {
      soften(px, other, 1, SIDE);
      soften(other, px, SIDE, 1);
    }
    return Bitmap.createBitmap(px, SIDE, SIDE, Bitmap.Config.ARGB_8888);
  }

  /** One pass of a box blur along rows (step 1) or columns (step SIDE). */
  private static void soften(int[] from, int[] to, int step, int line) {
    final int reach = 3;
    for (int row = 0; row < SIDE; row++) for (int i = 0; i < SIDE; i++) {
      int r = 0, g = 0, b = 0;
      for (int k = -reach; k <= reach; k++) {
        int c = from[row * line + Math.max(0, Math.min(SIDE - 1, i + k)) * step];
        r += c >> 16 & 255;
        g += c >> 8 & 255;
        b += c & 255;
      }
      int n = reach * 2 + 1;
      to[row * line + i * step] = 0xff000000 | r / n << 16 | g / n << 8 | b / n;
    }
  }

  /** Fine noise hides the steps that a dark gradient shows on a screen. */
  private static Shader grain() {
    if (grain == null) {
      int side = 128;
      int[] px = new int[side * side];
      java.util.Random random = new java.util.Random(7);
      for (int i = 0; i < px.length; i++) px[i] = random.nextInt(11) << 24 | (random.nextBoolean() ? 0xffffff : 0);
      grain = new BitmapShader(Bitmap.createBitmap(px, side, side, Bitmap.Config.ARGB_8888), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
    }
    return grain;
  }

  private void layers(Canvas canvas, Rect b, Bitmap picture, int alpha) {
    float reach = (float) Math.hypot(b.width(), b.height());
    for (int i = 0; i < 2; i++) {
      float size = reach * (i == 0 ? 1.12f : 1.75f) / SIDE;
      place.reset();
      place.postTranslate(-SIDE / 2f, -SIDE / 2f);
      place.postScale(size, size);
      place.postRotate(i == 0 ? clock * 3.4f : 150 - clock * 2.2f);
      place.postTranslate(b.exactCenterX() + (i == 0 ? 0 : (float) Math.sin(clock * .11f) * b.width() * .14f),
          b.exactCenterY() + (i == 0 ? 0 : (float) Math.cos(clock * .09f) * b.height() * .1f));
      paint.setAlpha((i == 0 ? alpha : alpha * 105 / 255) * opacity / 255);
      canvas.drawBitmap(picture, place, paint);
    }
  }

  @Override public void draw(Canvas canvas) {
    Rect b = getBounds();
    if (b.width() <= 0 || b.height() <= 0) return;
    paint.setShader(null);
    paint.setColor(base);
    paint.setAlpha(opacity);
    canvas.drawRect(b, paint);
    if (!artworkEnabled || field == null) return;
    long now = SystemClock.uptimeMillis();
    if (moving) {
      clock += Math.min(100, now - last) / 1000f;
      scheduleSelf(frame, now + 33);
    }
    last = now;
    if (leaving != null && arrived < 1) layers(canvas, b, leaving, 255);
    layers(canvas, b, field, Math.round(255 * arrived));
    // The lower half, where the controls are, sits a little deeper.
    if (seat == null || seatHeight != b.height()) {
      seatHeight = b.height();
      seat = new LinearGradient(0, b.top, 0, b.bottom, 0x12000000, 0x57000000, Shader.TileMode.CLAMP);
    }
    paint.setAlpha(opacity);
    paint.setShader(seat);
    canvas.drawRect(b, paint);
    paint.setShader(grain());
    canvas.drawRect(b, paint);
    paint.setShader(null);
  }

  @Override public void setAlpha(int a) {
    opacity = a;
    invalidateSelf();
  }

  @Override public void setColorFilter(ColorFilter f) { paint.setColorFilter(f); }

  @Override public int getOpacity() { return PixelFormat.OPAQUE; }
}
