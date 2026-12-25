package com.coolplayer.android;

import android.app.ActivityManager;
import android.app.NotificationManager;
import android.content.*;
import android.os.*;
import android.service.notification.StatusBarNotification;
import android.view.KeyEvent;
import java.io.*;
import java.util.function.BooleanSupplier;
import java.util.regex.*;

/**
 * Android stops the app for not responding when the playback service is started with
 * startForegroundService and never calls startForeground. Every way the service is started and
 * ended is checked against what Android itself reports about it.
 */
public final class ServiceRegression extends ScreenTest {
  Context c;
  ComponentName name;
  String widget;

  String dump() {
    StringBuilder all = new StringBuilder();
    try (BufferedReader in = new BufferedReader(new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(
        getUiAutomation().executeShellCommand("dumpsys activity services " + name.flattenToShortString()))))) {
      for (String line; (line = in.readLine()) != null;) all.append(line).append('\n');
    } catch (IOException e) {
      throw new AssertionError(e);
    }
    return all.toString();
  }

  /** How often Android has seen this service call startForeground; -1 while it is not running. */
  int answered() {
    Matcher m = Pattern.compile("startForegroundCount=(\\d+)").matcher(dump());
    return m.find() ? Integer.parseInt(m.group(1)) : -1;
  }

  boolean inForeground() { return dump().contains("isForeground=true"); }

  /** Polled from this thread: asking Android takes too long for the main one. */
  void soon(BooleanSupplier ready, String what) {
    long end = SystemClock.uptimeMillis() + 9000;
    while (SystemClock.uptimeMillis() < end) {
      if (ready.getAsBoolean()) {
        checks++;
        return;
      }
      SystemClock.sleep(100);
    }
    throw new AssertionError("timeout: " + what + "\n" + dump());
  }

  /** The words of one of this app's notifications, or null when it is not shown. */
  String notice(int id) {
    for (StatusBarNotification n : c.getSystemService(NotificationManager.class).getActiveNotifications())
      if (n.getId() == id) return String.valueOf(n.getNotification().extras.getCharSequence(android.app.Notification.EXTRA_TITLE));
    return null;
  }

  /** A start Android will wait on, which has to be answered with startForeground. */
  void started(Intent start, String what) {
    int before = answered();
    c.startForegroundService(start);
    soon(() -> answered() > before, what + " is answered");
  }

  boolean playing() {
    boolean[] yes = {false};
    runOnMainSync(() -> yes[0] = PlayQueue.player() != null && PlayQueue.player().isPlaying());
    return yes[0];
  }

  @Override void body() throws Exception {
    c = getTargetContext();
    name = new ComponentName(c, PlaybackService.class);
    widget = c.getPackageName() + ".widget.";
    runOnMainSync(() -> a.player.pause());
    soon(() -> !inForeground() && answered() >= 0, "the service waits in the background");

    // Starts that ask for nothing the service acts on.
    started(new Intent().setComponent(name), "a start without a request");
    check(!inForeground(), "a start without a request does not stay in the foreground");
    started(new Intent().setComponent(name).setAction(widget + "toggle"), "a widget command from outside");
    check(!playing(), "a widget command from outside is not carried out");
    started(new Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(name)
        .putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_STOP)),
        "a headset button that starts nothing");
    // Android takes the notice down a moment after it has counted the answer.
    soon(() -> notice(1003) == null, "the answer leaves no notification behind");

    // The app's own widget commands, with the app open.
    started(PlaybackCommands.command(c, widget + "pause"), "pause from the widget");
    soon(() -> !inForeground(), "a widget command that plays nothing steps out of the foreground");
    check(answered() >= 0, "the open app keeps its service");
    runOnMainSync(() -> {
      if (a.player.getMediaItemCount() == 0) a.play(a.library.tracks, 0);
      else a.player.play();
    });
    soon(this::playing, "playback starts after the service stepped out");
    soon(this::inForeground, "playback is in the foreground");
    soon(() -> notice(1001) != null && !"Cool Player".equals(notice(1001)), "the media notification is shown");
    String title = notice(1001);
    c.startForegroundService(PlaybackCommands.command(c, widget + "play"));
    SystemClock.sleep(600);
    check(title.equals(notice(1001)), "a widget command leaves the media notification as it was: " + notice(1001));
    check(playing() && inForeground(), "a widget command during playback keeps it going");

    // Swiping the app away while a song plays.
    runOnMainSync(() -> {
      for (ActivityManager.AppTask task : c.getSystemService(ActivityManager.class).getAppTasks()) task.finishAndRemoveTask();
    });
    soon(() -> answered() < 0, "the service ends with the app");
    SystemClock.sleep(2500);
    check(answered() < 0, "no second service is started on the way out\n" + dump());
    check(PlaybackService.active() == null, "no service object is left");
    check(notice(1001) == null && notice(1003) == null, "no notification is left");

    // The widget with the app closed: pause has nothing to do, then play and pause.
    started(PlaybackCommands.command(c, widget + "pause"), "pause from the widget with the app closed");
    soon(() -> answered() < 0, "a widget command that plays nothing ends the service");
    c.startForegroundService(PlaybackCommands.command(c, widget + "toggle"));
    soon(this::playing, "play from the widget with the app closed");
    soon(this::inForeground, "widget playback is in the foreground");
    c.startForegroundService(PlaybackCommands.command(c, widget + "pause"));
    soon(() -> answered() < 0, "pause from the widget ends the service");
    SystemClock.sleep(2500);
    check(answered() < 0, "no second service is started after a widget pause\n" + dump());
    check(notice(1001) == null && notice(1003) == null, "no notification is left after a widget pause");
  }
}
