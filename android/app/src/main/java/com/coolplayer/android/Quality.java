package com.coolplayer.android;

import android.net.Uri;
import android.widget.TextView;
import com.coolplayer.android.Library.Track;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Measures decoded samples before EQ or replay gain. No source files or tags are changed. */
final class Quality implements AudioExport.Sink {
  final Signal signal = new Signal();
  long frames, hot, firstHot = -1, firstSound = -1, lastSound = -1;
  double left, right, cross, sumL, sumR;
  int rate, channels;

  public void open(int hz, int count) {
    rate = hz;
    channels = count;
    signal.open(hz, count);
  }

  public void samples(ByteBuffer b) {
    signal.samples(b.duplicate().order(b.order()));
    while (b.remaining() >= 2 * channels) {
      int x = b.getShort(), y = channels == 1 ? x : b.getShort();
      int max = Math.max(Math.abs(x), Math.abs(y));
      if (max >= 32766) {
        if (firstHot < 0) firstHot = frames;
        hot++;
      }
      if (max > 32) {
        if (firstSound < 0) firstSound = frames;
        lastSound = frames;
      }
      double l = x / 32768., r = y / 32768.;
      left += l * l;
      right += r * r;
      cross += l * r;
      sumL += l;
      sumR += r;
      frames++;
    }
  }

  public void finish() {
    signal.finish();
  }

  double correlation() {
    double vl = left - sumL * sumL / frames, vr = right - sumR * sumR / frames;
    if (channels == 1 || vl <= 1e-10 || vr <= 1e-10) return Double.NaN;
    return Math.max(-1, Math.min(1, (cross - sumL * sumR / frames) / Math.sqrt(vl * vr)));
  }

  double rms() {
    return 10 * Math.log10(Math.max(1e-12, (left + right) / (2 * frames)));
  }

  String report() {
    double corr = correlation();
    StringBuilder b =
        new StringBuilder(
            String.format(
                Locale.ROOT,
                "%d Hz · %d ch · %.2f초\n"
                    + "통합 음량 %.1f LUFS\n"
                    + "샘플 피크 %.2f dBFS\n"
                    + "전체 RMS %.2f dBFS\n"
                    + "피크와 RMS 차이 %.2f dB\n"
                    + "포화 후보 %,d 프레임",
                rate,
                channels,
                frames / (double) rate,
                signal.loudness,
                signal.peakDb,
                rms(),
                signal.peakDb - rms(),
                hot));
    if (firstHot >= 0)
      b.append(String.format(Locale.ROOT, " · 첫 위치 %.3f초", firstHot / (double) rate));
    if (channels == 2) {
      b.append(
          String.format(
              Locale.ROOT,
              "\n좌우 RMS %.1f / %.1f dBFS",
              10 * Math.log10(Math.max(1e-12, left / frames)),
              10 * Math.log10(Math.max(1e-12, right / frames))));
      if (Double.isFinite(corr)) b.append(String.format(Locale.ROOT, "\n좌우 상관계수 %.3f", corr));
      if (corr < -.5) b.append("\n모노로 합치면 소리가 작아질 수 있습니다.");
    }
    if (firstSound < 0) b.append("\n전체 구간이 −60 dBFS 이하입니다.");
    else
      b.append(
          String.format(
              Locale.ROOT,
              "\n앞뒤 무음 %.3f / %.3f초",
              firstSound / (double) rate,
              (frames - lastSound - 1) / (double) rate));
    return b.append(
            "\n\n"
                + "첫 오디오 트랙을 16비트 PCM으로 변환해 측정했습니다. 다채널은 스테레오로 합칩니다. 무음 기준은 약 −60 dBFS입니다. 최대치 부근의"
                + " 샘플은 실제 왜곡을 확정하지 않습니다.")
        .toString();
  }

  static void show(Studio s, Track source) {
    Track t = source.copy();
    MainActivity a = s.a;
    AtomicBoolean cancel = new AtomicBoolean();
    TextView v = a.text("파일을 읽는 중", 15, a.ink);
    SheetDialog d =
        new SheetDialog.Builder(a)
            .setTitle("음원 품질 분석")
            .setView(v)
            .setNegativeButton("중지", (x, w) -> cancel.set(true))
            .show();
    d.setOnDismissListener(x -> cancel.set(true));
    a.io.execute(
        () -> {
          try {
            Quality q = new Quality();
            int[] prev = {-1};
            AudioExport.decode(
                a,
                Uri.parse(t.uri),
                t.startMs,
                t.startMs + (t.duration > 0 ? t.duration : 86400000L),
                q,
                cancel,
                n -> {
                  if (n != prev[0] && t.duration > 0) {
                    prev[0] = n;
                    a.organizer.ui(
                        () ->
                            v.setText(
                                java.text.NumberFormat.getPercentInstance().format(n / 100.0)));
                  }
                });
            String report = q.report();
            a.organizer.ui(
                () -> {
                  if (cancel.get() || !d.isShowing()) return;
                  d.dismiss();
                  new SheetDialog.Builder(a)
                      .setTitle(t.title)
                      .setMessage(report)
                      .setPositiveButton("닫기", null)
                      .setNeutralButton(
                          "보고서 저장",
                          (x, w) -> s.writeText("Quality.txt", Studio.label(t) + "\n" + report))
                      .show();
                });
          } catch (Exception e) {
            a.organizer.ui(
                () -> {
                  if (cancel.get() || !d.isShowing()) return;
                  d.dismiss();
                  a.toast("오디오를 읽지 못했습니다. 파일과 권한을 확인하세요.");
                });
          }
        });
  }
}
