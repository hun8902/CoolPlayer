package com.coolplayer.android;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import androidx.annotation.RequiresApi;
import java.util.function.IntConsumer;

/**
 * Floating tab bar in the manner of iOS. The selection lifts into a lens under the finger, stretches with its
 * speed and lands on the nearest tab. One instance outlives screen refreshes so its motion never restarts.
 */
final class GlassTabBar extends LinearLayout implements Choreographer.FrameCallback {
  final MainActivity a;
  final boolean rail;
  private final String[] labels, symbols;
  private final IntConsumer pick;
  private final Spring place = new Spring(.36f, .8f), lift = new Spring(.26f, .8f), stretch = new Spring(.2f, .8f),
      pull = new Spring(.38f, .7f), press = new Spring(.3f, .75f);
  private final RectF lens = new RectF();
  private final Path outline = new Path();
  private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), shadow = new Paint(Paint.ANTI_ALIAS_FLAG),
      tint = new Paint();
  private LiquidGlass pane;
  private RenderNode bubble;
  private float lensRadius, downAt, grip, touchX, touchY;
  private int selected, hover, laidWidth, laidHeight;
  private boolean held, dragged, running, placed, compact, dark;
  private long lastFrame;

  GlassTabBar(MainActivity a, boolean rail, String[] labels, String[] symbols, IntConsumer pick) {
    super(a);
    this.a = a;
    this.rail = rail;
    this.labels = labels;
    this.symbols = symbols;
    this.pick = pick;
    setOrientation(rail ? VERTICAL : HORIZONTAL);
    setBaselineAligned(false);
    setPadding(a.dp(rail ? 6 : 5), a.dp(rail ? 6 : 4), a.dp(rail ? 6 : 5), a.dp(rail ? 6 : 4));
    for (int i = 0; i < labels.length; i++) {
      int index = i;
      TextView tab = a.text("", 11, a.ink);
      tab.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
      tab.setGravity(Gravity.CENTER);
      tab.setSingleLine();
      tab.setTag("guide-tab-" + labels[i]);
      tab.setFocusable(true);
      tab.setOnClickListener(v -> {
        select(index);
        pick.accept(index);
      });
      addView(tab, rail ? new LayoutParams(-1, a.dp(66)) : new LayoutParams(0, a.dp(54), 1));
    }
  }

  /** Adapts the surviving bar to a freshly built screen. */
  void refresh(GlassScene scene, int index) {
    dark = a.darkTheme;
    pane = LiquidGlass.floating(a, this, 32, scene);
    tint.setColorFilter(new PorterDuffColorFilter(a.accent, PorterDuff.Mode.SRC_IN));
    for (int i = 0; i < labels.length; i++) {
      TextView tab = (TextView) getChildAt(i);
      String label = a.tr(labels[i].equals("목록") ? "재생목록" : labels[i]);
      tab.setContentDescription(label);
      tab.setTextColor(a.ink);
      tab.setBackground(a.shape(Color.TRANSPARENT, 24));
      tab.setPadding(a.dp(4), a.dp(5), a.dp(4), a.dp(4));
      tab.setCompoundDrawablesWithIntrinsicBounds(null, new PlayerGlyph(symbols[i], a.ink, a.dp(23)), null, null);
      describe(tab, label);
    }
    select(index);
  }

  private void describe(TextView tab, String label) {
    tab.setText(compact ? "" : label);
    tab.setCompoundDrawablePadding(compact ? 0 : a.dp(3));
    if (!compact) tab.setAutoSizeTextTypeUniformWithConfiguration(8, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
  }

  void select(int index) {
    selected = index;
    for (int i = 0; i < getChildCount(); i++) getChildAt(i).setSelected(i == index);
    if (held || !placed) return;
    place.target = centre(index);
    wake();
  }

  @Override protected void onMeasure(int widthSpec, int heightSpec) {
    if (rail && MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
      // Short windows get shorter tabs, then icons alone, instead of a rail that has to scroll.
      int each = Math.min(a.dp(66),
          (MeasureSpec.getSize(heightSpec) - getPaddingTop() - getPaddingBottom()) / getChildCount());
      boolean small = each < a.dp(50);
      if (small != compact) {
        compact = small;
        for (int i = 0; i < getChildCount(); i++)
          describe((TextView) getChildAt(i), getChildAt(i).getContentDescription().toString());
      }
      for (int i = 0; i < getChildCount(); i++) {
        TextView tab = (TextView) getChildAt(i);
        tab.getLayoutParams().height = each;
        // A top icon sticks to the padding, so the padding is what centres icon and label together.
        int content = a.dp(23) + (compact ? 0 : a.dp(3) + tab.getLineHeight());
        int space = Math.max(0, (each - content) / 2);
        if (tab.getPaddingTop() != space) tab.setPadding(a.dp(2), space, a.dp(2), space);
      }
    }
    super.onMeasure(widthSpec, heightSpec);
  }

  @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
    super.onLayout(changed, l, t, r, b);
    if (!placed || !running || r - l != laidWidth || b - t != laidHeight) place.snap(centre(selected));
    else if (!held) place.target = centre(selected);
    laidWidth = r - l;
    laidHeight = b - t;
    placed = true;
  }

  private float centre(int index) {
    View tab = getChildAt(index);
    return rail ? (tab.getTop() + tab.getBottom()) / 2f : (tab.getLeft() + tab.getRight()) / 2f;
  }

  private int nearest(float at) {
    int best = 0;
    for (int i = 1; i < getChildCount(); i++)
      if (Math.abs(centre(i) - at) < Math.abs(centre(best) - at)) best = i;
    return best;
  }

  @Override public boolean onInterceptTouchEvent(MotionEvent event) { return true; }

  @android.annotation.SuppressLint("ClickableViewAccessibility") // Taps end in performClick() on the tab itself.
  @Override public boolean onTouchEvent(MotionEvent event) {
    float at = rail ? event.getY() : event.getX();
    touchX = event.getX();
    touchY = event.getY();
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        getParent().requestDisallowInterceptTouchEvent(true);
        held = true;
        dragged = false;
        downAt = at;
        hover = nearest(at);
        // Grabbing the selection itself must not make it jump under the finger.
        grip = hover == selected ? at - centre(selected) : 0;
        place.target = centre(hover);
        break;
      case MotionEvent.ACTION_MOVE:
        if (!held) return true;
        if (!dragged && Math.abs(at - downAt) > ViewConfiguration.get(a).getScaledTouchSlop()) {
          dragged = true;
          place.tune(.16f, .9f);
        }
        if (!dragged) return true;
        float first = centre(0), last = centre(getChildCount() - 1), want = at - grip;
        place.target = Math.max(Math.min(first, last), Math.min(Math.max(first, last), want));
        pull.target = rubber(want - place.target);
        int over = nearest(place.target);
        if (over != hover) {
          hover = over;
          performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        break;
      case MotionEvent.ACTION_UP:
        if (!held) return true;
        boolean inside = touchX > -a.dp(24) && touchY > -a.dp(24)
            && touchX < getWidth() + a.dp(24) && touchY < getHeight() + a.dp(24);
        if (dragged) land(nearest(place.target), false);
        else land(inside ? hover : selected, inside);
        break;
      case MotionEvent.ACTION_CANCEL:
        if (held) land(selected, false);
        break;
      default:
        return true;
    }
    wake();
    return true;
  }

  private void land(int index, boolean tapped) {
    held = false;
    pull.target = 0;
    place.tune(.36f, .8f);
    place.target = centre(index);
    if (index == selected && !tapped) return;
    selected = index;
    if (dragged) performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
    // Refreshing the screen moves this bar to a new parent, so let the touch finish first.
    post(() -> { if (!a.destroyed) getChildAt(index).performClick(); });
  }

  /** Same resistance curve as a scroll view pulled past its end. */
  private float rubber(float distance) {
    float limit = a.dp(30);
    return Math.signum(distance) * (1 - 1 / (Math.abs(distance) * .5f / limit + 1)) * limit;
  }

  private void wake() {
    if (!ValueAnimator.areAnimatorsEnabled()) {
      place.snap(place.target);
      pull.snap(0);
      invalidate();
      return;
    }
    if (running) return;
    running = true;
    lastFrame = 0;
    Choreographer.getInstance().postFrameCallback(this);
  }

  @Override public void doFrame(long now) {
    // A slow screen build must not make the lens skip ahead.
    float dt = lastFrame == 0 ? 1 / 120f : Math.min(1 / 30f, (now - lastFrame) / 1e9f);
    lastFrame = now;
    boolean travelling = Math.abs(place.value - place.target) > a.dp(5) || Math.abs(place.velocity) > a.dp(90);
    lift.target = held || travelling ? 1 : 0;
    press.target = held ? 1 : 0;
    stretch.target = Math.min(.3f, Math.abs(place.velocity) / a.dp(5200));
    boolean moving = place.step(dt, .3f) | lift.step(dt, .003f) | stretch.step(dt, .002f)
        | pull.step(dt, .2f) | press.step(dt, .003f);
    float stretched = 1 + Math.abs(pull.value) / Math.max(1, rail ? getHeight() : getWidth()) * .5f;
    float swell = 1 + .014f * press.value;
    setPivotX(rail ? getWidth() / 2f : pull.value >= 0 ? 0 : getWidth());
    setPivotY(rail ? pull.value >= 0 ? 0 : getHeight() : getHeight() / 2f);
    if (Math.abs(pull.value) < .5f) {
      setPivotX(getWidth() / 2f);
      setPivotY(getHeight() / 2f);
    }
    setScaleX(swell * (rail ? 1 : stretched));
    setScaleY(swell * (rail ? stretched : 1));
    setTranslationX(rail ? 0 : pull.value * .35f);
    setTranslationY(rail ? pull.value * .35f : 0);
    pane.glow(touchX, touchY, Math.max(0, press.value));
    invalidate();
    running = moving || lift.target != (held ? 1 : 0);
    if (running) Choreographer.getInstance().postFrameCallback(this);
  }

  private void shapeLens() {
    View tab = getChildAt(selected);
    float up = Math.max(0, lift.value), thin = 1 - stretch.value * .45f;
    float along = ((rail ? tab.getHeight() : tab.getWidth()) / 2f + a.dp(rail ? 5 : 9) * up) * (1 + stretch.value);
    float across = ((rail ? tab.getWidth() : tab.getHeight()) / 2f + a.dp(5) * up) * thin;
    float middle = rail ? getWidth() / 2f : getHeight() / 2f;
    if (rail) lens.set(middle - across, place.value - along, middle + across, place.value + along);
    else lens.set(place.value - along, middle - across, place.value + along, middle + across);
    lensRadius = Math.min(Math.min(along, across), a.dp(27) + a.dp(8) * up);
  }

  @Override protected void dispatchDraw(Canvas canvas) {
    if (!placed) return;
    shapeLens();
    if (pane.bends(canvas)) {
      drawTabs(canvas);
      drawLens(canvas);
      return;
    }
    // Without shaders the selection is a tinted capsule that still travels, lifts and recolours.
    outline.rewind();
    outline.addRoundRect(lens, lensRadius, lensRadius, Path.Direction.CW);
    canvas.save();
    canvas.clipOutPath(outline);
    drawTabs(canvas);
    canvas.restore();
    fill.setColor(resting());
    canvas.drawPath(outline, fill);
    canvas.save();
    canvas.clipPath(outline);
    float zoom = 1 + .1f * Math.max(0, lift.value);
    canvas.scale(zoom, zoom, lens.centerX(), lens.centerY());
    drawTinted(canvas);
    canvas.restore();
  }

  private int resting() { return a.accent & 0xffffff | (dark ? 0x2b000000 : 0x1f000000); }

  private void drawTabs(Canvas canvas) {
    long time = getDrawingTime();
    for (int i = 0; i < getChildCount(); i++) drawChild(canvas, getChildAt(i), time);
  }

  private void drawTinted(Canvas canvas) {
    int layer = canvas.saveLayer(0, 0, getWidth(), getHeight(), tint);
    drawTabs(canvas);
    canvas.restoreToCount(layer);
  }

  /** The lens shows the bar beneath it, with the tabs in the selected colour, magnified and bent at its rim. */
  @RequiresApi(33)
  private void drawLens(Canvas canvas) {
    if (bubble == null) bubble = new RenderNode("lens");
    float up = Math.max(0, Math.min(1.15f, lift.value));
    int margin = a.dp(28), width = getWidth() + 2 * margin, height = getHeight() + 2 * margin;
    LiquidGlass.Optics glass = LiquidGlass.Optics.shared(getResources().getDisplayMetrics().density);
    glass.shape(lens.left + margin, lens.top + margin, lens.right + margin, lens.bottom + margin, lensRadius);
    glass.curve(a.dp(15), -a.dp(13) * up, 1 + .15f * up, .16f * up);
    glass.colour(0xffffffff, .05f * up, 1 + .15f * up);
    glass.light((dark ? .14f : .08f) + (dark ? .5f : .7f) * up, (dark ? .05f : .16f) * up);
    glass.glow(0, 0, 0);
    bubble.setPosition(-margin, -margin, width - margin, height - margin);
    bubble.setRenderEffect(glass.effect(null));
    RecordingCanvas recording = bubble.beginRecording(width, height);
    recording.translate(margin, margin);
    pane.paint(recording);
    fill.setColor(resting());
    fill.setAlpha(Math.round(fill.getAlpha() * Math.max(0, 1 - up)));
    recording.drawRoundRect(lens, lensRadius, lensRadius, fill);
    drawTinted(recording);
    bubble.endRecording();
    if (up > .02f) {
      shadow.setColor(0x01000000);
      shadow.setShadowLayer(a.dp(9) * up, 0, a.dp(3) * up, Color.argb(Math.round((dark ? 110 : 52) * Math.min(1, up)), 0, 0, 0));
      canvas.drawRoundRect(lens, lensRadius, lensRadius, shadow);
    }
    canvas.drawRenderNode(bubble);
  }
}
