package com.coolplayer.android;

import android.content.Context;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.Supplier;

/** A long list with its empty message and, when it is in alphabetical order, a quick index at its side. */
final class SongStack extends FrameLayout {
  private final MainActivity a;
  final ListView list;
  private View empty;
  IndexBar index;

  SongStack(MainActivity a, ListView list) {
    super(a);
    this.a = a;
    this.list = list;
    setClipChildren(false);
    list.setClipToPadding(false);
    addView(list, new LayoutParams(-1, -1));
  }

  void empty(View message) {
    empty = message;
    addView(message, new LayoutParams(-1, -1));
    list.setEmptyView(message);
  }

  void index(Supplier<List<String>> names) {
    index = new IndexBar(a, names);
    LayoutParams at = new LayoutParams(a.dp(26), -1, Gravity.END);
    at.rightMargin = -a.dp(14);
    addView(index, at);
    BaseAdapter rows = list.getAdapter() instanceof HeaderViewListAdapter
        ? (BaseAdapter) ((HeaderViewListAdapter) list.getAdapter()).getWrappedAdapter() : (BaseAdapter) list.getAdapter();
    rows.registerDataSetObserver(new android.database.DataSetObserver() {
      @Override public void onChanged() { index.refresh(); }
    });
    index.refresh();
  }

  void reserve(int space) {
    if (list.getPaddingBottom() != space) list.setPadding(0, list.getPaddingTop(), 0, space);
    if (empty != null) empty.setPadding(0, 0, 0, space);
    if (index != null) index.setPadding(0, 0, 0, space);
  }

  final class IndexBar extends View {
    private final Supplier<List<String>> names;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<String> marks = new ArrayList<>();
    private final List<Integer> places = new ArrayList<>();
    private TextView bubble;
    private int chosen = -1;

    IndexBar(Context c, Supplier<List<String>> names) {
      super(c);
      this.names = names;
      paint.setTextAlign(Paint.Align.CENTER);
      paint.setTypeface(Typeface.DEFAULT_BOLD);
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void refresh() {
      marks.clear();
      places.clear();
      List<String> rows = names.get();
      for (int i = 0; i < rows.size(); i++) {
        String mark = SongOrder.section(rows.get(i));
        if (marks.isEmpty() || !marks.get(marks.size() - 1).equals(mark)) {
          marks.add(mark);
          places.add(i);
        }
      }
      // Short lists scroll faster than they can be aimed at; an unsorted list has no index.
      setVisibility(rows.size() < 30 || marks.size() < 4 || new HashSet<>(marks).size() < marks.size() ? GONE : VISIBLE);
      invalidate();
    }

    private float step() { return Math.min(a.dp(18), (getHeight() - getPaddingBottom()) / (float) Math.max(1, marks.size())); }

    private float top() { return (getHeight() - getPaddingBottom() - step() * marks.size()) / 2; }

    @Override protected void onDraw(Canvas canvas) {
      float step = step(), top = top();
      paint.setTextSize(Math.min(a.dp(11), step * .8f));
      // Leave marks out evenly when the screen is too short for all of them.
      int every = Math.max(1, (int) Math.ceil(a.dp(9) / Math.max(1f, step)));
      for (int i = 0; i < marks.size(); i++) {
        if (i % every != 0) continue;
        paint.setColor(i == chosen ? a.ink : a.accent);
        canvas.drawText(marks.get(i), getWidth() / 2f, top + step * i + step * .75f, paint);
      }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
      if (marks.isEmpty()) return false;
      switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          getParent().requestDisallowInterceptTouchEvent(true);
        case MotionEvent.ACTION_MOVE:
          int at = Math.max(0, Math.min(marks.size() - 1, (int) ((e.getY() - top()) / step())));
          if (at != chosen) {
            chosen = at;
            list.setSelection(places.get(at) + list.getHeaderViewsCount());
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            bubble(marks.get(at));
          }
          break;
        default:
          chosen = -1;
          bubble(null);
      }
      invalidate();
      return true;
    }

    private void bubble(String mark) {
      if (bubble == null) {
        bubble = a.text("", 30, a.bg);
        bubble.setGravity(Gravity.CENTER);
        bubble.setBackground(a.shape(a.accent, 20));
        LayoutParams at = new LayoutParams(a.dp(68), a.dp(68), Gravity.CENTER_VERTICAL | Gravity.END);
        at.rightMargin = a.dp(34);
        SongStack.this.addView(bubble, at);
      }
      bubble.setVisibility(mark == null ? GONE : VISIBLE);
      if (mark != null) bubble.setText(mark);
    }
  }
}
