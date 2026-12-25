package com.coolplayer.android;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.graphics.drawable.Drawable;

/** The line of a seek bar without a knob: thin at rest, fuller while a finger moves it. */
final class SlimBar extends Drawable {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF line = new RectF();
  private final Path edge = new Path();
  private final int track, fill;
  private final float thin, full;
  private float swell;
  private ValueAnimator change;

  SlimBar(float thin, float full, int track, int fill) {
    this.thin = thin;
    this.full = full;
    this.track = track;
    this.fill = fill;
  }

  void press(boolean on) {
    if (change != null) change.cancel();
    if (!ValueAnimator.areAnimatorsEnabled()) {
      swell = on ? 1 : 0;
      invalidateSelf();
      return;
    }
    change = ValueAnimator.ofFloat(swell, on ? 1 : 0);
    change.setDuration(on ? 160 : 260);
    change.setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f));
    change.addUpdateListener(a -> {
      swell = (float) a.getAnimatedValue();
      invalidateSelf();
    });
    change.start();
  }

  @Override protected boolean onLevelChange(int level) {
    invalidateSelf();
    return true;
  }

  @Override public void draw(Canvas canvas) {
    Rect b = getBounds();
    float height = thin + (full - thin) * swell, middle = b.exactCenterY();
    line.set(b.left, middle - height / 2, b.right, middle + height / 2);
    paint.setColor(track);
    canvas.drawRoundRect(line, height / 2, height / 2, paint);
    edge.rewind();
    edge.addRoundRect(line, height / 2, height / 2, Path.Direction.CW);
    canvas.save();
    canvas.clipPath(edge);
    paint.setColor(fill);
    paint.setAlpha(Math.round(Color.alpha(fill) * (.86f + .14f * swell)));
    canvas.drawRect(b.left, line.top, b.left + b.width() * getLevel() / 10000f, line.bottom, paint);
    canvas.restore();
  }

  @Override public void setAlpha(int alpha) {}

  @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }

  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
