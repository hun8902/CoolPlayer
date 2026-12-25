package com.coolplayer.android;

import android.view.*;
import android.widget.*;

/** A saved item in a sheet: tap to use it, small keys beside it to change or remove it. */
final class SheetRow {
  final MainActivity a;
  final LinearLayout view;

  SheetRow(MainActivity a, String glyph, String title, String detail, Runnable run) {
    this.a = a;
    view = a.row();
    view.setPadding(0, 0, 0, a.dp(8));
    LinearLayout card = a.pages.card();
    a.pages.row(card, glyph, title, detail, a.accent, run);
    view.addView(card, new LinearLayout.LayoutParams(0, -2, 1));
  }

  /** The smaller line under the title. */
  TextView detail() {
    ViewGroup line = (ViewGroup) ((ViewGroup) view.getChildAt(0)).getChildAt(0);
    ViewGroup words = (ViewGroup) line.getChildAt(1);
    return (TextView) words.getChildAt(words.getChildCount() - 1);
  }

  SheetRow key(String glyph, String description, Runnable run) {
    view.addView(a.icon(glyph, description, run));
    return this;
  }

  /** Four keys that move a time by half a second or a tenth. */
  static View nudge(MainActivity a, String what, java.util.function.LongConsumer moved) {
    Panel.Flow keys = new Panel.Flow(a);
    // Earlier stays on the left in every language, like the time line itself.
    keys.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
    for (int step : new int[] {-500, -100, 100, 500}) {
      String size = (step < 0 ? "−" : "+") + (Math.abs(step) == 500 ? "0.5" : "0.1");
      TextView key = a.button(String.format(a.tr("%s초"), size), () -> moved.accept(step));
      key.setPadding(a.dp(14), a.dp(8), a.dp(14), a.dp(8));
      key.setMinWidth(a.dp(64));
      key.setContentDescription(a.tr(what) + " " + String.format(
          a.tr(step < 0 ? "%s초 앞으로" : "%s초 뒤로"), size.substring(1)));
      keys.addView(key);
    }
    return keys;
  }
}
