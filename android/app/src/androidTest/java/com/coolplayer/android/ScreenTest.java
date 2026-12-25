package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.*;
import android.view.*;
import android.widget.TextView;
import java.util.function.*;

/** Shared by the regressions that work through the real screens. */
abstract class ScreenTest extends Instrumentation {
  int checks;
  MainActivity a;

  abstract void body() throws Exception;

  /** Runs whether the test passed or not. */
  void clean() throws Exception {}

  void check(boolean ok, String message) {
    checks++;
    if (!ok) throw new AssertionError(message);
  }

  @Override public void runOnMainSync(Runnable work) {
    Throwable[] failure = {null};
    super.runOnMainSync(() -> {
      try { work.run(); } catch (Throwable error) { failure[0] = error; }
    });
    if (failure[0] != null) throw new AssertionError(failure[0]);
  }

  void await(BooleanSupplier ready, String what) {
    long end = SystemClock.uptimeMillis() + 9000;
    boolean[] done = {false};
    while (SystemClock.uptimeMillis() < end) {
      runOnMainSync(() -> done[0] = ready.getAsBoolean());
      if (done[0]) return;
      SystemClock.sleep(20);
    }
    throw new AssertionError("timeout: " + what);
  }

  static View find(View v, Predicate<View> wanted) {
    if (v == null || v.getVisibility() != View.VISIBLE) return null;
    if (wanted.test(v)) return v;
    if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
      View hit = find(((ViewGroup) v).getChildAt(i), wanted);
      if (hit != null) return hit;
    }
    return null;
  }

  static Predicate<View> says(String words) {
    return v -> v instanceof TextView && ((TextView) v).getText().toString().contains(words);
  }

  /** The front-most sheet, or the page below when there is none. */
  View front() {
    SheetDialog sheet = SheetDialog.top(a);
    return sheet == null ? a.screenHost : sheet.getWindow().getDecorView();
  }

  View seen(String words) { return find(front(), says(words)); }

  void press(String words) {
    View v = find(front(), x -> x instanceof TextView && x.hasOnClickListeners() && ((TextView) x).getText().toString().equals(words));
    if (v == null) v = find(front(), x -> x instanceof TextView && ((TextView) x).getText().toString().equals(words));
    if (v == null) v = seen(words);
    if (v == null) throw new AssertionError("not on screen: " + words);
    while (v != null && !v.hasOnClickListeners()) v = v.getParent() instanceof View ? (View) v.getParent() : null;
    // performClick() also works on a control that a finger cannot press.
    if (v != null && !v.isEnabled()) throw new AssertionError("switched off: " + words);
    if (v == null) throw new AssertionError("not a button: " + words);
    v.performClick();
  }

  void closeSheets() {
    for (SheetDialog top = SheetDialog.top(a); top != null; top = SheetDialog.top(a)) top.dismiss();
  }

  @Override public void onCreate(Bundle arguments) {
    super.onCreate(arguments);
    start();
  }

  @Override public void onStart() {
    Bundle report = new Bundle();
    int result = -1;
    try {
      getTargetContext().getSharedPreferences("settings", 0).edit().putBoolean("spotlightGuideSeen", true)
          .putString("language", "ko").commit();
      a = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      await(() -> a.player != null && a.library != null && !a.library.tracks.isEmpty() && PlayQueue.player() != null, "service");
      body();
      report.putString("result", "PASS " + checks);
    } catch (Throwable error) {
      result = 1;
      report.putString("result", "FAIL " + android.util.Log.getStackTraceString(error));
    }
    try {
      clean();
    } catch (Throwable error) {
      if (result != 1) report.putString("result", "FAIL cleaning up " + android.util.Log.getStackTraceString(error));
      result = 1;
    }
    finish(result, report);
  }
}
