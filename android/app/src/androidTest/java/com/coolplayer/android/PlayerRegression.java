package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import androidx.media3.common.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

public final class PlayerRegression extends Instrumentation {
  int count;

  void check(boolean ok, String msg) {
    if (!ok) throw new AssertionError(msg);
    count++;
  }

  @Override
  public void onCreate(Bundle args) {
    super.onCreate(args);
    start();
  }

  void await(BooleanSupplier b, String what) throws Exception {
    AtomicBoolean flag = new AtomicBoolean();
    for (int n = 0; n < 150; n++) {
      runOnMainSync(() -> flag.set(b.getAsBoolean()));
      if (flag.get()) {
        count++;
        return;
      }
      Thread.sleep(100);
    }
    throw new AssertionError(what);
  }

  void gesture(View v, int dx, int dy, long time, boolean cancel) {
    long start = SystemClock.uptimeMillis();
    for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE,
        cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP}) {
      boolean down = action == MotionEvent.ACTION_DOWN;
      MotionEvent e = MotionEvent.obtain(start, start + (down ? 0 : time), action,
          20 + (down ? 0 : dx), 20 + (down ? 0 : dy), 0);
      try {
        v.dispatchTouchEvent(e);
      } finally {
        e.recycle();
      }
    }
  }

  <T extends View> T find(View v, Class<T> type) {
    if (type.isInstance(v)) return type.cast(v);
    if (v instanceof android.view.ViewGroup) {
      android.view.ViewGroup g = (android.view.ViewGroup) v;
      for (int i = 0; i < g.getChildCount(); i++) {
        T hit = find(g.getChildAt(i), type);
        if (hit != null) return hit;
      }
    }
    return null;
  }

  void checkNavigation(MainActivity a) {
    check(MainActivity.matchesSetting("EQ 저음 고음", "고음 eq"), "setting aliases");
    ToolDirectory tools = new ToolDirectory(a.studio);
    for (String key : new String[]{"앨범 삭제", "기기 전체", "저장공간", "중복 파일"})
      check(tools.items.stream().anyMatch(item -> item.matches(key)), "tool " + key);
    a.tab = "곡";
    a.query = "ZZZ-no-match-327";
    a.render();
    check(a.visible.isEmpty(), "empty filtered list");
    a.navigateBack();
    check(a.query.isEmpty() && !a.visible.isEmpty() && !a.isFinishing(), "clear search on back");
    a.tab = "앨범";
    a.render();
    android.widget.GridView grid = find(a.body, android.widget.GridView.class);
    check(grid != null && grid.getCount() > 0, "album grid");
    find(a.body, android.widget.EditText.class).setText("ZZZ-no-match-327");
    check(a.visible.isEmpty() && a.query.equals("ZZZ-no-match-327"), "empty album search");
    a.navigateBack();
    check(a.query.isEmpty() && !a.isFinishing(), "album search back");
    a.tab = "설정";
    a.render();
    find(a.body, android.widget.EditText.class).setText("EQ");
    check("EQ".equals(a.settingsQuery), "settings search");
    android.widget.TextView header = a.body.findViewWithTag("settings-section");
    check(header != null && header.getVisibility() == View.VISIBLE && a.tr("바로가기").contentEquals(header.getText()),
        "EQ belongs to shortcuts");
    find(a.body, android.widget.EditText.class).setText("31밴드");
    check(header.getVisibility() == View.VISIBLE, "EQ alias retains section");
    find(a.body, android.widget.EditText.class).setText("ZZZ-no-setting");
    check(header.getVisibility() == View.GONE, "no orphan shortcut heading");
    a.navigateBack();
    check(a.settingsQuery.isEmpty() && !a.isFinishing(), "settings back");
    a.tab = "곡";
    a.render();
    String[] labels = new String[60];
    for (int i = 0; i < labels.length; i++) labels[i] = "item " + i;
    labels[31] = labels[48] = "same name";
    int[] selected = {-1};
    SheetDialog picker = new SheetDialog.Builder(a).setTitle("picker")
        .setItems(labels, (d, i) -> selected[0] = i).show();
    View root = picker.getWindow().getDecorView();
    android.widget.EditText input = find(root, android.widget.EditText.class);
    android.widget.ListView rows = find(root, android.widget.ListView.class);
    input.setText("no match");
    check(rows.getCount() == 0 && rows.getEmptyView().getVisibility() == View.VISIBLE, "picker empty");
    input.setText("SAME name");
    check(rows.getCount() == 2, "keep duplicates");
    rows.getAdapter().getView(1, null, rows).performClick();
    check(selected[0] == 48 && !picker.isShowing(), "original picker index");
    check(SheetDialog.menuIcon("재생목록만 삭제").equals("trash"), "delete icon");
  }

  @Override
  public void onStart() {
    Bundle report = new Bundle();
    try {
      MainActivity a =
          (MainActivity)
              startActivitySync(
                  new Intent(getTargetContext(), MainActivity.class)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      await(() -> a.library != null && a.player != null, "controller");
      runOnMainSync(
          () -> {
            a.player.setVolume(0);
            a.player.setRepeatMode(Player.REPEAT_MODE_OFF);
            a.player.setShuffleModeEnabled(false);
            // Keep the second demo last even when other tests added videos or chapters.
            a.play(
                java.util.Arrays.asList(
                    a.library.find("cool-player-welcome"),
                    a.library.find("cool-player-experience-morning-blue")),
                0);
            a.now = true;
            a.fullLyrics = false;
            a.showPhoneLyrics = false;
            a.render();
            android.view.ViewGroup tools = (android.view.ViewGroup) a.root.getChildAt(a.root.getChildCount() - 1);
            check(tools.getChildCount() == 3, "three player controls");
            check(a.tr(a.expanded() ? "옆에 가사" : "가사로 전환").contentEquals(tools.getChildAt(0).getContentDescription())
                && a.tr("더보기").contentEquals(tools.getChildAt(1).getContentDescription())
                && a.tr("재생 대기열").contentEquals(tools.getChildAt(2).getContentDescription()),
                "lyrics, more and queue order");
            MainActivity.Actions menu = a.playerActions();
            check(menu.lyricFileTrack == a.current(), "lyrics file action bound to current song");
            check(a.lyricOptions(a.current(), false).entries.containsKey("가사 파일 내보내기"),
                "export is available from full lyrics");
            Set<String> actions = menu.entries.keySet();
            check(menu.icons.keySet().containsAll(actions), "player menu icons");
            for (String group : new HashSet<>(menu.sections.values()))
              check(Collections.frequency(menu.sections.values(), group) <= 4, "compact group " + group);
            for (int i = 0; i < tools.getChildCount(); i++) {
              View key = tools.getChildAt(i);
              check(key instanceof MainActivity.IconControl && ((android.widget.TextView) key).length() == 0
                  && key.isClickable() && key.getContentDescription() != null, "icon-only footer " + i);
            }
            check(tools.getChildAt(0).isLongClickable(), "keep lyric shortcut");
            check(actions.containsAll(Arrays.asList("다른 가사 찾기", "가사 편집", "이퀄라이저",
                "A–B 구간 반복", "재생목록에 추가", "곡 정보", "보관함 가사 관리")), "player actions");
            check(actions.stream().filter(k -> !menu.collapsed.contains(menu.sections.get(k))).count() <= 10,
                "compact first view");
            check(Arrays.asList("다른 가사 찾기", "가사 편집", "이퀄라이저", "재생목록에 추가", "곡 정보")
                .stream().noneMatch(k -> menu.collapsed.contains(menu.sections.get(k))), "direct player actions");
            MainActivity.Actions missing = a.new Actions();
            Library.Track emptySong = a.current().copy();
            emptySong.lyrics = "";
            a.addLyricShortcuts(missing, emptySong);
            check(!a.lyricOptions(emptySong, false).entries.containsKey("가사 파일 내보내기"),
                "do not export empty lyrics");
            check(!missing.entries.containsKey("가사 싱크 조절") && missing.entries.containsKey("가사 찾기"),
                "no time adjustment when no lyrics exist");
            ToolDirectory directory = new ToolDirectory(a.studio);
            check(directory.items.stream().filter(item -> item.matches("EQ")).count() == 1,
                "unified EQ search");
            check(directory.items.stream().anyMatch(item -> item.matches("싱크"))
                && directory.items.stream().anyMatch(item -> item.matches("백업")), "find features");
            check(!SheetDialog.menuIcon("재생목록").equals(SheetDialog.menuIcon("대기열")), "playlist icon");
            check(directory.items.stream().noneMatch(item -> item.icon.isEmpty()), "tool icons");
            check(directory.items.stream().filter(item -> item.group.equals("바로 실행")).count() == 4,
                "four shortcuts");
            String song = a.current().id;
            menu.entries.get("도구 모음").run();
            check(a.pages.inTools && !a.now && a.mini != null, "tools is a page with playback");
            a.lyricTools.home();
            check(a.pages.lyrics.visible() && a.mini != null, "lyrics is a page with playback");
            a.pages.lyrics.filter = LyricData.NONE;
            a.lyricTools.progress();
            check(a.pages.lyrics.progress, "results in page");
            a.navigateBack();
            check(!a.pages.lyrics.progress && a.pages.lyrics.filter.equals(LyricData.NONE), "keep filter");
            a.navigateBack();
            check(a.pages.inTools && !a.pages.inLyrics, "return to tools");
            a.navigateBack();
            check(a.now && !a.pages.active() && song.equals(a.current().id), "return to same song");
            android.view.ViewGroup top = (android.view.ViewGroup) a.root.getChildAt(0);
            View full = top.getChildAt(top.getChildCount()-1);
            check(full instanceof android.widget.TextView &&
                a.tr("전체 가사 보기").contentEquals(((android.widget.TextView) full).getText()), "full lyrics label");
            full.performClick();
            check(a.fullLyrics && a.lyricsPanel != null, "standalone full lyrics");
            a.navigateBack();
            check(a.now && !a.fullLyrics && !a.showPhoneLyrics, "full lyrics to album");
            if (!a.compactLandscapePlayer()) {
              View art = a.nowArt;
              check(art != null && art.isClickable(), "artwork click available");
              gesture(art, 0, a.dp(70), 140, false);
              gesture(art, 0, 0, ViewConfiguration.getLongPressTimeout() + 1L, false);
              gesture(art, 0, 0, 50, true);
              check(!a.showPhoneLyrics, "drag, hold and cancel are not taps");
              gesture(art, 0, 0, 60, false);
              check(a.showPhoneLyrics && a.lyricsPanel != null, "tap art opens lyrics");
              if (!a.expanded()) {
                a.openFullLyrics();
                a.navigateBack();
                check(a.showPhoneLyrics && !a.fullLyrics, "full lyrics restores previous pane");
                android.view.ViewGroup bar = (android.view.ViewGroup) a.root.getChildAt(a.root.getChildCount()-1);
                check(a.tr("앨범아트로 돌아가기").contentEquals(bar.getChildAt(0).getContentDescription()),
                    "visible cover return");
                bar.getChildAt(0).performClick();
                check(a.nowArt != null && !a.showPhoneLyrics, "lyrics control to cover");
                a.nowArt.performClick();
                a.navigateBack();
                check(a.now && !a.showPhoneLyrics && a.nowArt != null, "back restores cover");
              }
              if (a.expanded()) {
                art.performClick();
                check(a.showPhoneLyrics && a.nowArt == art, "wide art keeps lyrics visible");
              }
            }
            a.fullLyrics = true;
            a.render();
          });
      await(() -> a.player.isPlaying(), "playing");
      runOnMainSync(
          () -> {
            a.artworkTrackId = a.current().id;
            a.lyricTrackId = a.current().id;
            a.exportTrackId = a.current().id;
            Bundle b = new Bundle();
            callActivityOnSaveInstanceState(a, b);
            check(
                b.getString("exportTrackId").equals(a.current().id)
                    && b.getString("artworkTrackId").equals(a.current().id)
                    && b.getString("lyricTrackId").equals(a.current().id),
                "pending picker identity");
            check(a.timeline != null && a.lyricsPanel != null, "full lyrics");
            a.fullLyrics = false;
            a.showPhoneLyrics = false;
            a.render();
            if (a.compactLandscapePlayer()) a.player.seekToNextMediaItem();
            else {
              gesture(a.nowArt, -a.dp(90), 0, 150, false);
              check(!a.showPhoneLyrics, "swipe does not open lyrics");
            }
          });
      await(
          () ->
              a.current() != null
                  && a.current().id.equals("cool-player-experience-morning-blue")
                  && a.player.getDuration() > 1000
                  && a.player.isPlaying(),
          "next");
      await(() -> a.now && a.nowTitle != null && a.nowTitle.isAttachedToWindow()
          && a.current().title.contentEquals(a.nowTitle.getText()), "open player shows the next song");
      runOnMainSync(() -> a.player.seekToPreviousMediaItem());
      runOnMainSync(() -> check(a.current() != null && !a.current().id.equals("cool-player-experience-morning-blue"),
          "a song asked for here is known at once"));
      await(() -> a.nowTitle != null && a.nowTitle.isAttachedToWindow()
          && a.current().title.contentEquals(a.nowTitle.getText())
          && !"Morning Blue".contentEquals(a.nowTitle.getText()), "open player shows the song gone back to");
      runOnMainSync(() -> a.player.seekToNextMediaItem());
      await(() -> a.current().id.equals("cool-player-experience-morning-blue") && a.player.getDuration() > 1000
          && a.player.isPlaying() && "Morning Blue".contentEquals(a.nowTitle.getText()), "and forward again");
      runOnMainSync(() -> a.player.seekTo(a.player.getDuration() - 240));
      await(() -> a.player.getPlaybackState() == Player.STATE_ENDED, "track ended");
      runOnMainSync(a::toggle);
      await(
          () -> a.player.isPlaying() && a.player.getCurrentPosition() < 5000, "single tap restart");
      runOnMainSync(
          () -> {
            a.toggle();
            a.fullLyrics = false;
            a.render();
            a.now = false;
            a.render();
            check(a.mini != null, "mini controls");
            SharedPreferences jobs = LyricJob.prefs(a);
            boolean original = jobs.getBoolean("showProgress", false);
            boolean live = LyricJob.running;
            try {
              jobs.edit().putBoolean("showProgress", false).apply();
              View banner = a.root.getChildAt(1);
              check(banner.getVisibility() == View.GONE, "no progress before work");
              LyricJob.running = false;
              jobs.edit().putBoolean("showProgress", true).apply();
              check(banner.getVisibility() == View.GONE, "old progress must not reappear after a restart");
              jobs.edit().putBoolean("showProgress", false).apply();
              LyricJob.running = true;
              jobs.edit().putBoolean("showProgress", true).apply();
              check(banner.isShown() && banner.isClickable(), "show progress without reopening library");
            } finally {
              LyricJob.running = live;
              jobs.edit().putBoolean("showProgress", original).apply();
            }
            a.player.clearMediaItems();
          });
      await(() -> PlayQueue.player().getMediaItemCount() == 0, "queue emptied");
      runOnMainSync(a::toggle);
      await(
          () -> a.player.isPlaying() && a.player.getMediaItemCount() == a.library.tracks.size(),
          "empty queue restart");
      runOnMainSync(
          () -> {
            a.player.pause();
            checkNavigation(a);
            a.finish();
          });
      report.putString(
          "stream",
          "PASS "
              + count
              + " checks; activity, picker, full lyrics, next, actual end/restart, empty queue\n");
      finish(-1, report);
    } catch (Throwable e) {
      report.putString(
          "stream", "FAIL after " + count + ": " + android.util.Log.getStackTraceString(e));
      finish(0, report);
    }
  }
}
