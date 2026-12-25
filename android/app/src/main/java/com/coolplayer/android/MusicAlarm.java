package com.coolplayer.android;

import android.app.*;
import android.content.*;
import android.media.AudioManager;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import java.util.*;
import org.json.*;

/** Wakes with music. It always makes a sound, even when its playlist or the permission has gone. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class MusicAlarm extends BroadcastReceiver {
  static final String FIRE = BuildConfig.APPLICATION_ID + ".FIRE";
  static final String[] DAYS = {"월", "화", "수", "목", "금", "토", "일"};
  private static final int NOTE = 7301, SNOOZE = 10;

  static SharedPreferences prefs(Context c) {
    return c.getSharedPreferences("music_alarms", 0);
  }

  static boolean allowed(Context c) {
    return Build.VERSION.SDK_INT < 31
        || c.getSystemService(AlarmManager.class).canScheduleExactAlarms();
  }

  static long next(Calendar now, int hour, int minute, String days) {
    Calendar at = (Calendar) now.clone();
    at.set(Calendar.HOUR_OF_DAY, hour);
    at.set(Calendar.MINUTE, minute);
    at.set(Calendar.SECOND, 0);
    at.set(Calendar.MILLISECOND, 0);
    for (int i = 0; i < 8; i++) {
      int day = (at.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1;
      if (at.after(now) && (days.isEmpty() || days.contains("" + day))) return at.getTimeInMillis();
      at.add(Calendar.DAY_OF_MONTH, 1);
    }
    throw new IllegalArgumentException();
  }

  static PendingIntent intent(Context c, String id, boolean again) {
    return PendingIntent.getBroadcast(c, 0,
        new Intent(c, MusicAlarm.class).setAction(FIRE)
            .setData(Uri.parse("coolalarm://time/" + id + (again ? "?again=1" : ""))),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
  }

  static JSONObject read(Context c, String id) {
    try {
      return new JSONObject(prefs(c).getString(id, ""));
    } catch (JSONException e) {
      return null;
    }
  }

  /** Newest settings of every alarm, in the order of the clock. */
  static List<String> ids(Context c) {
    List<String> ids = new ArrayList<>(prefs(c).getAll().keySet());
    ids.removeIf(id -> read(c, id) == null);
    ids.sort(Comparator.comparingInt(id -> {
      JSONObject at = read(c, id);
      return at.optInt("hour") * 60 + at.optInt("minute");
    }));
    return ids;
  }

  private static void ring(Context c, long at, PendingIntent run) {
    PendingIntent show = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    c.getSystemService(AlarmManager.class).setAlarmClock(new AlarmManager.AlarmClockInfo(at, show), run);
  }

  /** Keeps the settings whatever happens; only an alarm that is on needs the permission. */
  static void schedule(Context c, String id, JSONObject config) throws JSONException {
    boolean on = config.optBoolean("on", true);
    config.put("on", on);
    if (on) config.put("at", next(Calendar.getInstance(), config.getInt("hour"), config.getInt("minute"), config.getString("days")));
    prefs(c).edit().putString(id, config.toString()).apply();
    if (!on) c.getSystemService(AlarmManager.class).cancel(intent(c, id, false));
    else {
      if (!allowed(c)) throw new SecurityException();
      ring(c, config.getLong("at"), intent(c, id, false));
    }
  }

  static void delete(Context c, String id) {
    AlarmManager manager = c.getSystemService(AlarmManager.class);
    manager.cancel(intent(c, id, false));
    manager.cancel(intent(c, id, true));
    prefs(c).edit().remove(id).apply();
  }

  /** Alarms point at a playlist by name, so a new name has to reach them. */
  static void renamed(Context c, String old, String now) {
    for (String id : ids(c)) {
      JSONObject config = read(c, id);
      if (!old.equals(config.optString("name"))) continue;
      try {
        prefs(c).edit().putString(id, config.put("name", now).toString()).apply();
      } catch (JSONException ignored) {
      }
    }
  }

  // Screens

  static String clock(Context c, int hour, int minute) {
    Calendar at = Calendar.getInstance();
    at.set(Calendar.HOUR_OF_DAY, hour);
    at.set(Calendar.MINUTE, minute);
    return android.text.format.DateFormat.getTimeFormat(c).format(at.getTime());
  }

  static String until(MainActivity a, long at) {
    long minutes = Math.max(1, (at - System.currentTimeMillis() + 59_999) / 60_000);
    long days = minutes / 1440, hours = minutes / 60 % 24;
    if (days > 0) return String.format(Locale.getDefault(), a.tr("%1$d일 %2$d시간 뒤"), days, hours);
    return hours > 0 ? String.format(Locale.getDefault(), a.tr("%1$d시간 %2$d분 뒤"), hours, minutes % 60)
        : String.format(Locale.getDefault(), a.tr("%d분 뒤"), minutes);
  }

  static String days(MainActivity a, String days) {
    if (days.isEmpty()) return a.tr("한 번");
    if (days.length() == 7) return a.tr("매일");
    if (days.equals("12345")) return a.tr("평일");
    if (days.equals("67")) return a.tr("주말");
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < 7; i++) if (days.contains("" + (i + 1))) out.append(out.length() == 0 ? "" : " ").append(a.tr(DAYS[i]));
    return out.toString();
  }

  private static String music(MainActivity a, JSONObject config) {
    String name = config.optString("name");
    if (name.isEmpty()) return a.tr("마지막에 듣던 음악");
    return a.library.playlist(name).isEmpty() ? name + " · " + a.tr("곡이 없어 마지막에 듣던 음악으로 울립니다") : name;
  }

  /** The next alarm in a few words, for the settings page. */
  static String summary(MainActivity a) {
    long first = Long.MAX_VALUE;
    for (String id : ids(a)) if (read(a, id).optBoolean("on", true)) first = Math.min(first, read(a, id).optLong("at", first));
    return first == Long.MAX_VALUE ? "끔" : until(a, first);
  }

  static void list(Studio s) {
    MainActivity a = s.a;
    Panel panel = new Panel(a, "음악 알람");
    List<String> ids = ids(a);
    boolean waiting = false;
    for (String id : ids) waiting |= read(a, id).optBoolean("on", true);
    if (waiting && !allowed(a)) {
      panel.note("알람 권한이 꺼져 있어 지금은 울리지 않습니다.");
      panel.action("clock", "알람 권한 켜기", () -> permission(a));
    }
    if (ids.isEmpty()) panel.note("정한 시간에 좋아하는 음악으로 깨워 드립니다.");
    for (String id : ids) panel.view(row(s, panel, id));
    panel.action("add", "알람 추가", () -> { panel.dismiss(); edit(s, null); });
    panel.show();
  }

  private static View row(Studio s, Panel panel, String id) {
    MainActivity a = s.a;
    JSONObject config = read(a, id);
    LinearLayout row = a.row();
    row.setPadding(a.dp(16), a.dp(12), a.dp(12), a.dp(12));
    row.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x22808080), a.shape(a.darkTheme ? 0xff303139 : 0xffe9edf4, 18), null));
    LinearLayout labels = a.column();
    TextView time = a.text(clock(a, config.optInt("hour"), config.optInt("minute")), 26, a.ink);
    time.setTypeface(null, android.graphics.Typeface.BOLD);
    labels.addView(time);
    TextView detail = a.text("", 13, a.muted);
    labels.addView(detail);
    Runnable describe = () -> {
      JSONObject now = read(a, id);
      boolean on = now.optBoolean("on", true);
      time.setTextColor(on ? a.ink : a.muted);
      detail.setText(days(a, now.optString("days")) + " · " + music(a, now) + (on ? "\n" + until(a, now.optLong("at")) : ""));
    };
    describe.run();
    row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
    LinearLayout holder = a.column();
    a.settingSwitch(holder, "", config.optBoolean("on", true), on -> {
      try {
        schedule(a, id, read(a, id).put("on", on));
      } catch (SecurityException e) {
        permission(a);
      } catch (JSONException e) {
        a.toast("알람을 저장하지 못했습니다");
      }
      describe.run();
    });
    Switch key = (Switch) ((ViewGroup) holder.getChildAt(0)).getChildAt(1);
    ((ViewGroup) key.getParent()).removeView(key);
    key.setContentDescription(time.getText() + " " + a.tr("알람"));
    row.addView(key, new LinearLayout.LayoutParams(-2, a.dp(48)));
    row.setOnClickListener(v -> { panel.dismiss(); edit(s, id); });
    LinearLayout box = a.column();
    box.addView(row);
    a.space(box, 8);
    return box;
  }

  static void permission(MainActivity a) {
    if (Build.VERSION.SDK_INT < 31) return;
    a.studio.confirm("알람 권한", "정한 시간에 울리려면 ‘알람 및 리마인더’를 허용해야 합니다. 다음 화면에서 켜 주세요.", "설정 열기", () -> {
      try {
        a.startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + a.getPackageName())));
      } catch (ActivityNotFoundException e) {
        a.toast("휴대폰 설정의 앱 권한에서 알람을 켜 주세요");
      }
    });
  }

  static void edit(Studio s, String old) {
    MainActivity a = s.a;
    JSONObject from = old == null ? null : read(a, old);
    JSONObject config = from == null ? new JSONObject() : from;
    String id = old == null ? UUID.randomUUID().toString() : old;
    Panel panel = new Panel(a, old == null ? "알람 추가" : "알람 편집");
    TimePicker time = new TimePicker(new ContextThemeWrapper(a, a.darkTheme ? R.style.ClockWheelDark : R.style.ClockWheel));
    time.setIs24HourView(android.text.format.DateFormat.is24HourFormat(a));
    time.setHour(config.optInt("hour", 7));
    time.setMinute(config.optInt("minute", 0));
    LinearLayout middle = a.column();
    middle.setGravity(Gravity.CENTER_HORIZONTAL);
    middle.addView(time, new LinearLayout.LayoutParams(-2, -2));
    panel.view(middle);
    String[] days = {config.optString("days", "12345")};
    panel.section("반복할 요일");
    LinearLayout week = a.row();
    TextView once = a.text("", 13, a.muted);
    Runnable say = () -> once.setText(days[0].isEmpty() ? a.tr("한 번만 울립니다") : days(a, days[0]));
    for (int i = 0; i < 7; i++) {
      String day = "" + (i + 1);
      TextView key = a.button(DAYS[i], () -> {});
      key.setPadding(0, 0, 0, 0);
      Runnable paint = () -> {
        boolean on = days[0].contains(day);
        key.setSelected(on);
        key.setTextColor(on ? a.bg : a.ink);
        key.setBackground(a.shape(on ? a.accent : a.darkTheme ? 0xff303139 : 0xffe4e8ef, 22));
      };
      paint.run();
      key.setOnClickListener(v -> {
        TreeSet<String> now = new TreeSet<>();
        for (char c : days[0].toCharArray()) now.add("" + c);
        if (!now.remove(day)) now.add(day);
        days[0] = String.join("", now);
        paint.run();
        say.run();
      });
      LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, a.dp(44), 1);
      at.setMargins(a.dp(2), 0, a.dp(2), a.dp(6));
      week.addView(key, at);
    }
    panel.view(week);
    say.run();
    panel.view(once);
    String[] list = {config.optString("name")};
    panel.section("울릴 음악");
    TextView[] pick = {null};
    pick[0] = a.pages.link("playlist", list[0].isEmpty() ? "마지막에 듣던 음악" : list[0], () -> {
      List<String> names = new ArrayList<>(a.library.playlists.keySet());
      names.removeIf(name -> a.library.playlist(name).isEmpty());
      String[] rows = new String[names.size() + 1];
      rows[0] = a.tr("마지막에 듣던 음악");
      for (int i = 0; i < names.size(); i++) rows[i + 1] = names.get(i);
      s.menu("울릴 음악", rows, i -> {
        list[0] = i == 0 ? "" : names.get(i - 1);
        pick[0].setText(rows[i]);
      });
    });
    PlayerGlyph.centerStartIcon(pick[0]);
    panel.view(pick[0]);
    boolean[] mix = {config.optBoolean("mix")};
    panel.toggle("섞어서 재생", mix[0], on -> mix[0] = on);
    Panel.Dial fade = panel.slider("점점 크게", config.optInt("fade", 30) / 5, 0, 24, v -> v == 0 ? "바로 크게" : String.format(a.tr("%d초"), v * 5), v -> {});
    Panel.Dial volume = panel.slider("알람 음량", config.optInt("volume", 0) / 10, 0, 10, v -> v == 0 ? "지금 음량 그대로" : v * 10 + "%", v -> {});
    panel.note("미디어 음량으로 울립니다. 이어폰을 연결해 두면 이어폰에서만 들립니다.");
    if (old != null) panel.also("알람 삭제", () -> {
      String before = prefs(a).getString(id, "");
      delete(a, id);
      a.undo.show("알람을 삭제했습니다", () -> {
        try {
          schedule(a, id, new JSONObject(before));
        } catch (JSONException | SecurityException ignored) {
          // It is kept in the list, where the missing permission is explained.
        }
      });
    });
    panel.show("저장", () -> {
      time.clearFocus(); // Takes over a number that is still being typed.
      try {
        config.put("hour", time.getHour()).put("minute", time.getMinute()).put("days", days[0]).put("name", list[0])
            .put("fade", fade.value() * 5).put("volume", volume.value() * 10).put("mix", mix[0]).put("on", true);
        schedule(a, id, config);
        a.toast(clock(a, time.getHour(), time.getMinute()) + " · " + until(a, config.optLong("at")));
        if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED)
          a.requestPermissions(new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, 0);
      } catch (SecurityException e) {
        a.handler.post(() -> permission(a));
      } catch (JSONException e) {
        return "알람을 저장하지 못했습니다";
      }
      return null;
    });
  }

  // Ringing

  @Override public void onReceive(Context c, Intent in) {
    if (!FIRE.equals(in.getAction()) || in.getData() == null) {
      restore(c, Intent.ACTION_TIME_CHANGED.equals(in.getAction()) || Intent.ACTION_TIMEZONE_CHANGED.equals(in.getAction()));
      return;
    }
    String id = in.getData().getLastPathSegment();
    JSONObject config = read(c, id);
    if (config == null) return;
    if (in.getData().getQueryParameter("again") == null) try {
      if (config.optString("days").isEmpty()) config.put("on", false);
      schedule(c, id, config);
    } catch (JSONException | RuntimeException e) {
      android.util.Log.w("CoolPlayer", "Next alarm could not be set", e);
    }
    try {
      c.startForegroundService(PlaybackCommands.command(c, c.getPackageName() + ".widget.wake").putExtra("alarm", id));
    } catch (RuntimeException e) {
      android.util.Log.w("CoolPlayer", "Alarm playback refused", e);
      alone(c, config);
    }
  }

  /** After a restart, an update or a change of the clock every alarm has to be set again. */
  static void restore(Context c, boolean clock) {
    boolean refused = false;
    for (String id : ids(c)) {
      JSONObject config = read(c, id);
      try {
        if (!config.optBoolean("on", true)) continue;
        // A one-time alarm that passed while the phone was off is over, not due tomorrow.
        if (!clock && config.optString("days").isEmpty() && config.optLong("at") < System.currentTimeMillis())
          config.put("on", false);
        schedule(c, id, config);
      } catch (SecurityException e) {
        refused = true;
      } catch (JSONException | RuntimeException e) {
        android.util.Log.w("CoolPlayer", "Alarm not restored", e);
      }
    }
    if (refused) note(c, "음악 알람이 꺼져 있습니다", "알람 권한이 없어 울릴 수 없습니다. 앱에서 권한을 켜 주세요.", false, null);
  }

  private static void note(Context c, String title, String words, boolean sound, Notification.Action[] actions) {
    NotificationManager manager = c.getSystemService(NotificationManager.class);
    String channel = sound ? "music_alarm_sound" : "music_alarm";
    NotificationChannel made = new NotificationChannel(channel, AppLanguage.text(c, sound ? "음악 알람 · 기본 알람음" : "음악 알람"),
        NotificationManager.IMPORTANCE_HIGH);
    if (sound) made.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), new android.media.AudioAttributes.Builder()
        .setUsage(android.media.AudioAttributes.USAGE_ALARM).build());
    else made.setSound(null, null);
    manager.createNotificationChannel(made);
    Notification.Builder b = new Notification.Builder(c, channel).setSmallIcon(R.drawable.brand_mono)
        .setContentTitle(AppLanguage.text(c, title)).setContentText(AppLanguage.text(c, words))
        .setCategory(Notification.CATEGORY_ALARM).setAutoCancel(true).setTimeoutAfter(sound ? 60_000 : 30 * 60_000)
        .setContentIntent(PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
    if (actions != null) b.setActions(actions);
    Notification n = b.build();
    if (sound) n.flags |= Notification.FLAG_INSISTENT;
    manager.notify(NOTE, n);
  }

  /** The player may not start; the system's own alarm sound still can. */
  private static void alone(Context c, JSONObject config) {
    note(c, clock(c, config.optInt("hour"), config.optInt("minute")), "음악을 시작하지 못해 기본 알람음으로 울립니다", true, null);
  }

  static final String SOUND = "alarm-sound";

  /** The phone's alarm sound, or the app's own song on a phone where none is set. */
  static void fallback(androidx.media3.exoplayer.ExoPlayer p) {
    List<MediaItem> items = new ArrayList<>();
    for (Uri uri : new Uri[] {RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), Uri.parse("asset:///morning-blue.mp3")})
      items.add(new MediaItem.Builder().setMediaId(SOUND).setUri(uri)
          .setMediaMetadata(new MediaMetadata.Builder().setTitle("Cool Player").build()).build());
    p.setShuffleModeEnabled(false);
    PlayQueue.start(p, items, 0, 0);
  }

  /** Runs in the service, which may have been started just for this. */
  static void wake(PlaybackService service, String id) {
    JSONObject config = read(service, id);
    if (config == null) return;
    androidx.media3.exoplayer.ExoPlayer p = service.player;
    Library library = Library.catalog(service);
    List<Library.Track> songs = new ArrayList<>();
    for (Library.Track t : library.playlist(config.optString("name"))) if (!t.missing) songs.add(t);
    boolean mix = config.optBoolean("mix");
    if (songs.isEmpty() && p.getMediaItemCount() == 0) songs.addAll(library.page(0, library.tracks.size()));
    p.setRepeatMode(Player.REPEAT_MODE_OFF);
    p.setShuffleModeEnabled(mix);
    int volume = config.optInt("volume");
    AudioManager audio = service.getSystemService(AudioManager.class);
    try {
      if (volume > 0) audio.setStreamVolume(AudioManager.STREAM_MUSIC,
          Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * volume / 100), 0);
      else if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0)
        // Silence is the one thing an alarm must not play.
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 3), 0);
    } catch (SecurityException e) {
      android.util.Log.w("CoolPlayer", "Volume is locked by Do Not Disturb", e);
    }
    service.wake(config.optInt("fade"));
    if (!songs.isEmpty()) PlayQueue.start(p, PlayQueue.media(songs), mix ? new Random().nextInt(songs.size()) : 0, 0);
    else if (p.getMediaItemCount() > 0) {
      if (p.getPlaybackState() == Player.STATE_ENDED) p.seekToDefaultPosition(0);
      p.prepare();
      p.play();
    } else fallback(p);
    note(service, clock(service, config.optInt("hour"), config.optInt("minute")), "음악 알람이 울리고 있습니다", false,
        new Notification.Action[] {action(service, "again", String.format(AppLanguage.text(service, "%d분 뒤 다시"), SNOOZE), id), action(service, "stop", "끄기", id)});
  }

  private static Notification.Action action(Context c, String what, String label, String id) {
    Intent run = PlaybackCommands.command(c, c.getPackageName() + ".widget.wake_" + what).putExtra("alarm", id);
    return new Notification.Action.Builder(null, AppLanguage.text(c, label), PendingIntent.getForegroundService(c, 0, run,
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build();
  }

  static void answered(PlaybackService service, String id, boolean again) {
    service.player.pause();
    quiet(service);
    if (!again || read(service, id) == null) return;
    long at = System.currentTimeMillis() + SNOOZE * 60_000L;
    try {
      ring(service, at, intent(service, id, true));
    } catch (SecurityException e) {
      note(service, "음악 알람이 꺼져 있습니다", "알람 권한이 없어 울릴 수 없습니다. 앱에서 권한을 켜 주세요.", false, null);
    }
  }

  static void quiet(Context c) { c.getSystemService(NotificationManager.class).cancel(NOTE); }
}
