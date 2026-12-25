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
  private Handler copier;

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

  /** The screen's own pixels down the middle of the margin between the rail and the pane. */
  private int[] margin() throws Exception {
    int[] at = new int[4];
    runOnMainSync(() -> {
      int[] place = new int[2];
      a.frame.getLocationInWindow(place);
      at[0] = place[0] + (a.tabs.getRight() + a.frame.scene.page.getLeft()) / 2;
      at[1] = place[1] + a.tabs.getTop();
      at[2] = place[1] + a.tabs.getBottom();
    });
    android.graphics.Bitmap strip = android.graphics.Bitmap.createBitmap(1, at[2] - at[1], android.graphics.Bitmap.Config.ARGB_8888);
    java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
    PixelCopy.request(a.getWindow(), new android.graphics.Rect(at[0], at[1], at[0] + 1, at[2]), strip,
        result -> { at[3] = result; done.countDown(); }, copier);
    if (!done.await(3, java.util.concurrent.TimeUnit.SECONDS) || at[3] != PixelCopy.SUCCESS) return new int[0];
    int[] pixels = new int[strip.getHeight()];
    strip.getPixels(pixels, 0, 1, 0, 0, 1, pixels.length);
    return pixels;
  }

  private static int apart(int a, int b) {
    return Math.max(Math.abs((a >> 16 & 255) - (b >> 16 & 255)),
        Math.max(Math.abs((a >> 8 & 255) - (b >> 8 & 255)), Math.abs((a & 255) - (b & 255))));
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
    HandlerThread copies = new HandlerThread("copies");
    copies.start();
    copier = new Handler(copies.getLooper());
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
      runOnMainSync(() -> a.tabs.getChildAt(0).performClick());
      settled("곡");
      int[] resting = a.tabs.rail ? margin() : null;
      int looked = 0, from = 0;
      for (int to : new int[] {1, 2, 3, 4, 0, 2, 4, 1, 3, 0, 3, 1, 4, 2, 0, 4, 3, 2, 1, 0}) {
        String pair = MainActivity.TABS.get(from) + " → " + MainActivity.TABS.get(to);
        runOnMainSync(() -> a.tabs.getChildAt(to).performClick());
        boolean[] moving = {true}, midway = {false};
        int[] frames = {0};
        float[] furthest = {0};
        for (long end = SystemClock.uptimeMillis() + 4000; moving[0] && SystemClock.uptimeMillis() < end;) {
          runOnMainSync(() -> {
            View in = a.frame.scene.page, out = a.frame.scene.leaving;
            moving[0] = out != null;
            if (out == null) return;
            frames[0]++;
            if (in.getTranslationY() != 0 || out.getTranslationY() != 0 || in.getAlpha() != 1 || out.getAlpha() != 1)
              throw new AssertionError("pages move sideways and stay solid: " + pair);
            float left = Math.abs(in.getTranslationX()) / in.getWidth();
            furthest[0] = Math.max(furthest[0], left);
            midway[0] = left > .2f && left < .9f;
            // How much of the old page is still inside the pane.
            float showing = out.getTranslationX() < 0 ? out.getRight() + out.getTranslationX() - in.getLeft()
                : in.getRight() - out.getLeft() - out.getTranslationX();
            // The spring's last stretch is slow: an edge of the old page still showing there hangs at the side.
            if (left < .12f && showing > 0)
              throw new AssertionError("the page going out is still showing near the end: " + pair + " " + left + " " + showing);
          });
          // Beside the rail nothing of a moving page may show in the margin between rail and pane.
          if (resting != null && midway[0]) {
            int[] now = margin();
            boolean[] still = {false};
            runOnMainSync(() -> still[0] = a.frame.scene.leaving != null);
            if (still[0] && now.length == resting.length) {
              looked++;
              for (int i = 0; i < now.length; i++)
                if (apart(now[i], resting[i]) > 10)
                  throw new AssertionError("a moving page shows beside the rail: " + pair + " row " + i);
            }
          }
          SystemClock.sleep(6);
        }
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
          check(frames[0] > 3, "pages move: " + pair + " " + frames[0]);
          check(furthest[0] > .5f, "the new page comes in from the side: " + pair + " " + furthest[0]);
        }
        settled(MainActivity.TABS.get(to));
        from = to;
      }
      if (resting != null && android.animation.ValueAnimator.areAnimatorsEnabled())
        check(looked >= 10, "margin beside the rail looked at while pages moved: " + looked);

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
