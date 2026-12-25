package com.coolplayer.android;

import android.os.SystemClock;
import android.view.View;
import android.widget.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Progress through many songs, with the time that is left once a few of them have been done. */
final class Waiting {
  private final MainActivity a;
  private final SheetDialog sheet;
  private final TextView count, song;
  private final ProgressBar bar;
  private final AtomicBoolean stop;
  private final long since = SystemClock.elapsedRealtime();
  private int begun = -1;
  private boolean closing;
  /** Closed without asking for the results so far. */
  volatile boolean left;

  Waiting(MainActivity a, String title, String enough, AtomicBoolean stop) {
    this.a = a;
    this.stop = stop;
    LinearLayout box = a.column();
    count = a.text("준비하는 중", 15, a.ink);
    song = a.text("", 13, a.muted);
    song.setSingleLine();
    song.setEllipsize(android.text.TextUtils.TruncateAt.END);
    bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    bar.setProgressTintList(android.content.res.ColorStateList.valueOf(a.accent));
    bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    box.addView(count);
    a.space(box, 6);
    box.addView(song);
    a.space(box, 12);
    box.addView(bar);
    sheet = new SheetDialog.Builder(a).setTitle(title).setView(box)
        .setPositiveButton(enough, (d, w) -> { closing = true; stop.set(true); })
        .setNegativeButton("취소", (d, w) -> { })
        .show();
    sheet.setOnDismissListener(d -> {
      if (closing) return;
      left = true;
      stop.set(true);
    });
  }

  void at(int done, int total, String name) {
    long passed = SystemClock.elapsedRealtime() - since;
    a.organizer.ui(() -> {
      if (begun < 0) begun = done;
      String words = String.format(a.tr("%1$d / %2$d곡"), done + 1, total);
      int past = done - begun;
      if (past >= 3) words += " · " + remaining(a, passed / past * (total - done));
      count.setText(words);
      song.setText(name);
      bar.setMax(total);
      bar.setProgress(done);
    });
  }

  static String remaining(MainActivity a, long ms) {
    if (ms < 60_000) return a.tr("1분 안에 끝납니다");
    long minutes = (ms + 59_999) / 60_000;
    return minutes < 60 ? String.format(a.tr("약 %d분 남음"), minutes)
        : String.format(a.tr("약 %1$d시간 %2$d분 남음"), minutes / 60, minutes % 60);
  }

  void close() {
    closing = true;
    sheet.dismiss();
  }
}
