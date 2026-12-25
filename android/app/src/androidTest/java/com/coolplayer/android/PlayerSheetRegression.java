package com.coolplayer.android;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.*;
import android.view.*;
import java.util.function.BooleanSupplier;

/** Opening, closing, dragging and catching the player card. */
public final class PlayerSheetRegression extends Instrumentation {
  private int checks;
  private MainActivity a;
  private long down;

  private void check(boolean ok, String message) {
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

  private void await(BooleanSupplier ready, String what) {
    long end = SystemClock.uptimeMillis() + 8000;
    boolean[] done = {false};
    while (SystemClock.uptimeMillis() < end) {
      runOnMainSync(() -> done[0] = ready.getAsBoolean());
      if (done[0]) return;
      SystemClock.sleep(16);
    }
    String[] state = {""};
    runOnMainSync(() -> state[0] = " now=" + a.now + " moving=" + a.sheet.moving() + " transition=" + (a.screenTransition != null)
        + " frame=" + (a.frame != null) + " leaving=" + (a.frame != null && a.frame.scene.leaving != null));
    throw new AssertionError("timeout: " + what + state[0]);
  }

  private void library(String when) {
    await(() -> !a.now && !a.sheet.moving() && a.screenTransition == null && a.frame != null
        && a.frame.scene.leaving == null && a.frame.getWidth() > 0, "library " + when);
    runOnMainSync(() -> {
      check(a.screenHost.getChildCount() == 1 && a.screenHost.getChildAt(0) == a.root, "only the library is left " + when);
      check(a.root.getScaleX() == 1 && a.root.getForeground() == null && !a.root.getClipToOutline(), "library at rest " + when);
      check(a.miniArt.getAlpha() == 1 && a.mini.isShown(), "bar complete " + when);
      check(a.screenHost.getBackground() == null, "backdrop gone " + when);
    });
  }

  private void player(String when) {
    await(() -> a.now && !a.sheet.moving() && a.screenTransition == null && a.root.getWidth() > 0, "player " + when);
    runOnMainSync(() -> {
      check(a.screenHost.getChildCount() == 2 && a.screenHost.getChildAt(1) == a.root, "library waits below " + when);
      check(a.screenHost.getChildAt(0).getVisibility() == View.INVISIBLE, "library costs nothing " + when);
      check(a.root.getTranslationY() == 0 && a.root.getAlpha() == 1 && !a.root.getClipToOutline(), "card at rest " + when);
      for (int i = 0; i < a.root.getChildCount(); i++)
        check(a.root.getChildAt(i).getAlpha() == 1, "content visible " + when);
      check(a.nowArt == null || a.nowArt.getAlpha() == 1, "cover back in place " + when);
    });
  }

  private long clock, asked;

  private void touch(int action, float y) {
    // A real touch carries the time the finger moved. Stamped when a busy main thread gets to it, a flick
    // would read as a slow drag, so the times follow the pauses this test makes.
    long called = SystemClock.uptimeMillis();
    clock = action == MotionEvent.ACTION_DOWN ? called : clock + Math.max(1, called - asked);
    long at = clock;
    runOnMainSync(() -> {
      if (action == MotionEvent.ACTION_DOWN) down = at;
      // Beside the title, where no control listens.
      MotionEvent event = MotionEvent.obtain(down, at, action, a.screenHost.getWidth() * .3f, y, 0);
      a.screenHost.dispatchTouchEvent(event);
      event.recycle();
    });
    asked = SystemClock.uptimeMillis();
  }

  private void drag(float start, float end, int steps, int pause) {
    touch(MotionEvent.ACTION_DOWN, start);
    for (int i = 1; i <= steps; i++) {
      SystemClock.sleep(pause);
      touch(MotionEvent.ACTION_MOVE, start + (end - start) * i / steps);
    }
  }

  private void open() { runOnMainSync(() -> { a.now = true; a.render(); }); }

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
        a.now = a.fullLyrics = a.showPhoneLyrics = false;
        a.pages.inTools = a.pages.inLyrics = false;
        a.tab = "곡";
        a.query = a.albumFilter = a.playlistFilter = "";
        a.render();
        if (a.current() == null) a.play(a.library.tracks, 0);
      });
      await(() -> a.current() != null, "song");
      runOnMainSync(() -> a.player.pause());
      library("at the start");
      boolean animated = android.animation.ValueAnimator.areAnimatorsEnabled();
      float height = a.screenHost.getHeight(), top = a.dp(90);

      open();
      player("after a tap");
      runOnMainSync(a::navigateBack);
      runOnMainSync(() -> check(!a.now, "back closes at once"));
      library("after back");

      open();
      player("again");
      drag(top, top + height * .1f, 8, 30);
      runOnMainSync(() -> {
        float travelled = a.root.getTranslationY();
        check(travelled > height * .04f && travelled <= height * .1f, "card under the finger: " + travelled);
        check(a.screenHost.getChildAt(0).isShown(), "library behind the card");
      });
      SystemClock.sleep(200);
      touch(MotionEvent.ACTION_MOVE, top + height * .1f);
      touch(MotionEvent.ACTION_UP, top + height * .1f);
      player("after a short pull");

      drag(top, top + height * .3f, 6, 16);
      touch(MotionEvent.ACTION_CANCEL, top + height * .3f);
      player("after a cancelled pull");

      drag(top, top + height * .4f, 10, 20);
      touch(MotionEvent.ACTION_UP, top + height * .4f);
      library("after a long pull");

      open();
      player("before a flick");
      drag(top, top + a.dp(90), 4, 8);
      touch(MotionEvent.ACTION_UP, top + a.dp(90));
      library("after a flick");

      if (animated) {
        open();
        SystemClock.sleep(110);
        float[] caught = {0};
        runOnMainSync(() -> {
          check(a.sheet.moving(), "still opening");
          caught[0] = a.root.getTranslationY();
        });
        float at = Math.min(height - 1, caught[0] + a.dp(60));
        touch(MotionEvent.ACTION_DOWN, at);
        runOnMainSync(() -> caught[0] = a.root.getTranslationY());
        SystemClock.sleep(150);
        runOnMainSync(() -> check(a.root.getTranslationY() == caught[0], "a finger holds the card still"));
        touch(MotionEvent.ACTION_UP, at);
        player("after being held");

        runOnMainSync(a::navigateBack);
        SystemClock.sleep(90);
        open();
        player("after turning round");
        runOnMainSync(() -> { a.navigateBack(); a.tabs.getChildAt(1).performClick(); });
        SystemClock.sleep(60);
        runOnMainSync(() -> a.tabs.getChildAt(0).performClick());
        library("after changing tabs while closing");
        for (int i = 0; i < 7; i++) {
          runOnMainSync(() -> { a.now = !a.now; a.render(); });
          SystemClock.sleep(45);
        }
        player("after rapid changes");
      } else {
        open();
        player("without animation");
      }

      runOnMainSync(a::openFullLyrics);
      player("in full lyrics");
      runOnMainSync(a::navigateBack);
      player("back from full lyrics");
      runOnMainSync(() -> check(!a.fullLyrics, "one step back"));
      runOnMainSync(a::openFullLyrics);
      player("in full lyrics again");
      drag(top * .55f, top * .55f + height * .45f, 10, 16);
      touch(MotionEvent.ACTION_UP, top * .55f + height * .45f);
      library("after pulling full lyrics down");
      runOnMainSync(() -> check(!a.fullLyrics && !a.showPhoneLyrics | a.expanded(), "lyrics closed too"));

      open();
      player("before a new configuration");
      runOnMainSync(() -> a.onConfigurationChanged(a.getResources().getConfiguration()));
      player("after a new configuration");
      drag(top, top + height * .4f, 10, 16);
      touch(MotionEvent.ACTION_UP, top + height * .4f);
      library("after a pull in the new configuration");

      runOnMainSync(() -> a.pages.tools());
      open();
      player("from the tools page");
      runOnMainSync(() -> { a.now = false; a.render(); check(a.pages.inTools, "tools page again"); a.navigateBack(); });
      library("after the tools page");
      report.putString(REPORT_KEY_STREAMRESULT, "PASS " + checks + " checks; open, close, pull, flick, catch, turn round\n");
      finish(Activity.RESULT_OK, report);
    } catch (Throwable error) {
      report.putString(REPORT_KEY_STREAMRESULT, "FAIL " + android.util.Log.getStackTraceString(error));
      finish(Activity.RESULT_CANCELED, report);
    }
  }
}
