package com.coolplayer.android;

import android.content.res.ColorStateList;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.*;

/** Title, position and playback keys for the players that live in a sheet. */
final class TransportBar {
  interface Control {
    void toggle();
    void step(int by);
    void seek(int ms);
  }

  final LinearLayout view;
  final TextView title;
  private final MainActivity a;
  private final TextView elapsed, whole, key;
  private final SeekBar seek;
  private boolean dragging;

  TransportBar(MainActivity a, Control c) {
    this.a = a;
    view = a.column();
    view.setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(4));
    view.setBackground(a.shape(a.card, 18));
    title = a.text("", 15, a.ink);
    title.setMaxLines(1);
    title.setEllipsize(TextUtils.TruncateAt.END);
    view.addView(title);
    elapsed = a.text("0:00", 12, a.muted);
    whole = a.text("0:00", 12, a.muted);
    seek = new SeekBar(a);
    seek.setProgressTintList(ColorStateList.valueOf(a.accent));
    seek.setThumbTintList(ColorStateList.valueOf(a.accent));
    seek.setContentDescription(a.tr("재생 위치"));
    seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      @Override public void onProgressChanged(SeekBar s, int at, boolean user) {
        if (!user) return;
        elapsed.setText(Library.time(at));
        // TalkBack moves the bar without a drag.
        if (!dragging) c.seek(at);
      }
      @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }
      @Override public void onStopTrackingTouch(SeekBar s) {
        dragging = false;
        c.seek(s.getProgress());
      }
    });
    view.addView(seek, new LinearLayout.LayoutParams(-1, a.dp(48)));
    LinearLayout times = a.row();
    times.addView(elapsed, new LinearLayout.LayoutParams(0, -2, 1));
    times.addView(whole);
    view.addView(times);
    LinearLayout keys = a.row();
    keys.setGravity(Gravity.CENTER);
    keys.addView(a.icon("previous", a.tr("이전 곡"), () -> c.step(-1)), new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));
    key = a.icon("play", a.tr("재생"), c::toggle);
    LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(a.dp(56), a.dp(56));
    middle.setMargins(a.dp(20), 0, a.dp(20), 0);
    keys.addView(key, middle);
    keys.addView(a.icon("next", a.tr("다음 곡"), () -> c.step(1)), new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));
    view.addView(keys);
  }

  void show(boolean playing, int at, int length) {
    a.setIcon(key, playing ? "pause" : "play", a.accent, 26);
    key.setContentDescription(a.tr(playing ? "일시정지" : "재생"));
    seek.setEnabled(length > 0);
    whole.setText(Library.time(length));
    if (dragging) return;
    seek.setMax(Math.max(1, length));
    seek.setProgress(at);
    elapsed.setText(Library.time(at));
    if (Build.VERSION.SDK_INT >= 30) seek.setStateDescription(Library.time(at) + " / " + Library.time(length));
  }
}
