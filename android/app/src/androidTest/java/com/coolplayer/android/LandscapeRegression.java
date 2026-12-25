package com.coolplayer.android;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.*;
import android.view.*;
import java.util.function.BooleanSupplier;

/** A phone on its side: the list and the lyrics keep most of the short screen, and the tabs stay where they are. */
public final class LandscapeRegression extends Instrumentation {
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

  private boolean soon(BooleanSupplier ready, long within) {
    boolean[] done = {false};
    for (long end = SystemClock.uptimeMillis() + within; SystemClock.uptimeMillis() < end; SystemClock.sleep(16)) {
      runOnMainSync(() -> done[0] = ready.getAsBoolean());
      if (done[0]) return true;
    }
    return false;
  }

  private void await(BooleanSupplier ready, String what) {
    if (!soon(ready, 8000)) throw new AssertionError("timeout: " + what);
  }

  private static int top(View view) {
    int[] at = new int[2];
    view.getLocationInWindow(at);
    return at[1];
  }

  /** Shows a library screen and gives where the tabs stand on it. */
  private int tabsAt(String tab, String album, String list) {
    runOnMainSync(() -> {
      a.now = a.fullLyrics = false;
      a.tab = tab;
      a.query = "";
      a.albumFilter = album;
      a.playlistFilter = list;
      a.render();
    });
    String screen = tab + (album.isEmpty() ? "" : " · " + album) + (list.isEmpty() ? "" : " · " + list);
    await(() -> a.frame != null && a.frame.getWidth() > 0 && a.frame.scene.leaving == null
        && a.screenTransition == null && a.screenHost.getChildCount() == 1 && a.tabs.getHeight() > 0, "settle " + screen);
    int[] at = {0};
    runOnMainSync(() -> {
      check(a.lowLibrary && a.tabs.rail, "short, wide layout with the tabs at the side: " + screen);
      check(a.root.indexOfChild(a.frame) >= 0 && top(a.frame) - top(a.root) <= a.root.getPaddingTop() + a.dp(40),
          "no brand row above the page: " + screen);
      at[0] = top(a.tabs);
    });
    return at[0];
  }

  @Override public void onCreate(Bundle arguments) {
    super.onCreate(arguments);
    start();
  }

  @Override public void onStart() {
    Bundle report = new Bundle();
    int[] asked = {ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED};
    try {
      a = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      await(() -> a.library != null && a.player != null && a.hasWindowFocus(), "activity");
      runOnMainSync(() -> {
        asked[0] = a.getRequestedOrientation();
        a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
      });
      if (!soon(a::compactLandscapePlayer, 6000)) {
        // An unfolded screen or a tablet is tall on its side too; this is about the short ones.
        report.putString(REPORT_KEY_STREAMRESULT, "PASS 0 checks; this screen is not short on its side\n");
        finish(Activity.RESULT_OK, report);
        return;
      }
      await(() -> a.root.getHeight() > 0 && a.root.getWidth() > a.root.getHeight(), "landscape layout");

      // The tabs keep their place on every tab and on the pages inside them.
      int rest = tabsAt("곡", "", "");
      for (String tab : MainActivity.TABS) check(tabsAt(tab, "", "") == rest, "tabs keep their place: " + tab);
      String[] album = {""}, list = {""};
      runOnMainSync(() -> {
        if (!a.library.tracks.isEmpty()) album[0] = a.library.tracks.get(0).albumLabel();
        if (!a.library.playlists.isEmpty()) list[0] = a.library.playlists.keySet().iterator().next();
      });
      if (!album[0].isEmpty()) check(tabsAt("앨범", album[0], "") == rest, "tabs keep their place inside an album");
      if (!list[0].isEmpty()) check(tabsAt("목록", "", list[0]) == rest, "tabs keep their place inside a playlist");

      // The song list has most of the height, and whole rows show above the floating player.
      tabsAt("곡", "", "");
      await(() -> a.list != null && a.list.getHeight() > 0 && a.list.getChildCount() > 0 && a.mini != null && a.mini.getHeight() > 0,
          "song list");
      runOnMainSync(() -> {
        int window = a.screenHost.getHeight(), clear = 0;
        check(a.list.getHeight() * 100 >= window * 55, "the list has most of the screen: " + a.list.getHeight() + " of " + window);
        for (int i = 0; i < a.list.getChildCount(); i++) {
          View row = a.list.getChildAt(i);
          if (row.getHeight() > a.dp(40) && top(row) + row.getHeight() <= top(a.mini)) clear++;
        }
        check(a.library.tracks.size() < 2 || clear >= 2, "whole rows above the player: " + clear);
        check(a.findViewById(android.R.id.content).findViewWithTag("guide-add") != null, "the import key is still there");
      });

      // Full lyrics: the words have the height; the keys and the timeline share one line under them.
      runOnMainSync(() -> {
        if (a.current() == null && !a.library.tracks.isEmpty()) a.play(a.library.tracks, 0);
      });
      await(() -> a.current() != null, "a song to show");
      runOnMainSync(a::openFullLyrics);
      await(() -> a.fullLyrics && a.timeline != null && a.timeline.getHeight() > 0 && a.playButton != null
          && a.playButton.getHeight() > 0 && a.screenTransition == null, "full lyrics");
      waitForIdleSync();
      runOnMainSync(() -> {
        int window = a.screenHost.getHeight();
        View words = a.root.getChildAt(2);
        check(words.getHeight() * 100 >= window * 45, "the words have the height: " + words.getHeight() + " of " + window);
        int line = top(a.timeline) + a.timeline.getHeight() / 2;
        check(line > top(a.playButton) && line < top(a.playButton) + a.playButton.getHeight(),
            "the timeline runs beside the keys");
        int[] key = new int[2], bar = new int[2];
        a.playButton.getLocationInWindow(key);
        a.timeline.getLocationInWindow(bar);
        check(bar[0] >= key[0] + a.playButton.getWidth(), "the timeline does not cover the keys");
        check(a.timeline.getWidth() >= a.root.getWidth() / 2, "the timeline keeps its length: " + a.timeline.getWidth());
        check(a.elapsed.isShown() && a.total.isShown(), "both times show");
      });
      runOnMainSync(a::leavePlayerPane);

      report.putString(REPORT_KEY_STREAMRESULT, "PASS " + checks + " checks; tabs in place, list height, full lyrics on a short screen\n");
      finish(Activity.RESULT_OK, report);
    } catch (Throwable error) {
      report.putString(REPORT_KEY_STREAMRESULT, "FAIL " + android.util.Log.getStackTraceString(error));
      finish(Activity.RESULT_CANCELED, report);
    } finally {
      try { runOnMainSync(() -> { a.now = a.fullLyrics = false; a.albumFilter = a.playlistFilter = ""; a.tab = "곡"; a.setRequestedOrientation(asked[0]); a.render(); }); } catch (Throwable ignored) { }
    }
  }
}
