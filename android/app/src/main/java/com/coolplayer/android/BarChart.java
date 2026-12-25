package com.coolplayer.android;

import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.function.*;

/** Columns from one baseline. Each is a control of its own, so it can be tapped and read aloud. */
final class BarChart extends HorizontalScrollView {
  private final MainActivity a;
  private final Column[] columns;
  private final LongFunction<String> amount;
  private int chosen;
  private long top = 1;

  /**
   * @param wide columns get a finger's width each and scroll sideways; otherwise they share the width
   * @param picked told which column was tapped
   */
  BarChart(MainActivity a, long[] values, String[] below, String[] spoken, int selected, boolean wide,
      LongFunction<String> amount, IntConsumer picked) {
    super(a);
    this.a = a;
    this.amount = amount;
    chosen = selected;
    setTag("no-player-dismiss");
    setHorizontalScrollBarEnabled(false);
    setFillViewport(true);
    setOverScrollMode(wide ? OVER_SCROLL_IF_CONTENT_SCROLLS : OVER_SCROLL_NEVER);
    LinearLayout row = a.row();
    columns = new Column[values.length];
    for (long v : values) top = Math.max(top, v);
    for (int i = 0; i < values.length; i++) {
      int index = i;
      Column c = columns[i] = new Column(values[i], below[i]);
      c.setContentDescription(spoken[i] + ", " + amount.apply(values[i]));
      c.setSelected(i == chosen);
      c.setOnClickListener(v -> {
        choose(index);
        picked.accept(index);
      });
      row.addView(c, new LinearLayout.LayoutParams(wide ? a.dp(48) : 0, a.dp(168), 1));
    }
    addView(row, new LayoutParams(-1, -2));
    if (wide) post(() -> scrollTo(Math.max(0, columns[Math.max(0, chosen)].getRight() - getWidth()), 0));
  }

  void choose(int index) {
    if (chosen >= 0 && chosen < columns.length) mark(columns[chosen], false);
    chosen = index;
    if (index >= 0 && index < columns.length) {
      mark(columns[index], true);
      Column c = columns[index];
      if (c.getLeft() < getScrollX()) smoothScrollTo(c.getLeft(), 0);
      else if (c.getRight() > getScrollX() + getWidth()) smoothScrollTo(c.getRight() - getWidth(), 0);
    }
  }

  private void mark(Column c, boolean on) {
    c.setSelected(on);
    c.invalidate();
  }

  static int highest(long[] values) {
    int at = 0;
    for (int i = 1; i < values.length; i++) if (values[i] > values[at]) at = i;
    return values[at] > 0 ? at : -1;
  }

  private final class Column extends View {
    final long value;
    final String below;
    final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
    final RectF box = new RectF();
    final Path shape = new Path();

    Column(long value, String below) {
      super(a);
      this.value = value;
      this.below = below;
      setFocusable(true);
      setBackground(a.pages.ripple(12));
    }

    private void words(Canvas c, String text, float y, int color, boolean bold) {
      brush.setTextSize(11 * getResources().getDisplayMetrics().density
          * Math.min(1.3f, getResources().getConfiguration().fontScale));
      brush.setTextAlign(Paint.Align.CENTER);
      brush.setFakeBoldText(bold);
      brush.setColor(color);
      float width = brush.measureText(text), room = getWidth() - a.dp(2);
      if (width > room) brush.setTextSize(brush.getTextSize() * room / width);
      c.drawText(text, getWidth() / 2f, y, brush);
    }

    @Override protected void onDraw(Canvas c) {
      float base = getHeight() - a.dp(28), ceiling = a.dp(24);
      brush.setColor(a.darkTheme ? 0xff3d4451 : 0xffd9dfe8);
      c.drawRect(0, base, getWidth(), base + Math.max(1, a.dp(1)), brush);
      float height = value <= 0 ? 0 : Math.max(a.dp(3), (base - ceiling) * value / top);
      float half = Math.min(a.dp(24), getWidth() - a.dp(6)) / 2f, x = getWidth() / 2f;
      if (height > 0) {
        float round = Math.min(a.dp(4), height);
        box.set(x - half, base - height, x + half, base);
        shape.reset();
        shape.addRoundRect(box, new float[] {round, round, round, round, 0, 0, 0, 0}, Path.Direction.CW);
        brush.setColor(isSelected() ? a.accent : (a.accent & 0xffffff) | 0x70000000);
        c.drawPath(shape, brush);
      }
      if (isSelected()) words(c, amount.apply(value), Math.max(a.dp(14), base - height - a.dp(7)), a.ink, true);
      words(c, below, getHeight() - a.dp(9), isSelected() ? a.ink : a.muted, isSelected());
    }
  }
}
