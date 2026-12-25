package com.coolplayer.android;

import android.content.res.ColorStateList;
import android.text.InputFilter;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

/** One sheet for several settings. It stays open until everything that was typed can be saved. */
final class Panel {
  final MainActivity a;
  final LinearLayout box;
  private final String title;
  private final List<Field> fields = new ArrayList<>();
  private SheetDialog sheet;
  private Runnable closed;
  private String extra;
  private Runnable extraAction;

  Panel(MainActivity a, String title) {
    this.a = a;
    this.title = title;
    box = a.column();
  }

  /** A typed value. Its rule returns what is wrong in words, or null when the value is fine. */
  final class Field {
    final EditText input = new EditText(a);
    final TextView problem = a.text("", 12, a.darkTheme ? 0xffff9089 : 0xffb62427);
    private Function<String, String> rule = v -> null;
    private String first = "";

    String text() { return input.getText().toString().trim(); }

    int number() { return Integer.parseInt(text()); }

    Field rule(Function<String, String> check) {
      rule = check;
      return this;
    }

    Field hint(String words) {
      input.setHint(a.tr(words));
      return this;
    }

    Field lines(int count) {
      // Single-line mode cut long text when it was first set.
      input.setSingleLine(false);
      input.setFilters(new InputFilter[0]);
      input.setText(first);
      input.setMinLines(count);
      input.setGravity(Gravity.TOP | Gravity.START);
      return this;
    }

    boolean check() {
      String wrong = rule.apply(text());
      problem.setVisibility(wrong == null ? View.GONE : View.VISIBLE);
      if (wrong == null) return true;
      problem.setText(a.tr(wrong));
      input.requestFocus();
      input.requestRectangleOnScreen(new android.graphics.Rect(0, 0, input.getWidth(), input.getHeight()));
      problem.announceForAccessibility(problem.getText());
      return false;
    }
  }

  Panel note(String words) {
    TextView v = a.text(words, 13, a.muted);
    v.setLineSpacing(a.dp(2), 1.05f);
    v.setPadding(a.dp(4), a.dp(2), a.dp(4), a.dp(10));
    box.addView(v);
    return this;
  }

  Panel section(String name) {
    TextView v = a.text(name, 13, a.muted);
    v.setPadding(a.dp(4), a.dp(box.getChildCount() == 0 ? 0 : 18), a.dp(4), a.dp(8));
    if (android.os.Build.VERSION.SDK_INT >= 28) v.setAccessibilityHeading(true);
    box.addView(v);
    return this;
  }

  Panel view(View v) {
    box.addView(v, new LinearLayout.LayoutParams(-1, -2));
    return this;
  }

  Panel space(int height) {
    a.space(box, height);
    return this;
  }

  Panel action(String symbol, String name, Runnable run) {
    TextView v = a.pages.link(symbol, name, run);
    PlayerGlyph.centerStartIcon(v);
    box.addView(v, new LinearLayout.LayoutParams(-1, -2));
    return this;
  }

  Field text(String label, String value) {
    Field f = new Field();
    TextView name = a.text(label, 14, a.muted);
    name.setPadding(a.dp(4), a.dp(10), 0, a.dp(5));
    box.addView(name);
    f.input.setId(View.generateViewId());
    name.setLabelFor(f.input.getId());
    f.input.setSingleLine();
    f.first = value;
    f.input.setText(value);
    KeyboardDismiss.done(f.input);
    box.addView(f.input, new LinearLayout.LayoutParams(-1, -2));
    f.problem.setPadding(a.dp(4), a.dp(5), 0, 0);
    f.problem.setVisibility(View.GONE);
    box.addView(f.problem);
    fields.add(f);
    return f;
  }

  /** Digits only. An empty box is allowed only when {@code optional} is set. */
  Field number(String label, String value, int min, int max, boolean optional) {
    Field f = text(label, value);
    f.input.setInputType(InputType.TYPE_CLASS_NUMBER | (min < 0 ? InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
    f.input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(9)});
    return f.rule(v -> {
      if (v.isEmpty()) return optional ? null : "숫자를 입력해 주세요";
      try {
        int n = Integer.parseInt(v);
        if (n >= min && n <= max) return null;
      } catch (NumberFormatException ignored) {
      }
      return String.format(a.tr("%1$d에서 %2$d 사이로 입력해 주세요"), min, max);
    });
  }

