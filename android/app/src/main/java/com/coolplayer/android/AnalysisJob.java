package com.coolplayer.android;

import android.app.job.*;
import android.content.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Each completed measurement is a persistent checkpoint, also after process death. */
public final class AnalysisJob extends JobService {
  static final int ID = 16101;

  static SharedPreferences prefs(Context c) {
    return c.getSharedPreferences("batch", 0);
  }

  static boolean pending(Context c) {
    return c.getSystemService(JobScheduler.class).getPendingJob(ID) != null;
  }

  static String status(Context c) {
    return prefs(c).getString("state", "완료된 곡은 파일이 바뀔 때만 다시 분석합니다.");
  }

  static void launch(Context c) {
    boolean charge = c.getSharedPreferences("settings", 0).getBoolean("chargeOnly", false);
    JobInfo task =
        new JobInfo.Builder(ID, new ComponentName(c, AnalysisJob.class))
            .setRequiresCharging(charge)
            .setPersisted(true)
            .setMinimumLatency(0)
            .build();
    int code = c.getSystemService(JobScheduler.class).schedule(task);
    prefs(c)
        .edit()
        .putString("state", code == 0 ? "예약 실패" : charge ? "충전 중에 분석합니다" : "분석 대기 중")
        .apply();
  }

  static void pause(Context c) {
    c.getSystemService(JobScheduler.class).cancel(ID);
    prefs(c).edit().putString("state", "일시 정지 · " + status(c)).apply();
  }

  AtomicBoolean current;

  public boolean onStartJob(JobParameters p) {
    AtomicBoolean stop = current = new AtomicBoolean();
    Context c = getApplicationContext();
    new Thread(
            () -> {
              int count = 0, failed = 0;
              try {
                Library lib = Library.catalog(c);
                java.util.List<Library.Track> songs = lib.page(0, lib.tracks.size());
                for (Library.Track t : songs) {
                  if (stop.get()) return;
                  try {
                    AnalysisStore.work
                        .submit(
                            () -> {
                              AnalysisStore.analyze(c, t, stop);
                              return true;
                            })
                        .get();
                  } catch (Exception e) {
                    failed++;
                  }
                  if (stop.get()) return;
                  count++;
                  if (count % 10 == 0 || count == 1) {
                    prefs(c)
                        .edit()
                        .putString("state", count + " / " + songs.size() + " · 실패 " + failed)
                        .apply();
                    AnalysisStore.notifyPlayer();
                  }
                }
                if (!stop.get())
                  prefs(c)
                      .edit()
                      .putString("state", "분석 완료 " + (count - failed) + "곡 · 실패 " + failed + "곡")
                      .apply();
              } finally {
                if (!stop.get()) {
                  AnalysisStore.notifyPlayer();
                  jobFinished(p, false);
                }
              }
            },
            "CoolPlayer-analysis")
        .start();
    return true;
  }

  public boolean onStopJob(JobParameters p) {
    if (current != null) current.set(true);
    return true;
  }
}
