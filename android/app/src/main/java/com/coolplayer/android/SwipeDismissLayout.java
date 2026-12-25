package com.coolplayer.android;

import android.content.Context;
import android.view.*;
import android.widget.LinearLayout;

/** Downward drag that yields to scrollable content until it reaches its top. */
final class SwipeDismissLayout extends LinearLayout {
  float startX, startY;
  boolean dragging, eligible;
  Runnable close;
  View moving;
  /** Takes the finger over from the built-in nudge, for a surface that can also be caught while it moves. */
  interface Pull {
    /** A finger came down; true if that stopped the surface in mid-air. */
    boolean hold();
    void begin();
    void move(float distance);
    void end(float speed, boolean dragged);
  }
  Pull pull;
  /** On its way out: touches belong to whatever lies underneath. */
  boolean closed;
  private boolean caught;
  private float grip;
  private VelocityTracker speed;
  SwipeDismissLayout(Context context) { super(context); }
  boolean scrollsUp(View v, float x, float y) {
    if (v.canScrollVertically(-1)) return true;
    if (v instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) v;
      for (int i = 0; i < g.getChildCount(); i++) {
        View c = g.getChildAt(i);
        float cx = x + g.getScrollX() - c.getLeft(), cy = y + g.getScrollY() - c.getTop();
        if (cx >= 0 && cy >= 0 && cx < c.getWidth() && cy < c.getHeight()
            && scrollsUp(c, cx, cy)) return true;
      }
    }
    return false;
  }
  boolean excluded(View view, float x, float y) {
    if ("no-player-dismiss".equals(view.getTag()) || view instanceof android.widget.SeekBar) return true;
    if (view instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) view;
      for (int i = group.getChildCount() - 1; i >= 0; i--) {
        View child = group.getChildAt(i);
        if (child.getVisibility() != View.VISIBLE) continue;
        float cx = x + group.getScrollX() - child.getLeft();
        float cy = y + group.getScrollY() - child.getTop();
        if (cx >= 0 && cy >= 0 && cx < child.getWidth() && cy < child.getHeight()
            && excluded(child, cx, cy)) return true;
      }
    }
    return false;
  }
  @Override public boolean dispatchTouchEvent(MotionEvent e) {
    if (closed) return false;
    if (pull != null) return follow(e);
    int action = e.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      startX = e.getRawX(); startY = e.getRawY(); dragging = false;
      eligible = !excluded(this, e.getX(), e.getY()) && !scrollsUp(this, e.getX(), e.getY());
      if (moving != null) moving.animate().cancel();
    }
    float dy = e.getRawY() - startY;
    if (!dragging && eligible && action == MotionEvent.ACTION_MOVE
        && dy > ViewConfiguration.get(getContext()).getScaledTouchSlop() * 2
        && dy > Math.abs(e.getRawX() - startX) * 1.3f) {
      dragging = true;
      MotionEvent cancel = MotionEvent.obtain(e);
      cancel.setAction(MotionEvent.ACTION_CANCEL);
      super.dispatchTouchEvent(cancel);
      cancel.recycle();
    }
    if (dragging) {
      View target = moving == null ? this : moving;
      if (action == MotionEvent.ACTION_MOVE) target.setTranslationY(Math.max(0, dy) * .7f);
      if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
        dragging = false;
        if (action == MotionEvent.ACTION_UP && dy > 56 * getResources().getDisplayMetrics().density && close != null)
          close.run();
        else target.animate().translationY(0).setDuration(220)
            .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
      }
      return true;
    }
    // Consume blank header/handle space as well as child controls, so every
    // starting point receives subsequent MOVE events.
    super.dispatchTouchEvent(e);
    return true;
  }

  private boolean follow(MotionEvent e) {
    int action = e.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      startX = e.getRawX();
      startY = e.getRawY();
      dragging = false;
      caught = pull.hold();
      eligible = caught || !excluded(this, e.getX(), e.getY()) && !scrollsUp(this, e.getX(), e.getY());
      if (speed != null) speed.recycle();
      speed = VelocityTracker.obtain();
    }
    if (speed == null) return true;
    // The view moves under the finger, so only screen coordinates give a true speed.
    MotionEvent screen = MotionEvent.obtain(e);
    screen.offsetLocation(e.getRawX() - e.getX(), e.getRawY() - e.getY());
    speed.addMovement(screen);
    screen.recycle();
    if (action == MotionEvent.ACTION_POINTER_UP && e.getActionIndex() == 0 && e.getPointerCount() > 1) {
      startX += e.getX(1) - e.getX(0);
      startY += e.getY(1) - e.getY(0);
      grip += e.getY(1) - e.getY(0);
    }
    float dx = Math.abs(e.getRawX() - startX), dy = e.getRawY() - startY;
    int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
    if (!dragging && eligible && action == MotionEvent.ACTION_MOVE
        && (caught ? Math.abs(dy) > slop : dy > slop * 1.5f && dy > dx * 1.3f)) {
      dragging = true;
      grip = e.getRawY();
      MotionEvent cancel = MotionEvent.obtain(e);
      cancel.setAction(MotionEvent.ACTION_CANCEL);
      super.dispatchTouchEvent(cancel);
      cancel.recycle();
      pull.begin();
    }
    boolean over = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
    if (dragging) {
      if (action == MotionEvent.ACTION_MOVE) pull.move(e.getRawY() - grip);
    } else super.dispatchTouchEvent(e);
    if (over) {
      speed.computeCurrentVelocity(1000, ViewConfiguration.get(getContext()).getScaledMaximumFlingVelocity());
      float velocity = speed.getYVelocity();
      speed.recycle();
      speed = null;
      if (dragging || caught) pull.end(velocity, dragging && action == MotionEvent.ACTION_UP);
      dragging = caught = false;
    }
    return true;
  }
}
