package com.coolplayer.android;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Build;
import android.view.*;
import android.widget.*;

/**
 * Carries the player between full screen and the mini player as one card. The card grows out of the bar, follows a
 * finger on its way down and can be caught or turned around at any point. The library stays alive underneath.
 */
final class PlayerSheet implements Choreographer.FrameCallback, SwipeDismissLayout.Pull {
  private final MainActivity a;
  /** 0 is the mini player, 1 is full screen. */
  private final Spring open = new Spring(.42f, .9f);
  /** How far the full screen card has been pulled down. */
  private final Spring drop = new Spring(.36f, 1f);
  private final RectF from = new RectF(), to = new RectF();
  private final Rect edge = new Rect();
  private final ColorDrawable shade = new ColorDrawable(Color.BLACK);
  private final ViewOutlineProvider cardEdge = new ViewOutlineProvider() {
    @Override public void getOutline(View view, Outline outline) { outline.setRoundRect(edge, radius); }
  };
  private final ViewOutlineProvider backEdge = new ViewOutlineProvider() {
    @Override public void getOutline(View view, Outline outline) {
      outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), backRadius);
    }
  };
  private float radius, backRadius, barRadius, anchor;
  private boolean moving, held, whole;
  private long lastFrame;
  private SwipeDismissLayout card;
  private LinearLayout under;
  private View bar;
  private ImageView barArt, art;
  private ArtworkBackdrop backdrop;
  private Cover cover;

  PlayerSheet(MainActivity a) { this.a = a; }

  boolean moving() { return moving; }

  /** False until a library has been drawn that the player could return to. */
  boolean grounded() { return under != null; }

  /** The next player appears in place, for a screen that is being restored. */
  void skip() { open.snap(1); }

  boolean keeps(View view) { return a.now ? view == under : moving && view == card; }

  /** The card on its way down, which has to stay above whatever replaces the library. */
  View landing() { return moving && !a.now ? card : null; }

  /** Colours for the card before the large cover has been read. */
  Bitmap thumbnail() {
    Drawable picture = barArt == null ? null : barArt.getDrawable();
    return picture instanceof BitmapDrawable ? ((BitmapDrawable) picture).getBitmap() : null;
  }

  /** The library underneath no longer fits, for example after unfolding. */
  void drop() {
    Choreographer.getInstance().removeFrameCallback(this);
    if (moving) settle();
    under = null;
    bar = barArt = null;
  }

  void stop() { Choreographer.getInstance().removeFrameCallback(this); }

  /** Called at the end of every render with what was on screen before it. */
  void arrange(LinearLayout previous, boolean wasNow, ImageView oldArt, ArtworkBackdrop oldBackdrop) {
    boolean animate = ValueAnimator.areAnimatorsEnabled();
    if (a.now) {
      ground();
      if (cover != null) cover.leave();
      card = (SwipeDismissLayout) a.root;
      card.pull = this;
      art = a.nowArt;
      if (wasNow && !moving) return;
      if (wasNow && previous != null) a.screenHost.removeView(previous);
      release();
      open.tune(.42f, .9f);
      open.target = 1;
      drop.target = 0;
      under.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    } else {
      if (moving) ground();
      under = a.root;
      bar = a.mini;
      barArt = a.miniArt;
      barRadius = a.dp(a.frame == null ? 26 : 32);
      if (wasNow && previous instanceof SwipeDismissLayout) {
        card = (SwipeDismissLayout) previous;
        card.closed = true;
        card.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        art = oldArt;
        backdrop = oldBackdrop;
        open.tune(.38f, .92f);
        open.target = 0;
        drop.target = drop.value;
        drop.velocity = 0;
      } else if (!moving) return;
    }
    held = false;
    lift();
    if (!animate) {
      open.snap(open.target);
      drop.snap(drop.target);
      settle();
      return;
    }
    if (a.now) card.setAlpha(0);
    // Sizes are only known once this frame has been laid out, and nothing may show before that.
    a.screenHost.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
      @Override public boolean onPreDraw() {
        a.screenHost.getViewTreeObserver().removeOnPreDrawListener(this);
        if (moving) place();
        return true;
      }
    });
    run();
  }

  private void run() {
    lastFrame = 0;
    Choreographer.getInstance().removeFrameCallback(this);
    Choreographer.getInstance().postFrameCallback(this);
  }

  /** Dresses both layers for the move. */
  private void lift() {
    moving = true;
    card.setOutlineProvider(cardEdge);
    card.setClipToOutline(true);
    card.setElevation(a.dp(24));
    under.setVisibility(View.VISIBLE);
    under.setOutlineProvider(backEdge);
    under.setClipToOutline(true);
    under.setForeground(shade);
    a.screenHost.setBackgroundColor(Color.BLACK);
  }

  /** Undresses the library. */
  private void ground() {
    if (under == null) return;
    under.setScaleX(1);
    under.setScaleY(1);
    under.setForeground(null);
    under.setClipToOutline(false);
    under.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
    if (barArt != null) barArt.setAlpha(1f);
  }

  private void settle() {
    moving = held = false;
    lastFrame = 0;
    a.screenHost.setBackground(null);
    if (cover != null) cover.leave();
    if (art != null) art.setAlpha(1f);
    ground();
    if (open.target == 1) {
      if (under != null) under.setVisibility(View.INVISIBLE);
      card.setTranslationY(0);
      card.setAlpha(1);
      card.setElevation(0);
      card.setClipToOutline(false);
      card.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
      for (int i = 0; i < card.getChildCount(); i++) card.getChildAt(i).setAlpha(1);
      return;
    }
    drop.snap(0);
    a.screenHost.removeView(card);
    card = null;
    art = null;
    release();
  }

  private void release() {
    if (backdrop != null) backdrop.stop();
    backdrop = null;
  }

  @Override public void doFrame(long now) {
    if (!moving || held) return;
    // A slow first layout must not make the card jump.
    float dt = lastFrame == 0 ? 1 / 120f : Math.min(1 / 30f, (now - lastFrame) / 1e9f);
    if (card.getWidth() > 0 && under.getWidth() > 0) {
      lastFrame = now;
      if (!(open.step(dt, .0008f) | drop.step(dt, .5f))) {
        settle();
        return;
      }
      place();
    }
    Choreographer.getInstance().postFrameCallback(this);
  }

  private static float mix(float a, float b, float at) { return a + (b - a) * at; }

  private static float ramp(float value, float start, float end) {
    float t = Math.max(0, Math.min(1, (value - start) / (end - start)));
    return t * t * (3 - 2 * t);
  }

  /** Where a view sits inside an ancestor, leaving the ancestor's own movement out. */
  private static void locate(View view, View ancestor, RectF out) {
    float x = 0, y = 0;
    for (View v = view; v != null && v != ancestor;
        v = v.getParent() instanceof View ? (View) v.getParent() : null) {
      x += v.getLeft() + v.getTranslationX();
      y += v.getTop() + v.getTranslationY();
    }
    out.set(x, y, x + view.getWidth(), y + view.getHeight());
  }

  private float corner() {
    if (Build.VERSION.SDK_INT >= 31 && a.screenHost.getRootWindowInsets() != null) {
      RoundedCorner screen = a.screenHost.getRootWindowInsets().getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT);
      if (screen != null && screen.getRadius() > 0) return screen.getRadius();
    }
    return a.dp(28);
  }

  private void place() {
    int width = a.screenHost.getWidth(), height = a.screenHost.getHeight();
    if (card == null || card.getWidth() == 0 || width == 0) return;
    if (bar != null && bar.getWidth() > 0) locate(bar, under, from);
    else if (from.isEmpty()) from.set(a.dp(16), height, width - a.dp(16), height + a.dp(64));
    float p = Math.max(0, Math.min(1, open.value)), pulled = Math.max(0, drop.value), corner = corner();
    float top = mix(from.top, pulled, p);
    edge.set(Math.round(mix(from.left, 0, p)), 0, Math.round(mix(from.right, width, p)),
        Math.round(mix(from.bottom, height + pulled, p) - top));
    radius = Math.min(mix(barRadius, corner, p), top);
    card.setTranslationY(top);
    card.invalidateOutline();
    card.setAlpha(ramp(p, 0, .07f));
    float content = ramp(p, .3f, .85f);
    for (int i = 0; i < card.getChildCount(); i++) card.getChildAt(i).setAlpha(content);

    float depth = p * (1 - Math.min(1, pulled / height));
    under.setScaleX(1 - .07f * depth);
    under.setScaleY(1 - .07f * depth);
    backRadius = corner * Math.min(1, depth * 4);
    under.invalidateOutline();
    shade.setAlpha(Math.round(110 * depth));
    fly(p, pulled);
  }

  /** The cover travels by itself, above both layers, from the thumbnail to its place in the player. */
  private void fly(float p, float pulled) {
    View frame = art == null ? null : (View) art.getParent();
    boolean flying = open.value != 1 && frame != null && frame.getWidth() > 0 && barArt != null && barArt.getWidth() > 0;
    if (art != null) art.setAlpha(flying ? 0f : 1f);
    if (barArt != null) barArt.setAlpha(flying ? 0f : 1f);
    if (!flying) {
      if (cover != null) cover.leave();
      return;
    }
    if (cover == null) cover = new Cover();
    int size = a.coverSize(frame.getWidth(), frame.getHeight());
    cover.show(size);
    locate(frame, card, to);
    float x = to.centerX(), y = to.centerY() + pulled;
    locate(barArt, under, to);
    // Unlike the card, the cover may swing slightly past its place.
    float scale = mix(to.width(), size * a.coverScale(), open.value) / size;
    cover.radius = mix(a.dp(10), a.studio.on("disc") ? size / 2f : a.dp(MainActivity.COVER_CORNER), p) / scale;
    cover.setElevation(mix(a.dp(3), a.coverLift(), p));
    cover.invalidateOutline();
    cover.setScaleX(scale);
    cover.setScaleY(scale);
    cover.setTranslationX(mix(to.centerX(), x, open.value) - size / 2f);
    cover.setTranslationY(mix(to.centerY(), y, open.value) - size / 2f);
  }

  private final class Cover extends ImageView {
    float radius;
    private Drawable source;

    Cover() {
      super(a);
      setScaleType(ScaleType.CENTER_CROP);
      setElevation(a.dp(4));
      setClipToOutline(true);
      setOutlineProvider(new ViewOutlineProvider() {
        @Override public void getOutline(View view, Outline outline) {
          outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
        }
      });
    }

    void show(int size) {
      if (getParent() == null) a.screenHost.getOverlay().add(this);
      if (getWidth() != size) {
        int exact = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY);
        measure(exact, exact);
        layout(0, 0, size, size);
      }
      // The large picture is often still being read when the player opens.
      Drawable large = art.getDrawable(), small = barArt.getDrawable();
      Drawable best = large instanceof BitmapDrawable || !(small instanceof BitmapDrawable) ? large : small;
      if (best == source || best == null) return;
      source = best;
      setBackgroundColor(a.card);
      Drawable.ConstantState state = best.getConstantState();
      setImageDrawable(state == null ? best : state.newDrawable(getResources(), a.getTheme()));
    }

    void leave() {
      if (getParent() != null) a.screenHost.getOverlay().remove(this);
      source = null;
      setImageDrawable(null);
    }
  }

  // A finger on the card.

  @Override public boolean hold() {
    // The last few pixels of a landing must not swallow a tap.
    if (!moving || !a.now || open.value > .97f && drop.value < a.dp(8)) return false;
    held = true;
    return true;
  }

  @Override public void begin() {
    if (!moving) {
      if (a.screenTransition != null) a.screenTransition.end();
      open.snap(1);
      drop.snap(0);
      art = a.nowArt;
      a.updateMini(barArt);
      lift();
    }
    held = true;
    whole = open.value >= .999f;
    place();
    anchor = card.getTranslationY();
    if (!whole) drop.snap(0);
  }

  @Override public void move(float distance) {
    float top = Math.max(0, anchor + distance);
    if (whole) drop.snap(top);
    else open.snap(Math.max(0, Math.min(1, 1 - top / Math.max(1, from.top))));
    place();
  }

  @Override public void end(float speed, boolean dragged) {
    float reach = Math.max(a.dp(80), from.top - drop.value), ahead = speed * .12f;
    boolean leave = dragged && speed > -a.dp(200)
        && (whole ? drop.value + ahead > a.screenHost.getHeight() * .16f : open.value - ahead / reach < .5f);
    held = false;
    if (leave) {
      open.velocity = -Math.min(10, Math.max(0, speed / reach));
      a.closePlayer();
      return;
    }
    open.target = 1;
    drop.target = 0;
    if (dragged && whole) drop.velocity = speed;
    else if (dragged) open.velocity = -speed / reach;
    if (ValueAnimator.areAnimatorsEnabled()) run();
    else {
      open.snap(1);
      drop.snap(0);
      settle();
    }
  }
}
