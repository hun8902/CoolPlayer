package com.coolplayer.android;

import android.graphics.*;
import android.os.Bundle;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;

/** A list whose rows are dragged by a handle. Rows make room as the finger passes them. */
final class ReorderList extends ListView {
  interface Moves {
    /** The row changed places on screen; the adapter's own rows should follow. */
    void swap(int from, int to);
    /** The finger let go. */
    void drop(int from, int to);
  }

  private final MainActivity a;
  Moves moves;
  private Bitmap picture;
  private int start = -1, place = -1;
  private float grab, y;
  private final Paint shade = new Paint(Paint.FILTER_BITMAP_FLAG);
  private final Runnable edge = this::scrollAtEdge;

  ReorderList(MainActivity a) {
    super(a);
    this.a = a;
    setDivider(null);
    setItemsCanFocus(true);
  }

  boolean dragging() { return start >= 0; }

  /** Gives {@code row} a handle, and the same moves to people who cannot drag. */
  View handle(LinearLayout row, int position, int count, String name) {
    ImageView grip = new ImageView(a);
    grip.setImageDrawable(new PlayerGlyph("handle", a.muted, a.dp(22)));
    grip.setScaleType(ImageView.ScaleType.CENTER);
    grip.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    grip.setOnTouchListener((v, e) -> {
      if (e.getActionMasked() != MotionEvent.ACTION_DOWN) return false;
      int[] here = new int[2];
      getLocationOnScreen(here);
      begin(position, e.getRawY() - here[1]);
      return true;
    });
    row.addView(grip, new LinearLayout.LayoutParams(a.dp(48), a.dp(52)));
    row.setAccessibilityDelegate(new AccessibilityDelegate() {
      @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(host, info);
        if (position > 0) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.move_up, a.tr("위로 이동")));
        if (position + 1 < count) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.move_down, a.tr("아래로 이동")));
      }
      @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
        if (action != R.id.move_up && action != R.id.move_down) return super.performAccessibilityAction(host, action, args);
        int to = position + (action == R.id.move_up ? -1 : 1);
        if (to < 0 || to >= count || moves == null) return false;
        moves.swap(position, to);
        moves.drop(position, to);
        announceForAccessibility(name + " · " + (to + 1) + " / " + count);
        return true;
      }
    });
    return grip;
  }

  private View row(int position) {
    int at = position + getHeaderViewsCount() - getFirstVisiblePosition();
    return at < 0 || at >= getChildCount() ? null : getChildAt(at);
  }

  private void begin(int position, float touch) {
    View row = row(position);
    if (row == null || row.getWidth() == 0) return;
    picture = Bitmap.createBitmap(row.getWidth(), row.getHeight(), Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(picture);
    Paint back = new Paint(Paint.ANTI_ALIAS_FLAG);
    back.setColor(a.darkTheme ? 0xff39404d : 0xffffffff);
    canvas.drawRoundRect(0, 0, row.getWidth(), row.getHeight(), a.dp(14), a.dp(14), back);
    row.draw(canvas);
    start = place = position;
    y = touch;
    grab = touch - row.getTop();
    getParent().requestDisallowInterceptTouchEvent(true);
    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    hide();
    invalidate();
    postOnAnimation(edge);
  }

  @Override public boolean onInterceptTouchEvent(MotionEvent e) {
    return dragging() || super.onInterceptTouchEvent(e);
  }

  @Override public boolean onTouchEvent(MotionEvent e) {
    if (!dragging()) return super.onTouchEvent(e);
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_MOVE:
        y = e.getY();
        follow();
        break;
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        finish();
        break;
    }
    return true;
  }

  private void follow() {
    float middle = y - grab + picture.getHeight() / 2f;
    int at = pointToPosition(getWidth() / 2, (int) Math.max(0, Math.min(getHeight() - 1, middle))) - getHeaderViewsCount();
    int count = getAdapter().getCount() - getHeaderViewsCount() - getFooterViewsCount();
    if (at >= 0 && at < count && at != place) {
      View passed = row(at);
      // Rows of different heights must not swap back and forth under a still finger.
      boolean over = passed != null && (at > place
          ? middle > passed.getTop() + passed.getHeight() / 3f : middle < passed.getBottom() - passed.getHeight() / 3f);
      if (over) {
        int old = place;
        place = at;
        if (moves != null) moves.swap(old, at);
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
          public boolean onPreDraw() {
            getViewTreeObserver().removeOnPreDrawListener(this);
            hide();
            if (android.animation.ValueAnimator.areAnimatorsEnabled())
              for (int i = Math.min(old, at); i <= Math.max(old, at); i++) {
                View moved = row(i);
                if (i == at || moved == null || picture == null) continue;
                moved.setTranslationY(at > old ? picture.getHeight() : -picture.getHeight());
                moved.animate().translationY(0).setDuration(180);
              }
            return true;
          }
        });
      }
    }
    invalidate();
  }

  private void hide() {
    for (int i = 0; i < getChildCount(); i++) getChildAt(i).setAlpha(1);
    View row = dragging() ? row(place) : null;
    if (row != null) row.setAlpha(0);
  }

  private void scrollAtEdge() {
    if (!dragging()) return;
    int band = a.dp(64);
    float over = y < band ? y - band : y > getHeight() - band ? y - getHeight() + band : 0;
    if (over != 0) {
      scrollListBy(Math.round(over / 6));
      follow();
      hide();
    }
    postOnAnimation(edge);
  }

  private void finish() {
    int from = start, to = place;
    start = place = -1;
    removeCallbacks(edge);
    picture = null;
    hide();
    invalidate();
    if (from != to && moves != null) moves.drop(from, to);
  }

  @Override protected void dispatchDraw(Canvas canvas) {
    super.dispatchDraw(canvas);
    if (picture == null) return;
    float top = Math.max(-picture.getHeight() / 3f, Math.min(getHeight() - picture.getHeight() * 2 / 3f, y - grab));
    canvas.save();
    canvas.scale(1.02f, 1.02f, getWidth() / 2f, top + picture.getHeight() / 2f);
    canvas.drawBitmap(picture, getPaddingLeft(), top, shade);
    canvas.restore();
  }
}
