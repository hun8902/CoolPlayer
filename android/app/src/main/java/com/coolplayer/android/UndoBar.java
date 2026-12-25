package com.coolplayer.android;

import android.view.*;
import android.widget.*;

/** Says what just happened and offers one answer to it, such as taking it back, for a few seconds. */
final class UndoBar {
  private static final long STAY = 7000;
  private final MainActivity a;
  private View bar;
  private SheetDialog host;
  private String message, label;
  private Runnable action;
  private long until;
  private final Runnable hide = this::hide;

  UndoBar(MainActivity a) { this.a = a; }

  void show(String message, Runnable undo) { show(message, "실행 취소", undo); }

  void show(String message, String label, Runnable action) {
    if (a.destroyed) return;
    remove();
    this.message = message;
    this.label = label;
    this.action = action;
    android.view.accessibility.AccessibilityManager reader =
        a.getSystemService(android.view.accessibility.AccessibilityManager.class);
    long stay = android.os.Build.VERSION.SDK_INT >= 29 && reader != null
        ? reader.getRecommendedTimeoutMillis((int) STAY,
            android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS) : STAY;
    until = android.os.SystemClock.uptimeMillis() + stay;
    place(SheetDialog.top(a), true);
  }

  /** An open sheet covers the screen below, so the bar belongs to whichever is in front. */
  private void place(SheetDialog sheet, boolean announce) {
    LinearLayout row = a.row();
    row.setPadding(a.dp(18), a.dp(4), a.dp(8), a.dp(4));
    row.setBackground(a.shape(a.darkTheme ? 0xff3a3f4a : 0xff2a303b, 26));
    row.setElevation(a.dp(8));
    TextView words = a.text(message, 14, 0xfff4f6fa);
    words.setMaxLines(2);
    if (announce) words.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    Runnable run = action;
    TextView key = a.button(label, () -> {
      hide();
      run.run();
    });
    key.setTextColor(0xffbdd0ff);
    key.setBackground(a.pages.ripple(22));
    row.addView(key);
    FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
    int side = a.dp(16), low = a.dp(24);
    View dock = a.frame == null ? null : a.frame.dock;
    if (sheet == null) {
      if (!a.now && dock != null && dock.isLaidOut()) {
        int[] top = new int[2], window = new int[2];
        dock.getLocationInWindow(top);
        a.screenHost.getLocationInWindow(window);
        low = Math.max(low, window[1] + a.screenHost.getHeight() - top[1] + a.dp(8));
      } else low = a.dp(110);
    }
    at.setMargins(side, 0, side, low);
    bar = row;
    host = sheet;
    if (sheet != null) sheet.addContentView(row, at);
    else a.addContentView(row, at);
    if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
      row.setAlpha(0);
      row.setTranslationY(a.dp(18));
      row.animate().alpha(1).translationY(0).setDuration(240);
    }
    a.handler.postDelayed(hide, Math.max(1500, until - android.os.SystemClock.uptimeMillis()));
  }

  /** The offer outlives the sheet it was made on. */
  void closed(SheetDialog sheet) {
    if (bar == null || host != sheet || a.destroyed || a.isFinishing()) return;
    a.handler.removeCallbacks(hide);
    drop(bar);
    place(SheetDialog.top(a), false);
  }

  boolean visible() { return bar != null; }

  private void hide() {
    a.handler.removeCallbacks(hide);
    View old = bar;
    bar = null;
    if (old == null) return;
    if (!android.animation.ValueAnimator.areAnimatorsEnabled()) { drop(old); return; }
    old.animate().alpha(0).translationY(a.dp(12)).setDuration(160).withEndAction(() -> drop(old));
  }

  private void drop(View v) {
    if (v.getParent() != null) ((ViewGroup) v.getParent()).removeView(v);
  }

  void remove() {
    a.handler.removeCallbacks(hide);
    if (bar != null) drop(bar);
    bar = null;
  }
}
