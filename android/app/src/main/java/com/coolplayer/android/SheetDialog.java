package com.coolplayer.android;

import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Shared presentation for every in-app menu, choice, editor and confirmation. */
final class SheetDialog extends Dialog {
  final MainActivity a;
  final Builder spec;
  boolean dismissing;
  static final Set<SheetDialog> open = Collections.newSetFromMap(new WeakHashMap<SheetDialog, Boolean>());
  private long shown;

  static SheetDialog top(MainActivity activity) {
    SheetDialog top = null;
    for (SheetDialog d : open) if (d.a == activity && d.isShowing() && (top == null || d.shown > top.shown)) top = d;
    return top;
  }

  static void resizeOpen(MainActivity activity) {
    for (SheetDialog dialog : new ArrayList<>(open)) if (dialog.a == activity && dialog.isShowing()) {
      Window w = dialog.getWindow();
      if (w != null) {
        w.setLayout(activity.expanded() ? activity.dp(520) : WindowManager.LayoutParams.MATCH_PARENT,
            dialog.spec.flexible ? (int)(activity.getResources().getDisplayMetrics().heightPixels * .86) : WindowManager.LayoutParams.WRAP_CONTENT);
        w.setGravity(activity.expanded() ? Gravity.CENTER : Gravity.BOTTOM);
        w.getDecorView().requestLayout();
      }
    }
  }

