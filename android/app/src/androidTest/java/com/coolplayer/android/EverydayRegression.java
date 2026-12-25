package com.coolplayer.android;

import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.view.View;
import android.widget.SeekBar;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import com.coolplayer.android.Library.Track;
import java.util.function.Predicate;
import java.io.*;
import java.util.*;

/** The sheets used every day: timer, speed, lyric timing, backup, storage and the first look around. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class EverydayRegression extends ScreenTest {
  private SharedPreferences prefs;

  private void timer() {
    runOnMainSync(() -> {
      a.play(a.library.tracks, 0);
      PlayQueue.player().setVolume(0);
      a.sleepTimer();
      check(seen("꺼짐") != null, "off at first");
      press("30분");
    });
    long end = prefs.getLong("sleepEnd", 0) - System.currentTimeMillis();
    check(end > 29 * 60_000 && end <= 30 * 60_000, "half an hour " + end);
    runOnMainSync(() -> {
      check(seen("남음") != null, "remaining time");
      press("10분 더");
    });
    // The service repeats each choice a moment later, in the order they were made.
    await(() -> prefs.getLong("sleepEnd", 0) - System.currentTimeMillis() > 39 * 60_000, "ten more");
    runOnMainSync(() -> {
      press("3곡 더");
      check(prefs.getLong("sleepEnd", 0) == 0 && prefs.getString("studio.stop", "").equals("n3"), "songs replace minutes");
      check(QuickSheets.timer(a).contains("3"), "says how many are left");
    });
    ExoPlayer[] p = {null};
    runOnMainSync(() -> {
      p[0] = PlayQueue.player();
      PlaybackTools tools = PlaybackService.active().tools;
      tools.onMediaItemTransition(p[0].getCurrentMediaItem(), Player.MEDIA_ITEM_TRANSITION_REASON_SEEK);
      check(prefs.getString("studio.stop", "").equals("n3"), "skipping by hand does not count");
      tools.onMediaItemTransition(p[0].getCurrentMediaItem(), Player.MEDIA_ITEM_TRANSITION_REASON_AUTO);
      tools.onMediaItemTransition(p[0].getCurrentMediaItem(), Player.MEDIA_ITEM_TRANSITION_REASON_AUTO);
      check(prefs.getString("studio.stop", "").equals("n1") && p[0].getPlayWhenReady(), "last song still plays");
      tools.onMediaItemTransition(p[0].getCurrentMediaItem(), Player.MEDIA_ITEM_TRANSITION_REASON_AUTO);
      check(!p[0].getPlayWhenReady() && prefs.getString("studio.stop", "").isEmpty(), "stops once and is then off");
      press("이 곡까지");
      press("타이머 끄기");
      check(QuickSheets.timer(a).isEmpty() && seen("꺼짐") != null, "switched off");
      closeSheets();
    });
  }

  private void speed() {
    check(QuickSheets.speed(1.25f).equals("1.25×") && QuickSheets.speed(1).equals("1×") && QuickSheets.speed(1.5f).equals("1.5×")
        && QuickSheets.speed(2).equals("2×") && QuickSheets.speed(.95f).equals("0.95×"), "speed in words " + QuickSheets.speed(1.25f));
    runOnMainSync(() -> {
      a.chooseSpeed();
      press("1.25×");
    });
    await(() -> Math.abs(PlayQueue.player().getPlaybackParameters().speed - 1.25f) < .001f, "speed reaches the player");
    await(() -> Math.abs(getTargetContext().getSharedPreferences("playback", 0).getFloat("speed", 1) - 1.25f) < .001f, "remembered");
    runOnMainSync(() -> {
      SeekBar bar = (SeekBar) find(front(), v -> v instanceof SeekBar);
      bar.setProgress(bar.getProgress() + 1);
      check(seen("1.3×") != null, "one fine step");
      press("1×");
      closeSheets();
    });
    await(() -> PlayQueue.player().getPlaybackParameters().speed == 1, "back to normal");
  }

  private void offset() {
    Track[] t = {null};
    runOnMainSync(() -> {
      t[0] = a.current();
      t[0].lyrics = "[00:01.00]첫째 줄\n[00:02.00]둘째 줄\n[00:03.00]셋째 줄";
      prefs.edit().remove("offset:" + t[0].id).commit();
      PlayQueue.player().pause();
      PlayQueue.player().seekTo(2100);
    });
    await(() -> a.player.getCurrentPosition() == 2100, "position");
    runOnMainSync(() -> a.showLyricTiming());
    await(() -> seen("둘째 줄") != null, "the line being sung");
    runOnMainSync(() -> press("0.5초 늦게"));
    await(() -> seen("첫째 줄") != null && seen("0.5초 늦게") != null, "later lyrics show the earlier line");
    check(prefs.getLong("offset:" + t[0].id, 0) == 500, "kept for this song");
    runOnMainSync(() -> press("그대로"));
    await(() -> seen("둘째 줄") != null, "back");
    check(!prefs.contains("offset:" + t[0].id), "nothing left behind");
    runOnMainSync(() -> {
      closeSheets();
      t[0].lyrics = "시간 없는 가사";
      a.showLyricTiming();
      check(seen("시간 정보가 없습니다") != null && seen("싱크 자동 맞춤") != null, "plain lyrics are matched instead");
      closeSheets();
      a.lyricOptions(t[0], false);
      check(seen("가사 싱크 조절") == null, "no timing slider for lyrics without times");
      closeSheets();
    });
  }

  private void backup() {
    check(!BackupPanel.reason(new IOException((String) null)).contains("null")
        && BackupPanel.reason(new SecurityException()).contains("폴더"), "a reason in words");
    check(BackupPanel.folder(DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Music/백업").toString())
        .equals("내장 저장공간/Music/백업"), "a readable folder");
    SharedPreferences target = BackupPanel.target(a);
    Map<String, ?> before = target.getAll();
    try {
      target.edit().clear().putString("uri", "content://missing.provider/tree/x").commit();
      runOnMainSync(() -> a.backup.run(true));
      await(() -> !target.getString("error", "").isEmpty(), "a failure is remembered");
      runOnMainSync(() -> {
        a.backup.show();
        check(seen("최근 백업 실패") != null && seen("null") == null && seen("비공개 보관함") != null, "backup sheet");
        closeSheets();
      });
      target.edit().putBoolean("off", true).remove("error").commit();
      runOnMainSync(() -> a.backup.run(false));
      check(target.getString("error", "").isEmpty(), "switched off means off");
    } finally {
      SharedPreferences.Editor e = target.edit().clear();
      for (Map.Entry<String, ?> old : before.entrySet())
        if (old.getValue() instanceof Boolean) e.putBoolean(old.getKey(), (Boolean) old.getValue());
        else if (old.getValue() instanceof Long) e.putLong(old.getKey(), (Long) old.getValue());
        else e.putString(old.getKey(), String.valueOf(old.getValue()));
      e.commit();
    }
  }

  private void storage() throws Exception {
    File cached = new File(a.getCacheDir(), "studio_music");
    File kept = new File(a.getNoBackupFilesDir(), "studio_music");
    boolean hadCache = cached.exists(), hadKept = kept.exists();
    cached.mkdirs();
    kept.mkdirs();
    File one = new File(cached, "everyday-test"), two = new File(kept, "everyday-test");
    try (FileOutputStream out = new FileOutputStream(one)) { out.write(new byte[5000]); }
    try (FileOutputStream out = new FileOutputStream(two)) { out.write(new byte[7000]); }
    try {
      Map<String, Long> areas = StorageCare.areas(a);
      check(areas.get("서버 곡 임시 저장") >= 5000 && areas.get("서버에서 저장한 곡") >= 7000, "server songs count");
      check(areas.get("앨범 표지") > 0 && areas.get("보관함과 분석 기록") > 0, "covers and library count " + areas);
      StorageCare.show(a, false);
      await(() -> SheetDialog.top(a) != null && seen("서버에서 저장한 곡") != null, "storage sheet");
      runOnMainSync(() -> press("쓰지 않는 파일 정리"));
      await(() -> seen("비운 용량") != null, "cleaned");
      check(two.exists(), "a saved song stays");
      runOnMainSync(this::closeSheets);
    } finally {
      one.delete();
      two.delete();
      if (!hadCache) cached.delete();
      if (!hadKept) kept.delete();
    }
  }

  private void tour() {
    int[] count = {0};
    runOnMainSync(() -> {
      a.play(a.library.tracks, 0);
      PlayQueue.player().pause();
      count[0] = PlayQueue.player().getMediaItemCount();
      Tour.start(a);
    });
    for (String step : new String[] {"음악 추가", "재생목록", "플레이어", "알림"}) {
      await(() -> find(a.getWindow().getDecorView(), v -> v instanceof SpotlightGuide) != null
          && find(a.getWindow().getDecorView(), v -> v instanceof SpotlightGuide && find(v, says("· " + step)) != null) != null, "tour " + step);
      runOnMainSync(() -> {
        SpotlightGuide guide = (SpotlightGuide) find(a.getWindow().getDecorView(), v -> v instanceof SpotlightGuide);
        if (step.equals("알림")) guide.remove();
        else guide.performClick();
      });
    }
    runOnMainSync(() -> check(PlayQueue.player().getMediaItemCount() == count[0], "the tour leaves the queue alone"));
  }

  private void places() {
    runOnMainSync(() -> {
      Set<String> names = new HashSet<>();
      for (ToolDirectory.Item item : new ToolDirectory(a.studio).items) check(names.add(item.name), "named once: " + item.name);
      for (String name : new String[] {"Mac 무선 연결", "음악 서버", "블루투스 자동 재생", "다른 앱에서 조작", "백업 및 복원", "음악 알람"})
        check(names.contains(name), "tool " + name);
      a.pages.inTools = a.pages.inLyrics = false;
      a.now = false;
      a.tab = "설정";
      for (String row : new String[] {"가사 글자 크기", "화면 꾸미기", "재생 속도", "취침 타이머", "음악 알람", "어두운 위젯", "체험곡 다시 넣기"})
{
        a.settingsQuery = row;
        a.render();
        check(find(a.body, says(row)) != null, "settings: " + row);
      }
      // One search reaches tools from the settings page and settings from the tools page.
      a.settingsQuery = "음악 서버";
      a.render();
      check(find(a.body, says("음악 서버")) != null, "a tool found from settings");
      a.settingsQuery = "";
      a.studio.home();
      a.pages.term = "어두운 위젯";
      a.render();
      check(find(a.body, says("어두운 위젯")) != null, "a setting found from tools");
      a.pages.term = "";
      a.pages.inTools = false;
      check(seen("%") == null, "no unfilled words");
      a.tab = "곡";
      a.render();
    });
  }

  /** The library's one search box: names, words from the lyrics and wishes. */
  private void library() {
    Track t = a.library.tracks.get(0);
    String lyrics = t.lyrics, artist = t.artist;
    runOnMainSync(() -> {
      t.lyrics = "[00:01.00]창가에 앉아\n[00:04.00]<00:04.10>푸른 바다를 봐";
      t.artist = "김가수";
      a.now = false;
      a.tab = "곡";
      a.query = "푸른 바다";
      a.render();
    });
    await(() -> a.visible.size() == 1 && a.visible.get(0) == t, "a line of lyrics");
    await(() -> find(a.body, says("푸른 바다를 봐")) != null, "the line is shown under the song");
    runOnMainSync(() -> {
      check("푸른 바다를 봐".equals(SongFinder.line(t, Studio.compact("푸른 바다"))), "the line without its times");
      a.query = "김가수";
      a.render();
      check(a.visible.contains(t) && a.finder.find("김가수").get(0).kind == SongBrowser.ARTISTS, "artist above the songs");
      a.finder.open(a.finder.find("김가수").get(0));
      check(a.visible.size() == 1 && a.finder.back() && a.query.equals("김가수"), "back to the search");
      a.query = "김가수 " + t.title;
      a.render();
      check(a.visible.size() == 1 && a.visible.contains(t), "artist and title together");
      a.query = t.title + " 김가수";
      a.render();
      check(a.visible.size() == 1 && a.visible.contains(t), "in the other order too");
      a.query = "90년대 신나는 노래";
      a.render();
    });
    await(() -> find(a.body, says("이 조건으로 찾기")) != null && find(a.body, says("1990년대")) != null, "a wish typed in the same box");
    runOnMainSync(() -> {
      a.query = "없는 말 아무거나";
      a.render();
      check(a.visible.isEmpty() && a.finder.find(a.query).isEmpty(), "nothing fits");
      a.query = "";
      t.lyrics = lyrics;
      t.artist = artist;
      a.render();
    });
  }

  /** Settings that change how things look show it before they are chosen. */
  private void samples() {
    int before = a.lyricFontSize();
    runOnMainSync(() -> {
      a.chooseLyricSize();
      android.widget.TextView line = (android.widget.TextView) find(front(), says("지금 부르는 가사는 이렇게 보입니다"));
      check(line != null, "a sample line");
      float small, large;
      press("작게");
      small = line.getTextSize();
      press("아주 큰 글자");
      large = line.getTextSize();
      check(large > small * 1.3f, "the sample grows " + small + " " + large);
      closeSheets();
      a.studio.appearance();
      check(seen("재생 화면") != null || find(front(), v -> v instanceof android.widget.ImageView) != null, "a sample screen");
      closeSheets();
    });
    a.getSharedPreferences("settings", 0).edit().putInt("lyricFontSize", before).commit();
  }

  /** The button that searches for all missing lyrics can be pressed once the songs are counted. */
  private void missingLyrics() {
    Track t = a.library.tracks.get(0);
    String lyrics = t.lyrics;
    runOnMainSync(() -> {
      t.lyrics = "";
      a.lyricTools.home();
    });
    Predicate<View> button = says("빠진 가사 찾기");
    await(() -> find(a.body, button) != null, "missing lyrics are counted");
    runOnMainSync(() -> {
      View bulk = find(a.body, button);
      check(bulk.isEnabled() && bulk.getAlpha() == 1, "the button can be pressed");
      bulk.performClick();
    });
    await(() -> SheetDialog.top(a) != null, "it asks before searching");
    runOnMainSync(() -> {
      closeSheets();
      t.lyrics = lyrics;
      a.pages.inLyrics = false;
      a.render();
    });
  }

  @Override void body() throws Exception {
    prefs = a.getSharedPreferences("settings", 0);
    timer();
    speed();
    offset();
    backup();
    storage();
    tour();
    places();
    library();
    missingLyrics();
    samples();
  }

  @Override void clean() throws Exception {
    if (a == null) return;
    prefs.edit().remove("studio.stop").putLong("sleepEnd", 0).commit();
    runOnMainSync(() -> {
      closeSheets();
      if (PlayQueue.player() != null) {
        PlayQueue.player().pause();
        PlayQueue.player().setPlaybackSpeed(1);
      }
    });
  }
}
