package com.coolplayer.android;

import android.view.*;
import android.widget.*;

/** The undo bar for a change made inside a sheet, which would otherwise cover the one underneath. */
final class SheetUndo {
  private static final String TAG = "sheet-undo";
  private static final long STAY = 7000;

  static void show(MainActivity a, SheetDialog sheet, String message, Runnable undo) {
    if (a.destroyed) return;
    if (sheet == null || !sheet.isShowing() || sheet.getWindow() == null) {
      a.undo.show(message, undo);
      return;
    }
    View decor = sheet.getWindow().getDecorView();
    drop(decor.findViewWithTag(TAG));
    LinearLayout row = a.row();
    row.setTag(TAG);
    row.setPadding(a.dp(18), a.dp(4), a.dp(8), a.dp(4));
    row.setBackground(a.shape(a.darkTheme ? 0xff3a3f4a : 0xff2a303b, 26));
    row.setElevation(a.dp(8));
    TextView words = a.text(message, 14, 0xfff4f6fa);
    words.setMaxLines(2);
    words.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    TextView key = a.button("실행 취소", () -> {
      drop(row);
      undo.run();
    });
    key.setTextColor(0xffbdd0ff);
    key.setBackground(a.pages.ripple(22));
    row.addView(key);
    FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
    at.setMargins(a.dp(16), 0, a.dp(16), a.dp(20));
    sheet.addContentView(row, at);
    android.view.accessibility.AccessibilityManager reader =
        a.getSystemService(android.view.accessibility.AccessibilityManager.class);
    long stay = android.os.Build.VERSION.SDK_INT >= 29 && reader != null
        ? reader.getRecommendedTimeoutMillis((int) STAY,
            android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS) : STAY;
    a.handler.postDelayed(() -> drop(row), stay);
  }

  static boolean visible(SheetDialog sheet) {
    return sheet.getWindow() != null && sheet.getWindow().getDecorView().findViewWithTag(TAG) != null;
  }

  private static void drop(View v) {
    if (v != null && v.getParent() != null) ((ViewGroup) v.getParent()).removeView(v);
  }
}
