package com.coolplayer.android;

import android.view.*;
import android.widget.*;

/** Library screen layout: the page runs to every edge while the player and the tabs float above it. */
final class LibraryFrame extends FrameLayout {
  private static final int RAIL = 76, GAP = 20;
  final GlassScene scene;
  final LinearLayout dock;
  private final MainActivity a;
  private GlassTabBar rail;

  LibraryFrame(MainActivity a, LinearLayout page) {
    super(a);
    this.a = a;
    setClipChildren(false);
    scene = new GlassScene(a, a.bg);
    addView(scene, new LayoutParams(-1, -1));
    scene.show(page, new LayoutParams(-1, -1));
    dock = a.column();
    dock.setClipChildren(false);
    dock.setClipToPadding(false);
    addView(dock, new LayoutParams(-1, -2, Gravity.BOTTOM));
    dock.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
      int space = getHeight() - t + a.dp(8);
      if (space == a.dockSpace) return;
      a.dockSpace = space;
      post(() -> reserve(a.dockSpace));
    });
  }

  void tabs(GlassTabBar bar) {
    if (bar.rail) {
      rail = bar;
      addView(bar, new LayoutParams(a.dp(RAIL), -2, Gravity.TOP | Gravity.LEFT));
    } else {
      a.space(dock, 8);
      dock.addView(bar);
    }
  }

  /** Safe area and screen margin; everything but the page itself stays inside them. */
  void inset(int left, int right, int bottom) {
    LinearLayout.LayoutParams own = (LinearLayout.LayoutParams) getLayoutParams();
    own.leftMargin = -left;
    own.rightMargin = -right;
    setLayoutParams(own);
    boolean mirrored = getResources().getConfiguration().getLayoutDirection() == LAYOUT_DIRECTION_RTL;
    int beside = rail == null ? 0 : a.dp(RAIL + GAP);
    int from = left + (mirrored ? 0 : beside), to = right + (mirrored ? beside : 0);
    margins(scene.page, from, to, 0);
    margins(dock, from, to, bottom);
    if (rail == null) return;
    ((LayoutParams) rail.getLayoutParams()).gravity = Gravity.TOP | (mirrored ? Gravity.RIGHT : Gravity.LEFT);
    margins(rail, left, right, bottom);
  }

  private static void margins(View view, int left, int right, int bottom) {
    LayoutParams params = (LayoutParams) view.getLayoutParams();
    params.setMargins(left, 0, right, bottom);
    view.setLayoutParams(params);
  }

  /** Lets the last row scroll clear of the dock while earlier rows still pass underneath it. */
  void reserve(int space) {
    scene.veil(space);
    if (!(scene.page instanceof LinearLayout)) return;
    LinearLayout page = (LinearLayout) scene.page;
    for (int i = 0; i < page.getChildCount(); i++) {
      View part = page.getChildAt(i);
      if (part instanceof SongStack) {
        ((SongStack) part).reserve(space);
        continue;
      }
      if (((LinearLayout.LayoutParams) part.getLayoutParams()).weight <= 0 || part.getPaddingBottom() == space) continue;
      if (part instanceof ViewGroup) ((ViewGroup) part).setClipToPadding(false);
      part.setPadding(part.getPaddingLeft(), part.getPaddingTop(), part.getPaddingRight(), space);
    }
  }
}
