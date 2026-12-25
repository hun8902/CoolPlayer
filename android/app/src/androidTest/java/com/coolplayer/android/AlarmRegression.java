package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.media.AudioManager;
import android.os.*;
import androidx.media3.common.*;
import androidx.media3.session.*;
import com.coolplayer.android.Library.Track;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** Alarms that must sound, lists picked in a car, and playback that starts without the app on screen. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class AlarmRegression extends Instrumentation {
  private int checks;
  private boolean saved;
  private Context c;
  private MainActivity a;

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
    long end = SystemClock.uptimeMillis() + 9000;
    boolean[] done = {false};
    while (SystemClock.uptimeMillis() < end) {
      runOnMainSync(() -> done[0] = ready.getAsBoolean());
      if (done[0]) return;
      SystemClock.sleep(20);
    }
    String[] state = {""};
    runOnMainSync(() -> {
      Player p = PlayQueue.player();
      state[0] = p == null ? "" : " id=" + (p.getCurrentMediaItem() == null ? "" : p.getCurrentMediaItem().mediaId) + " count=" + p.getMediaItemCount()
          + " state=" + p.getPlaybackState() + " ready=" + p.getPlayWhenReady() + " suppressed=" + p.getPlaybackSuppressionReason()
          + " waking=" + PlaybackService.active().waking + " error=" + (p.getPlayerError() == null ? "" : p.getPlayerError().getCause())
          + " errors=" + PlaybackService.active().tools.consecutiveErrors;
    });
    throw new AssertionError("timeout: " + what + state[0]);
  }

  private JSONObject alarm(String list, String days) throws Exception {
    return new JSONObject().put("name", list).put("hour", 7).put("minute", 0).put("days", days).put("fade", 0).put("volume", 0);
  }

  private void alarms() throws Exception {
    Calendar friday = new GregorianCalendar(2026, Calendar.DECEMBER, 25, 8, 0);
    Calendar at = Calendar.getInstance();
    at.setTimeInMillis(MusicAlarm.next(friday, 7, 0, "12345"));
    check(at.get(Calendar.DAY_OF_WEEK) == Calendar.MONDAY && at.get(Calendar.DAY_OF_MONTH) == 28, "weekend skipped");
    at.setTimeInMillis(MusicAlarm.next(friday, 9, 30, ""));
    check(at.get(Calendar.DAY_OF_MONTH) == 25, "still today");
    JSONObject off = alarm("없는 목록", "").put("on", false);
    MusicAlarm.schedule(c, "test-off", off);
    check(!MusicAlarm.read(c, "test-off").getBoolean("on") && !off.has("at"), "an alarm can be kept switched off");
    JSONObject missed = alarm("없는 목록", "").put("on", true).put("at", System.currentTimeMillis() - 60_000);
    MusicAlarm.prefs(c).edit().putString("test-missed", missed.toString()).commit();
    MusicAlarm.restore(c, false);
    check(!MusicAlarm.read(c, "test-missed").getBoolean("on"), "a missed one-time alarm does not come back tomorrow");
    if (MusicAlarm.allowed(c)) {
      MusicAlarm.schedule(c, "test-on", alarm("알람 시험", "1234567"));
      check(c.getSystemService(android.app.AlarmManager.class).getNextAlarmClock() != null, "the phone knows of the alarm");
    }
    MusicAlarm.prefs(c).edit().putString("test-name", alarm("알람 시험", "1").toString()).commit();
    runOnMainSync(() -> {
      a.library.playlists.put("알람 시험", new ArrayList<>(Arrays.asList("cool-player-experience-morning-blue", "cool-player-welcome")));
      a.library.rename("알람 시험", "아침 시험");
      check(a.library.playlists.containsKey("아침 시험") && !a.library.playlists.containsKey("알람 시험"), "renamed");
    });
    check(MusicAlarm.read(c, "test-name").getString("name").equals("아침 시험"), "a new playlist name reaches the alarm");

    AudioManager audio = c.getSystemService(AudioManager.class);
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
    a.library.save();
    runOnMainSync(() -> {
      PlayQueue.player().pause();
      new MusicAlarm().onReceive(c, new Intent(MusicAlarm.FIRE).setData(android.net.Uri.parse("coolalarm://time/test-name")));
    });
    await(() -> PlayQueue.player().isPlaying() && PlaybackService.active().waking, "alarm plays");
    runOnMainSync(() -> check(PlayQueue.player().getCurrentMediaItem().mediaId.equals("cool-player-experience-morning-blue"), "alarm plays its list"));
    check(audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0, "never silent");
    check(notes() == 1, "a notification to stop or repeat " + notes());
    runOnMainSync(() -> MusicAlarm.answered(PlaybackService.active(), "test-name", false));
    await(() -> !PlayQueue.player().isPlaying() && !PlaybackService.active().waking, "stopped");
    check(notes() == 0, "notification gone");

    // Every song broken: the phone's own alarm sound takes over.
    Track broken = new Track();
    broken.id = "alarm-test-broken";
    broken.title = "Broken";
    broken.artist = broken.album = "";
    broken.uri = "file:///missing/alarm.mp3";
    runOnMainSync(() -> {
      a.library.append(broken);
      a.library.playlists.put("아침 시험", new ArrayList<>(Collections.singletonList(broken.id)));
      a.library.save();
      MusicAlarm.wake(PlaybackService.active(), "test-name");
    });
    await(() -> PlayQueue.player().getCurrentMediaItem() != null && PlayQueue.player().getCurrentMediaItem().mediaId.equals("alarm-sound")
        && PlayQueue.player().isPlaying(), "fallback sound");
    runOnMainSync(() -> {
      PlayQueue.player().pause();
      PlayQueue.player().clearMediaItems();
      a.library.playlists.remove("아침 시험");
      MusicAlarm.wake(PlaybackService.active(), "test-name");
    });
    await(() -> PlayQueue.player().isPlaying(), "a deleted playlist still wakes");
    runOnMainSync(() -> PlayQueue.player().pause());
  }

  private int notes() {
    int count = 0;
    for (android.service.notification.StatusBarNotification n : c.getSystemService(android.app.NotificationManager.class).getActiveNotifications())
      if (n.getId() == 7301) count++;
    return count;
  }

  private void car() throws Exception {
    Library lib = Library.empty(c);
    for (int i = 0; i < 6; i++) {
      Track t = new Track();
      t.id = "s" + i;
      t.title = "Song " + i;
      t.artist = i < 4 ? "가수 하나" : "가수 둘";
      t.album = i < 4 ? "첫 앨범" : "둘째 앨범";
      t.number = "" + (6 - i);
      t.uri = "file:///music/" + i + ".mp3";
      t.favorite = i == 5;
      lib.append(t);
    }
    lib.playlists.put("드라이브", new ArrayList<>(Arrays.asList("s4", "s1", "s3")));
    List<MediaItem> root = AutoLibraryCallback.browse(lib, AutoLibraryCallback.ROOT, 0, 100);
    check(root.size() == 4 && root.stream().allMatch(i -> i.mediaMetadata.isBrowsable), "four tabs");
    List<MediaItem> lists = AutoLibraryCallback.browse(lib, AutoLibraryCallback.LIST, 0, 100);
    check(lists.size() == 3 && lists.get(2).mediaMetadata.title.equals("드라이브"), "favourites, recent and playlists");
    List<MediaItem> rows = AutoLibraryCallback.browse(lib, lists.get(2).mediaId, 0, 100);
    check(rows.size() == 5 && rows.get(1).mediaMetadata.isPlayable, "play all and shuffle come first");
    AutoLibraryCallback.Pick pick = AutoLibraryCallback.pick(lib, new MediaItem.Builder().setMediaId(rows.get(3).mediaId).build());
    check(pick.songs.size() == 3 && pick.start == 1 && pick.songs.get(1).id.equals("s1"), "the rest of the playlist follows");
    pick = AutoLibraryCallback.pick(lib, new MediaItem.Builder().setMediaId(rows.get(1).mediaId).build());
    check(pick.songs.size() == 3 && pick.mix, "shuffle");
    pick = AutoLibraryCallback.pick(lib, new MediaItem.Builder().setMediaId("s2").build());
    check(pick.songs.size() == 4 && pick.songs.get(0).id.equals("s3") && pick.songs.get(pick.start).id.equals("s2"), "a bare song brings its album in order");
    pick = AutoLibraryCallback.pick(lib, new MediaItem.Builder().setRequestMetadata(
        new MediaItem.RequestMetadata.Builder().setSearchQuery("가수 둘").build()).build());
    check(pick.songs.size() == 2, "a spoken artist");
    check(AutoLibraryCallback.browse(lib, AutoLibraryCallback.ARTIST, 0, 100).size() == 2
        && AutoLibraryCallback.browse(lib, AutoLibraryCallback.MORE, 1, 2).size() == 1, "artists and paging");
    for (int i = 0; i < 400; i++) {
      Track t = new Track();
      t.id = "many" + i;
      t.artist = t.album = "";
      t.title = (char) ('A' + i % 26) + " " + i;
      t.uri = "file:///music/many" + i + ".mp3";
      lib.append(t);
    }
    List<MediaItem> parts = AutoLibraryCallback.browse(lib, AutoLibraryCallback.SONGS, 0, 100);
    check(parts.size() == 27 && AutoLibraryCallback.browse(lib, parts.get(1).mediaId, 0, 100).size() > 10, "a long list by letter " + parts.size());

    // The same through the session, the way a car asks.
    SessionToken token = new SessionToken(c, new ComponentName(c, PlaybackService.class));
    ListenableFuture<MediaBrowser>[] future = new ListenableFuture[1];
    runOnMainSync(() -> future[0] = new MediaBrowser.Builder(c, token).buildAsync());
    MediaBrowser browser = future[0].get(8, TimeUnit.SECONDS);
    ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>>[] reply = new ListenableFuture[1];
    runOnMainSync(() -> reply[0] = browser.getChildren(AutoLibraryCallback.RECENT, 0, 50, null));
    List<MediaItem> songs = reply[0].get(8, TimeUnit.SECONDS).value;
    check(songs.size() >= 4, "recent songs");
    runOnMainSync(() -> {
      browser.setVolume(0);
      browser.setMediaItem(new MediaItem.Builder().setMediaId(songs.get(3).mediaId).build());
      browser.prepare();
    });
    await(() -> PlayQueue.player().getMediaItemCount() == songs.size() - 2 && PlayQueue.player().getCurrentMediaItemIndex() == 1, "whole list from the chosen song");
    runOnMainSync(() -> browser.setMediaItem(new MediaItem.Builder().setMediaId(songs.get(1).mediaId).build()));
    await(() -> PlayQueue.player().getShuffleModeEnabled()
        && PlayQueue.order(PlayQueue.player()).get(0) == PlayQueue.player().getCurrentMediaItemIndex(), "shuffle hears every song");
    runOnMainSync(() -> {
      PlayQueue.player().setShuffleModeEnabled(false);
      browser.setVolume(1);
      browser.release();
    });
  }

  private void devices() throws Exception {
    SharedPreferences settings = c.getSharedPreferences("settings", 0);
    settings.edit().putInt("eqPreset", 2).putBoolean("advancedEq", true).commit();
    AutoStart.prefs(c).edit().clear().putString("AA:BB", new JSONObject().put("action", 1).put("eq", 3).put("wait", 0).toString()).commit();
    check(AutoStart.rule(c, "CC:DD").optInt("action") == AutoStart.NOTHING, "nothing happens unless chosen");
    runOnMainSync(() -> {
      a.play(Collections.singletonList(a.library.find("cool-player-welcome")), 0);
      PlayQueue.player().pause();
    });
    SystemClock.sleep(600);
    runOnMainSync(() -> AutoStart.connected(c, "AA:BB"));
    await(() -> PlayQueue.player().isPlaying(), "carries on when the device connects");
    check(settings.getInt("eqPreset", 0) == 3 && !settings.getBoolean("advancedEq", true), "sound of the device");
    runOnMainSync(() -> {
      PlayQueue.player().pause();
      AutoStart.disconnected(c, "AA:BB");
    });
    check(settings.getInt("eqPreset", 0) == 2 && settings.getBoolean("advancedEq", false), "own sound returns");
  }

  @Override public void onCreate(Bundle arguments) {
    super.onCreate(arguments);
    start();
  }

  @Override public void onStart() {
    Bundle report = new Bundle();
    int result = -1;
    c = getTargetContext();
    AudioManager audio = c.getSystemService(AudioManager.class);
    int volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
    try {
      a = (MainActivity) startActivitySync(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      await(() -> a.player != null && a.library != null && PlayQueue.player() != null, "service");
      runOnMainSync(() -> {
        a.library.tracks.removeIf(t -> t.id.equals("alarm-test-broken"));
        a.library.reindex();
      });
      alarms();
      car();
      devices();
      report.putString("stream", "PASS " + checks + " alarm, car and connection checks" + (MusicAlarm.allowed(c) ? "\n" : " (exact alarms not permitted here)\n"));
    } catch (Throwable e) {
      result = 0;
      report.putString("stream", "FAIL after " + checks + " " + android.util.Log.getStackTraceString(e));
    } finally {
      audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0);
      for (String id : new String[] {"test-off", "test-missed", "test-on", "test-name"}) MusicAlarm.delete(c, id);
      AutoStart.prefs(c).edit().clear().commit();
      c.getSharedPreferences("settings", 0).edit().remove("eqPreset").remove("advancedEq").commit();
      if (a != null) runOnMainSync(() -> {
        PlayQueue.player().pause();
        PlayQueue.player().clearMediaItems();
        a.library.tracks.removeIf(t -> t.id.equals("alarm-test-broken"));
        a.library.playlists.remove("아침 시험");
        a.library.playlists.remove("알람 시험");
        a.library.save(null, ok -> saved = true);
      });
      if (a != null) await(() -> saved, "cleaned up");
    }
    finish(result, report);
  }
}
