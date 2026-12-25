package com.coolplayer.android;

import android.graphics.*;
import android.view.*;
import android.widget.*;

/** A song row that answers a sideways pull: right plays it next, left puts it at the end of the queue. */
final class SwipeRow extends FrameLayout {
  private final MainActivity a;
  private final View row;
  private final Runnable next, last;
  private float downX, downY;
  private boolean pulling, armed;
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

  SwipeRow(MainActivity a, View row, Runnable next, Runnable last) {
    super(a);
    this.a = a;
    this.row = row;
    this.next = next;
    this.last = last;
    addView(row, new LayoutParams(-1, -2));
    setWillNotDraw(false);
  }

  @Override public boolean onInterceptTouchEvent(MotionEvent e) {
    if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
      downX = e.getX();
      downY = e.getY();
      pulling = armed = false;
    } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE && !pulling) {
      float x = e.getX() - downX, y = e.getY() - downY;
      if (Math.abs(x) > a.dp(14) && Math.abs(x) > 2 * Math.abs(y)) {
        pulling = true;
        downX = e.getX();
        getParent().requestDisallowInterceptTouchEvent(true);
        return true;
      }
    }
    return false;
  }

  @Override public boolean onTouchEvent(MotionEvent e) {
    if (!pulling) return false;
    int limit = a.dp(76);
    if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
      float x = e.getX() - downX;
      float past = Math.max(0, Math.abs(x) - limit);
      x = Math.signum(x) * (Math.min(Math.abs(x), limit) + past * .3f);
      row.setTranslationX(x);
      if (armed != Math.abs(x) >= limit) {
        armed = !armed;
        if (armed) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
      }
      invalidate();
    } else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
      boolean run = armed && e.getActionMasked() == MotionEvent.ACTION_UP, right = row.getTranslationX() > 0;
      pulling = armed = false;
      row.animate().translationX(0).setDuration(220).setUpdateListener(v -> invalidate());
      if (run) (right ? next : last).run();
    }
    return true;
  }

  @Override protected void onDraw(Canvas canvas) {
    float x = row.getTranslationX();
    if (x == 0) return;
    paint.setColor(armed ? a.accent : a.card);
    float left = x > 0 ? 0 : getWidth() + x, right = x > 0 ? x : getWidth();
    canvas.drawRoundRect(left, a.dp(3), right, getHeight() - a.dp(3), a.dp(16), a.dp(16), paint);
    PlayerGlyph glyph = new PlayerGlyph(x > 0 ? "next" : "queue", armed ? a.bg : a.muted, a.dp(22));
    int size = a.dp(22), cx = (int) (x > 0 ? Math.min(a.dp(38), x / 2) : getWidth() - Math.min(a.dp(38), -x / 2));
    glyph.setBounds(cx - size / 2, (getHeight() - size) / 2, cx + size / 2, (getHeight() + size) / 2);
    glyph.draw(canvas);
  }
}
