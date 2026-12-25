package com.coolplayer.android;

import android.graphics.*;
import android.os.Bundle;
import android.view.*;
import android.view.accessibility.*;
import android.widget.*;

/** Upright sliders side by side, low sounds on the left, that scroll sideways when there are many. */
final class BandBoard extends HorizontalScrollView {
  interface Change { void set(int band, int value); }

  private final MainActivity a;
  private final Change changed;
  final Bar[] bars;

  BandBoard(MainActivity a, int[] hz, int[] values, Change changed) {
    super(a);
    this.a = a;
    this.changed = changed;
    setTag("no-player-dismiss");
    setHorizontalScrollBarEnabled(false);
    setHorizontalFadingEdgeEnabled(true);
    setFadingEdgeLength(a.dp(24));
    setFillViewport(true);
    setBackground(a.dockSurface(18));
    setPadding(a.dp(4), a.dp(6), a.dp(4), a.dp(4));
    // Low to high runs left to right in every language, as on any equalizer.
    setLayoutDirection(LAYOUT_DIRECTION_LTR);
    LinearLayout row = a.row();
    bars = new Bar[hz.length];
    for (int i = 0; i < hz.length; i++) {
      bars[i] = new Bar(i, hz[i], values[i]);
      row.addView(bars[i], new LinearLayout.LayoutParams(a.dp(48), a.dp(232), 1));
    }
    addView(row, new LayoutParams(-2, -2));
  }

  void set(int[] values) {
    for (int i = 0; i < bars.length; i++) bars[i].show(values[i]);
  }

  static String name(int hz) {
    if (hz < 1000) return String.valueOf(hz);
    return hz % 1000 == 0 ? hz / 1000 + "k"
        : String.format(java.util.Locale.ROOT, "%.4g", hz / 1000.).replaceAll("0+$", "") + "k";
  }

  static String gain(int value) {
    return value > 0 ? "+" + value : value < 0 ? "−" + -value : "0";
  }

  final class Bar extends View {
    static final int MOST = 12;
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int band, hz, slop = ViewConfiguration.get(a).getScaledTouchSlop();
    int value;
    private float downX, downY;
    private int from;
    private boolean dragging, left;

    Bar(int band, int hz, int value) {
      super(a);
      this.band = band;
      this.hz = hz;
      this.value = value;
      setFocusable(true);
      setClickable(true);
      setBackground(a.pages.ripple(14));
      describe();
    }

    private void describe() {
      setContentDescription(name(hz) + "Hz");
      if (android.os.Build.VERSION.SDK_INT >= 30) setStateDescription(gain(value));
    }

    void show(int next) {
      if (next == value) return;
      value = next;
      describe();
      invalidate();
    }

    private boolean move(int next) {
      next = Math.max(-MOST, Math.min(MOST, next));
      if (next == value) return false;
      show(next);
      performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
      changed.set(band, next);
      return true;
    }

    private float top() { return a.dp(30); }

    private float bottom() { return getHeight() - a.dp(32); }

    private float at(int v) { return bottom() - (bottom() - top()) * (v + MOST) / (2f * MOST); }

    @Override protected void onDraw(Canvas c) {
      float x = getWidth() / 2f, y = at(value), zero = at(0);
      brush.setStyle(Paint.Style.FILL);
      brush.setColor(a.darkTheme ? 0xff454c59 : 0xffd3dae5);
      c.drawRoundRect(x - a.dp(2), top(), x + a.dp(2), bottom(), a.dp(2), a.dp(2), brush);
      c.drawRect(x - a.dp(8), zero - a.dp(1), x + a.dp(8), zero, brush);
      brush.setColor(a.accent);
      c.drawRoundRect(x - a.dp(2), Math.min(y, zero), x + a.dp(2), Math.max(y, zero), a.dp(2), a.dp(2), brush);
      c.drawCircle(x, y, a.dp(dragging ? 11 : 9), brush);
      brush.setTextAlign(Paint.Align.CENTER);
      brush.setTextSize(12 * getResources().getDisplayMetrics().density
          * Math.min(1.3f, getResources().getConfiguration().fontScale));
      brush.setFakeBoldText(value != 0);
      brush.setColor(value == 0 ? a.muted : a.accent);
      c.drawText(gain(value), x, a.dp(18), brush);
      brush.setFakeBoldText(false);
      brush.setColor(a.muted);
      c.drawText(name(hz), x, getHeight() - a.dp(10), brush);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
      switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          downX = e.getX();
          downY = e.getY();
          from = value;
          dragging = left = false;
          // The sheet scrolls and closes with the same upward and downward movement.
          getParent().requestDisallowInterceptTouchEvent(true);
          return true;
        case MotionEvent.ACTION_MOVE:
          float dx = Math.abs(e.getX() - downX), dy = Math.abs(e.getY() - downY);
          if (!dragging && !left) {
            if (dy > slop && dy >= dx) dragging = true;
            else if (dx > slop) {
              left = true;
              getParent().requestDisallowInterceptTouchEvent(false);
            }
          }
          if (dragging) {
            float step = (bottom() - top()) / (2f * MOST);
            move(from + Math.round((downY - e.getY()) / step));
            invalidate();
          }
          return true;
        case MotionEvent.ACTION_UP:
          if (!dragging && !left) {
            move(value + (e.getY() < at(value) ? 1 : -1));
            playSoundEffect(SoundEffectConstants.CLICK);
          }
          // fall through
        case MotionEvent.ACTION_CANCEL:
          dragging = left = false;
          getParent().requestDisallowInterceptTouchEvent(false);
          invalidate();
          return true;
      }
      return super.onTouchEvent(e);
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
      if (code == KeyEvent.KEYCODE_DPAD_UP) return move(value + 1);
      if (code == KeyEvent.KEYCODE_DPAD_DOWN) return move(value - 1);
      return super.onKeyDown(code, e);
    }

    @Override public CharSequence getAccessibilityClassName() { return SeekBar.class.getName(); }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
      super.onInitializeAccessibilityNodeInfo(info);
      info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
          AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, -MOST, MOST, value));
      if (value < MOST) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
      if (value > -MOST) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
      info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle args) {
      if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return move(value + 1);
      if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return move(value - 1);
      if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId() && args != null)
        return move(Math.round(args.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)));
      return super.performAccessibilityAction(action, args);
    }
  }
}
