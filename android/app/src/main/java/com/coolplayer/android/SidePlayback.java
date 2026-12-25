package com.coolplayer.android;

import android.app.*;
import android.content.*;
import android.os.IBinder;
import java.lang.ref.WeakReference;

/** Keeps playback outside the main player alive with the screen off: the vault and the USB DAC. */
public final class SidePlayback extends Service {
  interface Owner {
    boolean over();
    boolean playing();
    void toggle();
    void end();
    /** What the notice says. It must not name a song of the vault. */
    String notice();
    String ending();
  }

  private static final String CHANNEL = "side-playback";
  private static final int NOTICE = 1713;
  private static WeakReference<Owner> owner = new WeakReference<>(null);
  private static boolean running;

  static void sync(Context c, Owner o) {
    Owner now = owner.get();
    if (o.over() && now != o) return;
    if (!running && (o.over() || !o.playing())) return;
    owner = new WeakReference<>(o);
    Intent i = new Intent(c, SidePlayback.class);
    try {
      // An ending is also sent as a command: stopping a service that has not shown its notice yet is an error.
      if (running) c.startService(i);
      else c.startForegroundService(i);
      running = true;
    } catch (RuntimeException background) {
      if (o.over()) c.stopService(i);
    }
  }

  @Override public IBinder onBind(Intent i) { return null; }

  private Notification.Action action(String name, int icon, String command, int code) {
    PendingIntent run = PendingIntent.getService(this, code,
        new Intent(this, SidePlayback.class).setAction(command), PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon),
        AppLanguage.text(this, name), run).build();
  }

  @Override public int onStartCommand(Intent i, int flags, int id) {
    Owner o = owner.get();
    boolean over = o == null || o.over(), playing = !over && o.playing();
    getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
        CHANNEL, AppLanguage.text(this, "비공개 보관함과 USB DAC 재생"), NotificationManager.IMPORTANCE_LOW));
    Notification.Builder notice = new Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.brand_mono)
        .setContentTitle(over ? AppLanguage.text(this, "재생을 마쳤습니다") : AppLanguage.text(this, o.notice()))
        .setVisibility(Notification.VISIBILITY_SECRET)
        .setContentIntent(PendingIntent.getActivity(this, 35, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
        .setOngoing(true);
    if (!over)
      notice.addAction(action(playing ? "일시정지" : "재생",
              playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play, "toggle", 36))
          .addAction(action(o.ending(), android.R.drawable.ic_menu_close_clear_cancel, "end", 37));
    try {
      startForeground(NOTICE, notice.build());
    } catch (RuntimeException e) {
      stopSelf();
      return START_NOT_STICKY;
    }
    String command = i == null ? null : i.getAction();
    if (over) {
      stopForeground(STOP_FOREGROUND_REMOVE);
      running = false;
      stopSelf();
    } else if ("end".equals(command)) o.end();
    else if ("toggle".equals(command)) o.toggle();
    return START_NOT_STICKY;
  }

  @Override public void onDestroy() {
    running = false;
    super.onDestroy();
  }
}
