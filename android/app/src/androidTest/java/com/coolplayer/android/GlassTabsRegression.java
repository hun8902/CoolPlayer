package com.coolplayer.android;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.*;
import android.view.*;
import java.util.function.BooleanSupplier;

/** Tab bar gestures and the sliding pages, including interruptions. */
public final class GlassTabsRegression extends Instrumentation {
  private int checks;
  private MainActivity a;

  private void check(boolean ok, String message) {
    checks++;
    if (!ok) throw new AssertionError(message);
  }

  /** Brings a failed check back from the main thread, where it would look like a crash of the app. */
  @Override public void runOnMainSync(Runnable work) {
    Throwable[] failure = {null};
    super.runOnMainSync(() -> {
      try { work.run(); } catch (Throwable error) { failure[0] = error; }
    });
    if (failure[0] != null) throw new AssertionError(failure[0]);
  }

  private void await(BooleanSupplier ready, String what) {
    long end = SystemClock.uptimeMillis() + 8000;
    boolean[] done = {false};
    while (SystemClock.uptimeMillis() < end) {
      runOnMainSync(() -> done[0] = ready.getAsBoolean());
      if (done[0]) return;
      SystemClock.sleep(16);
    }
    throw new AssertionError("timeout: " + what);
  }

  private void settled(String tab) {
    await(() -> a.frame != null && a.frame.getWidth() > 0 && a.frame.scene.leaving == null
        && a.screenTransition == null && a.screenHost.getChildCount() == 1, "settle " + tab);
    runOnMainSync(() -> {
      check(a.tab.equals(tab), "selected " + a.tab + " instead of " + tab);
      check(a.frame.scene.getChildCount() == 1 && a.frame.scene.page == a.body, "one page left: " + tab);
      check(a.body.getTranslationX() == 0 && a.body.getTranslationY() == 0 && a.body.getAlpha() == 1,
          "page at rest: " + tab);
      check(a.tabs.getChildAt(MainActivity.TABS.indexOf(tab)).isSelected(), "tab marked: " + tab);
    });
  }

  private void touch(int action, float at) {
    runOnMainSync(() -> {
      long now = SystemClock.uptimeMillis();
      boolean rail = a.tabs.rail;
      MotionEvent event = MotionEvent.obtain(now, now, action,
          rail ? a.tabs.getWidth() / 2f : at, rail ? at : a.tabs.getHeight() / 2f, 0);
      a.tabs.dispatchTouchEvent(event);
      event.recycle();
    });
  }

  private float centre(int index) {
    View tab = a.tabs.getChildAt(index);
    return a.tabs.rail ? (tab.getTop() + tab.getBottom()) / 2f : (tab.getLeft() + tab.getRight()) / 2f;
  }

  @Override public void onCreate(Bundle arguments) {
    super.onCreate(arguments);
    start();
  }

