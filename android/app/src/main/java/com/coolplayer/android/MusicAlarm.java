package com.coolplayer.android;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.*;
import java.util.*;
import org.json.*;

public final class MusicAlarm extends BroadcastReceiver {
  static final String FIRE = "com.coolplayer.android.FIRE";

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

  static PendingIntent intent(Context c, String id) {
    return PendingIntent.getBroadcast(
        c,
        0,
        new Intent(c, MusicAlarm.class)
            .setAction(FIRE)
            .setData(Uri.parse("coolalarm://time/" + id)),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
  }

  static void schedule(Context c, String id, JSONObject config) throws Exception {
    if (!allowed(c)) throw new SecurityException();
    long at =
        next(
            Calendar.getInstance(),
            config.getInt("hour"),
            config.getInt("minute"),
            config.getString("days"));
    config.put("at", at);
    c.getSystemService(AlarmManager.class)
        .setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(c, id));
    prefs(c).edit().putString(id, config.toString()).apply();
  }

  static void list(Studio s) {
    MainActivity a = s.a;
    List<String> ids = new ArrayList<>(prefs(a).getAll().keySet());
    List<String> rows = new ArrayList<>(Arrays.asList("음악 알람 추가", "Tasker 연동"));
    for (String id : ids)
      try {
        JSONObject entry = new JSONObject(prefs(a).getString(id, ""));
        rows.add(
            android.text.format.DateFormat.format("MM/dd HH:mm", entry.getLong("at"))
                + " · "
                + entry.getString("name")
                + " · "
                + (entry.getString("days").isEmpty() ? "한 번" : entry.getString("days")));
      } catch (Exception e) {
        rows.add("알람 정보 확인");
      }
    s.menu(
        allowed(a) ? "음악 알람 · 미디어 음량 사용" : "정확한 알람 권한 필요",
        rows.toArray(new String[0]),
        i -> {
          if (i == 1) {
            Tasker.setup(s);
            return;
          }
          if (i >= 2) {
            String id = ids.get(i - 2);
            s.confirm(
                "알람 삭제",
                rows.get(i),
                () -> {
                  a.getSystemService(AlarmManager.class).cancel(intent(a, id));
                  prefs(a).edit().remove(id).apply();
                });
            return;
          }
          if (Build.VERSION.SDK_INT >= 31 && !allowed(a)) {
            s.confirm(
                "정확한 알람 허용",
                "기기 설정에서 허용한 뒤 알람을 추가하세요.",
                () -> {
                  try {
                    a.startActivity(
                        new Intent(
                            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            Uri.parse("package:" + a.getPackageName())));
                  } catch (Exception e) {
                    a.toast("설정에서 알람 권한을 확인하세요");
                  }
                });
            return;
          }
          s.pickList(
              name ->
                  s.form(
                      "현재 미디어 음량까지 재생 · 무음 상태에서는 들리지 않습니다",
                      Studio.parts("시 0~23|분 0~59|반복 숫자 월1~일7 · 비우면 한 번|점점 크게 0~120초"),
                      new String[] {"7", "00", "12345", "30"},
                      v -> {
                        try {
                          int h = Integer.parseInt(v[0]),
                              m = Integer.parseInt(v[1]),
                              fade = Integer.parseInt(v[3]);
                          if (h < 0
                              || h > 23
                              || m < 0
                              || m > 59
                              || fade < 0
                              || fade > 120
                              || !v[2].matches("[1-7]{0,7}")
                              || a.library.playlist(name).isEmpty())
                            throw new IllegalArgumentException();
                          JSONObject config =
                              new JSONObject()
                                  .put("name", name)
                                  .put("hour", h)
                                  .put("minute", m)
                                  .put("days", v[2])
                                  .put("fade", fade);
                          schedule(a, UUID.randomUUID().toString(), config);
                          list(s);
                        } catch (Exception e) {
                          a.toast("시간, 요일, 재생목록과 알람 권한을 확인하세요");
                        }
                      }));
        });
  }

  public void onReceive(Context c, Intent in) {
    if (FIRE.equals(in.getAction()) && in.getData() != null) {
      String id = in.getData().getLastPathSegment();
      try {
        JSONObject config = new JSONObject(prefs(c).getString(id, ""));
        if (config.getString("days").isEmpty()) prefs(c).edit().remove(id).apply();
        else schedule(c, id, config);
        c.startForegroundService(
            PlaybackCommands.command(c, c.getPackageName() + ".widget.playlist")
                .putExtra("playlist", config.getString("name"))
                .putExtra("wake", config.getInt("fade")));
      } catch (Exception e) {
        Toast.makeText(c, "음악 알람 실행 실패", Toast.LENGTH_LONG).show();
      }
    } else
      for (String id : prefs(c).getAll().keySet())
        try {
          schedule(c, id, new JSONObject(prefs(c).getString(id, "")));
        } catch (Exception ignored) {
        }
  }
}