  /** A handle that keeps the slider, its readout and its value in step. */
  final class Dial {
    final SeekBar bar = new SeekBar(a);
    final TextView readout = a.text("", 14, a.accent);
    final int min;
    final IntFunction<String> show;
    private boolean quiet;

    Dial(int min, IntFunction<String> show) {
      this.min = min;
      this.show = show;
    }

    int value() { return bar.getProgress() + min; }

    /** Moves the slider without reporting a change. */
    void set(int value) {
      quiet = true;
      bar.setProgress(value - min);
      quiet = false;
      label();
    }

    void label() {
      readout.setText(a.tr(show.apply(value())));
      if (android.os.Build.VERSION.SDK_INT >= 30) bar.setStateDescription(readout.getText());
    }
  }

  Dial slider(String label, int value, int min, int max, IntFunction<String> show, IntConsumer changed) {
    Dial d = new Dial(min, show);
    LinearLayout head = a.row();
    head.setPadding(a.dp(4), a.dp(12), a.dp(4), 0);
    head.addView(a.text(label, 15, a.ink), new LinearLayout.LayoutParams(0, -2, 1));
    d.readout.setTypeface(null, android.graphics.Typeface.BOLD);
    head.addView(d.readout);
    box.addView(head);
    LinearLayout row = a.row();
    row.addView(step("minus", String.format(a.tr("%s 줄이기"), a.tr(label)), d, -1));
    d.bar.setMax(max - min);
    d.bar.setProgress(value - min);
    d.bar.setContentDescription(a.tr(label));
    d.bar.setProgressTintList(ColorStateList.valueOf(a.accent));
    d.bar.setThumbTintList(ColorStateList.valueOf(a.accent));
    row.addView(d.bar, new LinearLayout.LayoutParams(0, a.dp(48), 1));
    row.addView(step("add", String.format(a.tr("%s 늘리기"), a.tr(label)), d, 1));
    box.addView(row);
    d.label();
    d.bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      public void onProgressChanged(SeekBar bar, int progress, boolean user) {
        d.label();
        if (!d.quiet) changed.accept(d.value());
      }
      public void onStartTrackingTouch(SeekBar bar) {}
      public void onStopTrackingTouch(SeekBar bar) {}
    });
    return d;
  }

  private View step(String symbol, String description, Dial d, int by) {
    TextView key = a.icon(symbol, a.tr(description), () -> d.bar.setProgress(d.bar.getProgress() + by));
    a.setIcon(key, symbol, a.accent, 18);
    return key;
  }

  /** One choice out of a few, all visible at once. */
  Panel choice(String label, String[] names, int selected, IntConsumer changed) {
    if (!label.isEmpty()) section(label);
    chips(names, i -> i == selected, true, (i, on) -> changed.accept(i));
    return this;
  }

  interface Pick { void change(int index, boolean on); }

  /** Several may be on together when {@code single} is off, as with the days of a week. */
  Flow chips(String[] names, IntPredicate chosen, boolean single, Pick changed) {
    Flow flow = new Flow(a);
    TextView[] keys = new TextView[names.length];
    for (int i = 0; i < names.length; i++) {
      int index = i;
      TextView key = keys[i] = a.button(names[i], () -> {});
      key.setPadding(a.dp(15), a.dp(8), a.dp(15), a.dp(8));
      paint(key, chosen.test(i));
      key.setOnClickListener(v -> {
        boolean on = single || !key.isSelected();
        if (single && key.isSelected()) return;
        if (single) for (TextView other : keys) paint(other, false);
        paint(key, on);
        changed.change(index, on);
      });
      key.setAccessibilityDelegate(new View.AccessibilityDelegate() {
        @Override public void onInitializeAccessibilityNodeInfo(View host,
            android.view.accessibility.AccessibilityNodeInfo info) {
          super.onInitializeAccessibilityNodeInfo(host, info);
          info.setCheckable(true);
          info.setChecked(host.isSelected());
          info.setClassName(single ? RadioButton.class.getName() : CheckBox.class.getName());
        }
      });
      flow.addView(key);
    }
    box.addView(flow, new LinearLayout.LayoutParams(-1, -2));
    return flow;
  }

  /** Lights the choice that a slider beside it has reached. */
  void mark(Flow flow, IntPredicate chosen) {
    for (int i = 0; i < flow.getChildCount(); i++) paint((TextView) flow.getChildAt(i), chosen.test(i));
  }

  private void paint(TextView key, boolean on) {
    key.setSelected(on);
    key.setTextColor(on ? a.bg : a.ink);
    key.setBackground(a.shape(on ? a.accent : a.darkTheme ? 0xff303139 : 0xffe4e8ef, 24));
  }

  Panel stars(String label, int value, IntConsumer changed) {
    LinearLayout row = a.row();
    row.setPadding(a.dp(4), a.dp(8), 0, 0);
    row.addView(a.text(label, 15, a.ink), new LinearLayout.LayoutParams(0, -2, 1));
    int[] rating = {value};
    TextView[] keys = new TextView[5];
    Runnable draw = () -> {
      for (int i = 0; i < 5; i++) {
        keys[i].setText(i < rating[0] ? "★" : "☆");
        keys[i].setTextColor(i < rating[0] ? a.accent : a.muted);
        keys[i].setSelected(i == rating[0] - 1);
      }
    };
    for (int i = 0; i < 5; i++) {
      int n = i + 1;
      keys[i] = a.text("☆", 24, a.muted);
      keys[i].setGravity(Gravity.CENTER);
      keys[i].setContentDescription(a.tr("별점") + " " + n);
      keys[i].setBackground(a.pages.ripple(22));
      keys[i].setOnClickListener(v -> {
        rating[0] = rating[0] == n ? 0 : n; // The same star again clears the rating.
        draw.run();
        changed.accept(rating[0]);
      });
      row.addView(keys[i], new LinearLayout.LayoutParams(a.dp(44), a.dp(48)));
    }
    draw.run();
    box.addView(row);
    return this;
  }

  Panel toggle(String label, boolean on, Consumer<Boolean> changed) {
    LinearLayout holder = a.column();
    a.settingSwitch(holder, label, on, changed);
    box.addView(holder);
    return this;
  }

  Panel onClose(Runnable run) {
    closed = run;
    return this;
  }

  /** A second button under the main one. The sheet closes first. */
  Panel also(String label, Runnable run) {
    extra = label;
    extraAction = run;
    return this;
  }

  /** Settings that apply while they are being moved. */
  SheetDialog show() {
    return present(null, null);
  }

  /** @param save returns what is wrong, or null once the values are stored. */
  SheetDialog show(String button, Supplier<String> save) {
    return present(button, save);
  }

  void dismiss() {
    if (sheet != null) sheet.dismiss();
  }

  private SheetDialog present(String button, Supplier<String> save) {
    SheetDialog.Builder b = new SheetDialog.Builder(a).setTitle(title).setView(box);
    if (button != null) {
      TextView problem = a.text("", 13, a.darkTheme ? 0xffff9089 : 0xffb62427);
      problem.setPadding(a.dp(4), a.dp(12), 0, 0);
      problem.setVisibility(View.GONE);
      box.addView(problem);
      b.validate(() -> {
        problem.setVisibility(View.GONE);
        for (Field f : fields) if (!f.check()) return false;
        String wrong = save.get();
        if (wrong == null) return true;
        problem.setText(a.tr(wrong));
        problem.setVisibility(View.VISIBLE);
        problem.announceForAccessibility(problem.getText());
        return false;
      });
      b.setPositiveButton(button, (d, w) -> {});
    }
    if (extra != null) b.setNeutralButton(extra, (d, w) -> extraAction.run());
    sheet = b.show();
    if (closed != null) sheet.setOnDismissListener(d -> closed.run());
    return sheet;
  }

  /** Children keep their own width and wrap onto the next line, whatever the language or font size. */
  static final class Flow extends ViewGroup {
    private final int gap;

    Flow(MainActivity a) {
      super(a);
      gap = a.dp(8);
    }

    private int arrange(int width, boolean place) {
      boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
      int x = 0, y = 0, line = 0;
      for (int i = 0; i < getChildCount(); i++) {
        View v = getChildAt(i);
        if (v.getVisibility() == GONE) continue;
        int w = Math.min(v.getMeasuredWidth(), width), h = v.getMeasuredHeight();
        if (x > 0 && x + w > width) {
          x = 0;
          y += line + gap;
          line = 0;
        }
        if (place) {
          int left = rtl ? width - x - w : x;
          v.layout(left, y, left + w, y + h);
        }
        x += w + gap;
        line = Math.max(line, h);
      }
      return y + line;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
      int width = MeasureSpec.getSize(widthSpec);
      for (int i = 0; i < getChildCount(); i++)
        getChildAt(i).measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
      setMeasuredDimension(width, arrange(width, false));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
      arrange(r - l, true);
    }
  }
}