  @Override public void onStart() {
    Bundle report = new Bundle();
    try {
      a = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      await(() -> a.library != null && a.player != null && a.hasWindowFocus(), "activity");
      runOnMainSync(() -> {
        a.now = a.fullLyrics = false;
        a.pages.inTools = a.pages.inLyrics = false;
        a.tab = "곡";
        a.query = a.albumFilter = a.playlistFilter = "";
        a.render();
      });
      settled("곡");

      GlassTabBar bar = a.tabs;
      for (String tab : MainActivity.TABS) {
        runOnMainSync(() -> a.tabs.getChildAt(MainActivity.TABS.indexOf(tab)).performClick());
        settled(tab);
      }
      check(bar == a.tabs, "bar survives tab changes");

      // From every tab to every other one, looked at while the pages move. This order takes each of the
      // twenty steps once.
      float rise = 28 * a.getResources().getDisplayMetrics().density;
      runOnMainSync(() -> a.tabs.getChildAt(0).performClick());
      settled("곡");
      int from = 0;
      for (int to : new int[] {1, 2, 3, 4, 0, 2, 4, 1, 3, 0, 3, 1, 4, 2, 0, 4, 3, 2, 1, 0}) {
        String pair = MainActivity.TABS.get(from) + " → " + MainActivity.TABS.get(to);
        runOnMainSync(() -> a.tabs.getChildAt(to).performClick());
        boolean[] moving = {true};
        int[] frames = {0};
        for (long end = SystemClock.uptimeMillis() + 4000; moving[0] && SystemClock.uptimeMillis() < end;) {
          runOnMainSync(() -> {
            View in = a.frame.scene.page, out = a.frame.scene.leaving;
            moving[0] = out != null;
            if (out == null) return;
            frames[0]++;
            boolean rail = a.tabs.rail;
            // Across the screen a page would pass under the rail and out through the margin beside it.
            if (rail && (in.getTranslationX() != 0 || out.getTranslationX() != 0))
              throw new AssertionError("beside the rail a page leaves its pane: " + pair);
            if (!rail && (in.getTranslationY() != 0 || out.getTranslationY() != 0))
              throw new AssertionError("under the bar a page moves up or down: " + pair);
            float left = rail ? Math.abs(in.getTranslationY()) / rise : Math.abs(in.getTranslationX()) / in.getWidth();
            // The spring's last stretch is slow: an edge of the old page still showing there hangs at the side.
            if (left < (rail ? .6f : .25f) && out.getAlpha() != 0)
              throw new AssertionError("the page going out is still showing near the end: " + pair + " " + left + " " + out.getAlpha());
          });
          SystemClock.sleep(6);
        }
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) check(frames[0] > 3, "pages move: " + pair + " " + frames[0]);
        settled(MainActivity.TABS.get(to));
        from = to;
      }

      // Faster than any page can finish.
      for (int index : new int[] {0, 4, 1, 3, 2, 0, 3})
        runOnMainSync(() -> a.tabs.getChildAt(index).performClick());
      settled("목록");

      runOnMainSync(() -> {
        a.tabs.getChildAt(1).performClick();
        View old = a.frame.scene.leaving;
        a.render();
        if (android.animation.ValueAnimator.areAnimatorsEnabled())
          check(old != null && a.frame.scene.leaving == old, "refresh keeps the slide going");
      });
      settled("앨범");

      runOnMainSync(() -> {
        a.tabs.getChildAt(0).performClick();
        a.now = true;
        a.render();
        check(a.frame == null, "player has no tab frame");
      });
      SystemClock.sleep(120);
      runOnMainSync(a::leavePlayerPane);
      settled("곡");

      touch(MotionEvent.ACTION_DOWN, centre(0));
      for (int step = 1; step <= 8; step++) {
        touch(MotionEvent.ACTION_MOVE, centre(0) + (centre(3) - centre(0)) * step / 8);
        SystemClock.sleep(16);
      }
      check(a.tab.equals("곡"), "page waits for the finger");
      touch(MotionEvent.ACTION_UP, centre(3));
      settled("목록");
      touch(MotionEvent.ACTION_DOWN, centre(4));
      touch(MotionEvent.ACTION_CANCEL, centre(4));
      SystemClock.sleep(80);
      settled("목록");
      touch(MotionEvent.ACTION_DOWN, centre(0));
      touch(MotionEvent.ACTION_UP, centre(0));
      settled("곡");

      runOnMainSync(() -> a.list.setSelection(a.list.getCount() - 1));
      waitForIdleSync();
      runOnMainSync(() -> {
        View last = a.list.getChildAt(a.list.getChildCount() - 1);
        int[] row = new int[2], dock = new int[2];
        last.getLocationInWindow(row);
        a.mini.getLocationInWindow(dock);
        check(a.list.getLastVisiblePosition() == a.list.getCount() - 1
            && row[1] + last.getHeight() <= dock[1], "last song clears the floating player");
      });
      report.putString(REPORT_KEY_STREAMRESULT, "PASS " + checks + " checks; tabs, every pair of tabs, drag, slide interruptions\n");
      finish(Activity.RESULT_OK, report);
    } catch (Throwable error) {
      report.putString(REPORT_KEY_STREAMRESULT, "FAIL " + android.util.Log.getStackTraceString(error));
      finish(Activity.RESULT_CANCELED, report);
    }
  }
}
