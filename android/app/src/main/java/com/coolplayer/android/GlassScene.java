package com.coolplayer.android;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.view.*;
import android.widget.FrameLayout;
import java.util.ArrayList;

/**
 * Holds the library page, moves pages on a spring and lets glass redraw what lies behind it. Under a tab bar
 * pages slide sideways across the screen; beside a tab rail they trade places inside their own pane.
 */
final class GlassScene extends FrameLayout implements Choreographer.FrameCallback {
  private final ArrayList<View> glass = new ArrayList<>();
  private final Paint veil = new Paint();
  private final Spring slide = new Spring(.37f, 1f);
  private final int base;
  private RenderNode picture;
  private int veilHeight, veilBottom;
  private int direction;
  private float travel;
  private boolean upright;
  private long lastFrame;
  View page, leaving;

  GlassScene(Context context, int base) {
    super(context);
    this.base = base;
    if (LiquidGlass.FROSTS) picture = new RenderNode("scene");
  }

  void show(View page, LayoutParams params) {
    this.page = page;
    addView(page, params);
  }

  void watch(View pane) { if (!glass.contains(pane)) glass.add(pane); }

  /** Fades the page out towards the bottom edge so text never collides with the system bar. */
  void veil(int height) {
    if (height == veilHeight) return;
    veilHeight = height;
    veilBottom = 0;
    invalidate();
  }

  @Override protected void dispatchDraw(Canvas canvas) {
    if (!LiquidGlass.FROSTS || !canvas.isHardwareAccelerated()) {
      super.dispatchDraw(canvas);
      return;
    }
    // Recorded once, then replayed by the screen and by every glass surface above it.
    picture.setPosition(0, 0, getWidth(), getHeight());
    RecordingCanvas recording = picture.beginRecording(getWidth(), getHeight());
    try {
      super.dispatchDraw(recording);
      if (veilHeight > 0) {
        if (veilBottom != getHeight()) {
          veilBottom = getHeight();
          veil.setShader(new LinearGradient(0, veilBottom - veilHeight, 0, veilBottom,
              base & 0xffffff, base & 0xffffff | 0xd8000000, Shader.TileMode.CLAMP));
        }
        recording.drawRect(0, veilBottom - veilHeight, getWidth(), veilBottom, veil);
      }
    } finally {
      picture.endRecording();
    }
    canvas.drawRenderNode(picture);
  }

  /** Draws this scene as seen from a view that floats above it inside the same frame. */
  @androidx.annotation.RequiresApi(31)
  void paintBehind(RecordingCanvas canvas, View viewer) {
    float x = 0, y = 0;
    for (View v = viewer; v != null && v != getParent();
        v = v.getParent() instanceof View ? (View) v.getParent() : null) {
      x += v.getLeft() + v.getTranslationX();
      y += v.getTop() + v.getTranslationY();
    }
    canvas.drawColor(base);
    canvas.save();
    canvas.translate(-x, -y);
    canvas.drawRenderNode(picture);
    canvas.restore();
  }

  @Override public void onDescendantInvalidated(View child, View target) {
    super.onDescendantInvalidated(child, target);
    refresh();
  }

  private void refresh() { for (View pane : glass) pane.invalidate(); }

  /**
   * Continues from the scene being replaced. The old page moves over without being torn down, so its rows and
   * scroll position stay intact; a slide interrupted by a second tab or a refresh keeps its place and speed.
   */
  void follow(GlassScene old, int direction, boolean upright) {
    boolean sliding = old.leaving != null && old.direction != 0;
    View from = direction != 0 ? old.page : sliding ? old.leaving : null;
    // A page caught half way keeps its place and speed only while it goes on moving the same way.
    boolean carried = sliding && (direction == 0 || old.upright == upright);
    float offset = carried ? old.slide.value : 0, speed = carried ? old.slide.velocity : 0;
    if (!adopt(old, from)) return;
    this.direction = direction != 0 ? direction : old.direction;
    this.upright = direction != 0 ? upright : old.upright;
    float density = getResources().getDisplayMetrics().density;
    // Beside a rail a page that crossed the screen would pass under the rail and out through the margin.
    travel = direction == 0 ? old.travel : upright ? density * 28 : from.getWidth() + density * 20;
    slide.value = offset + direction * travel;
    slide.velocity = speed;
    move();
    Choreographer.getInstance().postFrameCallback(this);
  }

  /** Same page with new content, such as a changed setting: dissolve in place. */
  void dissolve(GlassScene old) {
    if (old.leaving != null && old.direction != 0) { follow(old, 0, old.upright); return; }
    View from = old.page;
    if (!adopt(old, from)) return;
    page.setAlpha(0);
    page.animate().alpha(1).setDuration(200);
    from.animate().alpha(0).setDuration(200).withEndAction(this::finish);
  }

  private boolean adopt(GlassScene old, View from) {
    old.rest();
    if (from == null || from.getWidth() == 0 || !old.isAttachedToWindow() || !isAttachedToWindow()
        || !ValueAnimator.areAnimatorsEnabled()) return false;
    if (from.hasFocus()) from.clearFocus();
    old.detachViewFromParent(from);
    if (from == old.page) old.page = null;
    else old.leaving = null;
    attachViewToParent(from, 0, from.getLayoutParams());
    from.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    leaving = from;
    requestLayout();
    invalidate();
    return true;
  }

  /** Stops all motion and puts the pages back where they belong. */
  private void rest() {
    Choreographer.getInstance().removeFrameCallback(this);
    lastFrame = 0;
    for (View view : new View[] {page, leaving}) {
      if (view == null) continue;
      view.animate().cancel();
      view.setAlpha(1);
      view.setTranslationX(0);
      view.setTranslationY(0);
    }
  }

  private void finish() {
    rest();
    if (leaving != null) removeView(leaving);
    leaving = null;
    direction = 0;
    refresh();
  }

  private void move() {
    float done = Math.max(0, Math.min(1, 1 - Math.abs(slide.value) / travel));
    if (upright) {
      // The old page is gone before the new one is clear, so the two never read through each other.
      page.setTranslationY(slide.value);
      page.setAlpha(Math.max(0, Math.min(1, (done - .3f) / .5f)));
      leaving.setTranslationY(slide.value - direction * travel);
      leaving.setAlpha(Math.max(0, 1 - done / .3f));
    } else {
      page.setTranslationX(slide.value);
      leaving.setTranslationX(slide.value - direction * travel);
      // A spring spends as long on its last few points as on the rest of the way. The page going out fades
      // before that stretch, or its last edge would hang at the side of the screen.
      leaving.setAlpha(Math.max(0, Math.min(1, (.72f - done) / .5f)));
    }
    refresh();
  }

  @Override public void doFrame(long now) {
    if (leaving == null || page == null) return;
    // A slow first layout must not make the page jump.
    float dt = lastFrame == 0 ? 1 / 120f : Math.min(1 / 30f, (now - lastFrame) / 1e9f);
    lastFrame = now;
    if (slide.step(dt, .5f)) {
      move();
      Choreographer.getInstance().postFrameCallback(this);
    } else finish();
  }

  @Override public boolean onInterceptTouchEvent(MotionEvent event) {
    // The page on its way out no longer answers to touches.
    if (leaving != null && direction != 0 && !upright && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
      float x = event.getX() - page.getTranslationX();
      if (x < page.getLeft() || x >= page.getRight()) return true;
    }
    return super.onInterceptTouchEvent(event);
  }

  @Override protected void onDetachedFromWindow() {
    super.onDetachedFromWindow();
    rest();
  }
}