  SheetDialog(Builder b) {
    super(b.a);
    a = b.a;
    spec = b;
  }

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    requestWindowFeature(Window.FEATURE_NO_TITLE);
    LinearLayout surface =
        new LinearLayout(a) {
          @Override
          protected void onMeasure(int w, int h) {
            int maximum = (int) (a.getResources().getDisplayMetrics().heightPixels * .86);
            super.onMeasure(
                w,
                MeasureSpec.makeMeasureSpec(
                    Math.min(MeasureSpec.getSize(h), maximum),
                    spec.flexible ? MeasureSpec.EXACTLY : MeasureSpec.AT_MOST));
          }
        };
    surface.setOrientation(LinearLayout.VERTICAL);
    surface.setPadding(a.dp(20), a.dp(10), a.dp(20), a.dp(12));
    surface.setBackground(a.shape(a.darkTheme ? 0xff1c1c1e : 0xfff2f2f7, 28));
    surface.setClipToOutline(true);
    TextView handle = a.text("", 1, a.muted);
    handle.setBackground(a.shape(a.muted, 2));
    LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(a.dp(32), a.dp(4));
    hp.gravity = Gravity.CENTER;
    hp.bottomMargin = a.dp(6);
    surface.addView(handle, hp);
    LinearLayout header = a.row();
    TextView title = a.text(spec.title == null ? "Cool Player" : spec.title, 18, a.ink);
    title.setTypeface(null, Typeface.BOLD);
    title.setMaxLines(2);
    header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    View close = a.icon("close", "닫기", this::cancel);
    close.setBackground(a.shape(a.darkTheme ? 0xff363638 : 0xffe5e5ea, 22));
    header.addView(close, new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));
    surface.addView(header);
    a.space(surface, 8);
    ScrollView scroll = new ScrollView(a);
    scroll.setFillViewport(false);
    // Let the sheet measure the real header and controls, including scaled text.
    LinearLayout content = a.column();
    scroll.addView(content);
    if (!spec.flexible) surface.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));
    if (spec.message != null) {
      TextView message = a.text(spec.message, 15, a.muted);
      message.setLineSpacing(a.dp(3), 1.05f);
      message.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(18));
      (spec.flexible ? surface : content).addView(message);
    }
    if (spec.searchable()) {
      buildPicker(surface);
    } else if (spec.items != null) {
      LinearLayout group = a.column();
      group.setBackground(a.shape(a.darkTheme ? 0xff2c2c2e : Color.WHITE, 18));
      group.setClipToOutline(true);
      for (int i = 0; i < spec.items.length; i++) {
        final int index = i;
        LinearLayout row = itemRow(index);
        group.addView(row);
        if (i < spec.items.length - 1) {
          View divider = new View(a);
          divider.setBackgroundColor(a.darkTheme ? 0xff3a3a3c : 0xffe5e5ea);
          LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, 1);
          line.leftMargin = a.dp(spec.glyphs() == null ? 16 : 50);
          group.addView(divider, line);
        }
      }
      content.addView(group);
    }
    if (spec.view != null) {
      if (spec.view.getParent() instanceof android.view.ViewGroup)
        ((android.view.ViewGroup) spec.view.getParent()).removeView(spec.view);
      style(spec.view);
      if (spec.flexible) surface.addView(spec.view, new LinearLayout.LayoutParams(-1, 0, 1));
      else content.addView(spec.view, 0, new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT));
    }
    LinearLayout buttons = a.column();
    for (Action action : spec.actions) {
      if (action.listener == null
          && (action.label.equals(a.tr("닫기")) || action.label.equals(a.tr("확인")))) continue;
      if (action.listener == null && spec.view == null && spec.items != null
          && spec.actions.size() == 1 && action.label.equals(a.tr("취소"))) continue;
      a.space(buttons, 8);
      TextView b =
          a.button(
              action.label,
              () -> {
                if (action.which == DialogInterface.BUTTON_POSITIVE && !spec.valid.getAsBoolean()) return;
                dismiss();
                if (action.listener != null) action.listener.onClick(this, action.which);
              });
      if (action.which == DialogInterface.BUTTON_POSITIVE) {
        b.setBackground(a.shape(action.destructive ? danger() : a.accent, 24));
        b.setTextColor(a.darkTheme ? 0xff172031 : Color.WHITE);
      } else {
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setTextColor(
            action.label.contains("비우기") || action.label.contains("삭제") ? 0xffff453a : a.accent);
      }
      b.setMinHeight(a.dp(50));
      b.setSingleLine(false);
      buttons.addView(b, new LinearLayout.LayoutParams(-1, -2));
    }
    if (!spec.flexible) content.addView(buttons);
    else surface.addView(buttons);
    SwipeDismissLayout dragHost = new SwipeDismissLayout(a);
    dragHost.setOrientation(LinearLayout.VERTICAL);
    dragHost.close = this::cancel;
    dragHost.addView(surface, new LinearLayout.LayoutParams(-1, -2));
    setContentView(dragHost);
    dragHost.moving = getWindow().getDecorView();
    Window window = getWindow();
    if (window != null) {
      window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
      window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
      window.setDimAmount(.24f);
      if (android.os.Build.VERSION.SDK_INT >= 31) {
        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
        WindowManager.LayoutParams attributes = window.getAttributes();
        attributes.setBlurBehindRadius(a.dp(20));
        window.setAttributes(attributes);
      }
      window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
      if (android.os.Build.VERSION.SDK_INT < 35) window.setNavigationBarColor(a.bg);
      window.setGravity(a.expanded() ? Gravity.CENTER : Gravity.BOTTOM);
    }
    setCancelable(true);
    setCanceledOnTouchOutside(true);
  }

  @Override public boolean dispatchTouchEvent(MotionEvent event) {
    KeyboardDismiss.outside(getWindow(), event);
    return super.dispatchTouchEvent(event);
  }

  private int danger() { return a.darkTheme ? 0xffff9089 : 0xffb62427; }

  private static boolean destructive(String label) {
    return label.endsWith("삭제") || label.endsWith("비우기") || label.endsWith("제거");
  }

  private LinearLayout itemRow(int index) {
    LinearLayout row = a.row();
    row.setPadding(a.dp(16), a.dp(8), a.dp(12), a.dp(8));
    row.setMinimumHeight(a.dp(48));
    String label = spec.originalItems[index];
    String[] glyphs = spec.glyphs();
    int color = !spec.single && destructive(label) ? danger() : a.accent;
    android.widget.ImageView glyph = new android.widget.ImageView(a);
    glyph.setImageDrawable(new PlayerGlyph(glyphs == null ? "info" : glyphs[index], color, a.dp(21)));
    glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(a.dp(22), a.dp(22));
    iconParams.rightMargin = a.dp(12);
    if (glyphs != null) row.addView(glyph, iconParams);
    if (spec.single) row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
    TextView text = a.text(spec.items[index], 15, color == a.accent ? a.ink : color);
    text.setIncludeFontPadding(true);
    if (spec.single) {
      text.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
      text.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
      text.setTextAlignment(View.TEXT_ALIGNMENT_GRAVITY);
    }
    row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
    TextView mark =
        a.text(
            spec.selected == index ? "✓" : spec.navigation ? "›" : "",
            16,
            spec.selected == index ? a.accent : a.muted);
    row.addView(mark);
    row.setBackground(
        new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x227788aa),
            null,
            a.shape(Color.WHITE, 12)));
    row.setSelected(spec.selected == index);
    row.setClickable(true);
    row.setFocusable(true);
    row.setOnClickListener(
        v -> {
          if (!spec.single) dismiss();
          if (spec.select != null) spec.select.onClick(this, index);
        });
    return row;
  }

  // Filter by original index. Duplicate names and translated labels must never change the target.
  private void buildPicker(LinearLayout parent) {
    ListView list = new ListView(a);
    list.setBackground(a.shape(a.darkTheme ? 0xff2c2c2e : Color.WHITE, 18));
    list.setClipToOutline(true);
    ArrayList<Integer> indices = new ArrayList<>();
    String[] keys = new String[spec.items.length];
    for (int i = 0; i < keys.length; i++) {
      indices.add(i);
      keys[i] = Studio.compact(spec.items[i] + " " + spec.originalItems[i]);
    }
    BaseAdapter adapter = new BaseAdapter() {
      public int getCount() { return indices.size(); }
      public Integer getItem(int position) { return indices.get(position); }
      public long getItemId(int position) { return getItem(position); }
      public View getView(int position, View old, ViewGroup container) {
        return itemRow(getItem(position));
      }
    };
    list.setItemsCanFocus(true);
    list.setAdapter(adapter);
    TextView empty = a.text("검색 결과 없음", 15, a.muted);
    empty.setGravity(Gravity.CENTER);
    empty.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    parent.setFocusableInTouchMode(true);
    parent.requestFocus();
    a.pages.search(parent, "목록에서 검색", "", value -> {
      String term = Studio.compact(value);
      indices.clear();
      for (int i = 0; i < keys.length; i++) if (keys[i].contains(term)) indices.add(i);
      adapter.notifyDataSetChanged();
      list.setSelection(term.isEmpty() ? Math.max(0, spec.selected) : 0);
    });
    a.space(parent, 8);
    parent.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    parent.addView(empty, new LinearLayout.LayoutParams(-1, 0, 1));
    list.setEmptyView(empty);
    list.setSelection(Math.max(0, spec.selected));
    style(list);
  }

  void style(View v) {
    if (v instanceof ListView) {
      v.setOnTouchListener(
          (view, event) -> {
            view.getParent()
                .requestDisallowInterceptTouchEvent(
                    view.canScrollVertically(-1) && event.getAction() != MotionEvent.ACTION_UP
                        && event.getAction() != MotionEvent.ACTION_CANCEL);
            return false;
          });
    }
    if ("search-field".equals(v.getTag())) {
      // It already sits in a box with its own icon.
    } else if (v instanceof EditText) {
      EditText e = (EditText) v;
      e.setTextColor(a.ink);
      e.setHintTextColor(a.muted);
      e.setTextSize(15);
      e.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
      android.graphics.drawable.GradientDrawable field = a.shape(a.card, 12);
      field.setStroke(a.dp(1), a.muted);
      e.setBackground(field);
      e.setMinHeight(a.dp(52));
    } else if (v instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) v;
      for (int i = 0; i < group.getChildCount(); i++) style(group.getChildAt(i));
    }
  }

  @Override
  public void show() {
    dismissing = false;
    super.show();
    shown = System.nanoTime();
    open.add(this);
    Window w = getWindow();
    if (w != null) {
      w.setLayout(
          a.expanded() ? a.dp(520) : WindowManager.LayoutParams.MATCH_PARENT,
          spec.flexible ? (int) (a.getResources().getDisplayMetrics().heightPixels * .86)
              : WindowManager.LayoutParams.WRAP_CONTENT);
      if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
        View content = w.getDecorView();
        content.animate().cancel();
        content.setTranslationY(a.dp(a.expanded() ? 16 : 56));
        content.setScaleX(.97f);
        content.setScaleY(.97f);
        content.setAlpha(0);
        content
            .animate()
            .translationY(0)
            .scaleX(1)
            .scaleY(1)
            .alpha(1)
            .setDuration(320)
            .setInterpolator(new android.view.animation.PathInterpolator(.22f, .75f, .18f, 1))
            .start();
      }
    }
  }

  @Override
  public void cancel() {
    if (spec.guard == null) {
      super.cancel();
      return;
    }
    getWindow().getDecorView().animate().translationY(0).setDuration(220).start();
    spec.guard.run();
  }

  @Override
  public void dismiss() {
    Window window = getWindow();
    if (window != null) window.getDecorView().animate().cancel();
    dismissing = false;
    open.remove(this);
    super.dismiss();
    a.undo.closed(this);
  }

  static class Action {
    String label;
    boolean destructive;
    int which;
    DialogInterface.OnClickListener listener;

    Action(String l, int w, DialogInterface.OnClickListener c) {
      label = l;
      which = w;
      listener = c;
    }
  }

  static SheetDialog loading(MainActivity a, String title, String detail) {
    LinearLayout box = a.row();
    ProgressBar bar = new ProgressBar(a);
    box.addView(bar, new LinearLayout.LayoutParams(a.dp(26), a.dp(26)));
    TextView message = a.text(a.tr(detail), 15, a.ink);
    message.setPadding(a.dp(12), a.dp(12), 0, a.dp(16));
    box.addView(message, new LinearLayout.LayoutParams(0, -2, 1));
    return new Builder(a).setTitle(title).setView(box).show();
  }

  static String menuIcon(String label) {
    if (destructive(label)) return label.endsWith("제거") ? "remove" : "trash";
    if (label.contains("위상") || label.contains("레벨")) return "wave";
    if (label.startsWith("＋") || label.startsWith("새 ") || label.endsWith("추가")) return "add";
    if (label.contains("위로")) return "up";
    if (label.contains("아래로")) return "down";
    if (label.contains("셔플") || label.contains("섞기")) return "shuffle";
    if (label.contains("북마크") || label.contains("책갈피")) return "bookmark";
    if (label.contains("속도") || label.contains("배속")) return "speed";
    if (label.contains("기록") || label.contains("통계") || label.contains("최근")) return "history";
    if (label.contains("잠금") || label.contains("비공개")) return "lock";
    if (label.contains("서버") || label.contains("연결") || label.contains("공유")) return "link";
    if (label.contains("백업") || label.contains("보내기")) return "export";
    if (label.contains("시각") || label.contains("알람") || label.endsWith("분")) return "clock";
    if (label.contains("음량") || label.contains("효과") || label.contains("음높이")) return "wave";
    if (label.endsWith("순") || label.contains("순서")) return "sort";
    if (label.endsWith("재생")) return "play";
    if (label.contains("기기에서") || label.contains("끊긴 파일")) return "search";
    if (label.contains("보관함 정리")) return "tools";
    if (label.contains("폴더") || label.contains("저장공간 / ")) return "folder";
    if (label.contains("앨범별")) return "album";
    if (label.contains("동영상")) return "play";
    if (label.contains("이퀄라이저") || label.contains("밴드") || label.contains("음색")) return "eq";
    if (label.contains("구간 반복")) return "repeat";
    if (label.contains("다음에 재생")) return "next";
    if (label.contains("제거")) return "remove";
    if (label.contains("재생목록")) return "playlist";
    if (label.contains("대기열")) return "queue";
    if (label.contains("앨범아트")) return "album";
    if (label.contains("삭제") || label.contains("비우기")) return "trash";
    if (label.contains("검색")) return "search";
    if (label.contains("내보내기")) return "export";
    if (label.contains("편집") || label.contains("이름")) return "edit";
    if (label.contains("타이밍") || label.contains("타이머")) return "clock";
    if (label.contains("글자")) return "font";
    if (label.contains("파일") || label.contains("폴더")) return "folder";
    if (label.contains("가져") || label.contains("업데이트")) return "download";
    if (label.contains("즐겨")) return "heart";
    if (label.contains("앨범")) return "album";
    if (label.contains("가사")) return "lyrics";
    if (label.contains("설정") || label.contains("테마")) return "settings";
    if (label.contains("라이선스") || label.contains("저작권") || label.contains("정보")) return "info";
    if (label.contains("재생") || label.contains("플레이어") || label.contains("체험")) return "music";
    return "list";
  }

  static class Builder {
    final MainActivity a;
    String title, message;
    View view;
    String[] items, originalItems, icons;
    boolean single, flexible, navigation;
    int selected = -1;
    DialogInterface.OnClickListener select;
    final ArrayList<Action> actions = new ArrayList<>();

    java.util.function.BooleanSupplier valid = () -> true;
    Runnable guard;

    /** Asks first when the sheet is swiped, tapped or closed away. */
    Builder guard(Runnable ask) {
      guard = ask;
      return this;
    }

    Builder validate(java.util.function.BooleanSupplier check) {
      valid = check;
      return this;
    }

    boolean searchable() {
      return items != null && items.length > 8 && view == null && (message == null || message.length() <= 100);
    }

    Builder(MainActivity a) {
      this.a = a;
    }

    Builder setTitle(String s) {
      title = a.tr(s);
      return this;
    }

    Builder setMessage(String s) {
      message = a.tr(s);
      return this;
    }

    Builder setView(View v) {
      view = v;
      return this;
    }

    Builder setFlexibleView(View v) {
      view = v;
      flexible = true;
      return this;
    }

    Builder setItems(String[] s, DialogInterface.OnClickListener listener) {
      originalItems = s.clone();
      items = s.clone();
      for (int i = 0; i < items.length; i++) items[i] = a.tr(items[i]);
      select = listener;
      return this;
    }

    Builder setIcons(String... names) {
      icons = names;
      return this;
    }

    /** Signs only where each one says something: not for names, and not the same one on every row. */
    String[] glyphs() {
      if (single || items == null) return null;
      if (icons != null) return icons;
      String[] out = new String[originalItems.length];
      for (int i = 0; i < out.length; i++) {
        out[i] = menuIcon(originalItems[i]);
        if (out[i].equals("list")) return null;
      }
      if (out.length > 2 && new HashSet<>(Arrays.asList(out)).size() == 1) return null;
      return icons = out;
    }

    Builder setNavigationItems(String[] s, DialogInterface.OnClickListener listener) {
      navigation = true;
      return setItems(s, listener);
    }

    Builder setSingleChoiceItems(String[] s, int choice, DialogInterface.OnClickListener listener) {
      originalItems = s.clone();
      items = s.clone();
      for (int i = 0; i < items.length; i++) items[i] = a.tr(items[i]);
      selected = choice;
      single = true;
      select = listener;
      return this;
    }

    Builder setPositiveButton(String s, DialogInterface.OnClickListener listener) {
      Action action = new Action(a.tr(s), DialogInterface.BUTTON_POSITIVE, listener);
      action.destructive = destructive(s);
      actions.add(action);
      return this;
    }

    Builder setNegativeButton(String s, DialogInterface.OnClickListener listener) {
      actions.add(new Action(a.tr(s), DialogInterface.BUTTON_NEGATIVE, listener));
      return this;
    }

    Builder setNeutralButton(String s, DialogInterface.OnClickListener listener) {
      actions.add(new Action(a.tr(s), DialogInterface.BUTTON_NEUTRAL, listener));
      return this;
    }

    SheetDialog create() {
      if (searchable()) flexible = true;
      return new SheetDialog(this);
    }

    SheetDialog show() {
      SheetDialog d = create();
      d.show();
      return d;
    }
  }
}
