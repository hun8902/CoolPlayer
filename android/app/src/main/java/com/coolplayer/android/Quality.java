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
    return report(java.util.function.UnaryOperator.identity());
  }

  String report(java.util.function.UnaryOperator<String> words) {
    double corr = correlation();
    StringBuilder b =
        new StringBuilder(
            String.format(
                Locale.ROOT,
                words.apply("%d Hz · %d ch · %.2f초\n"
                    + "통합 음량 %.1f LUFS\n"
                    + "샘플 피크 %.2f dBFS\n"
                    + "전체 RMS %.2f dBFS\n"
                    + "피크와 RMS 차이 %.2f dB\n"
                    + "포화 후보 %,d 프레임"),
                rate,
                channels,
                frames / (double) rate,
                signal.loudness,
                signal.peakDb,
                rms(),
                signal.peakDb - rms(),
                hot));
    if (firstHot >= 0)
      b.append(String.format(Locale.ROOT, words.apply(" · 첫 위치 %.3f초"), firstHot / (double) rate));
    if (channels == 2) {
      b.append(
          String.format(
              Locale.ROOT,
              words.apply("\n좌우 RMS %.1f / %.1f dBFS"),
              10 * Math.log10(Math.max(1e-12, left / frames)),
              10 * Math.log10(Math.max(1e-12, right / frames))));
      if (Double.isFinite(corr)) b.append(String.format(Locale.ROOT, words.apply("\n좌우 상관계수 %.3f"), corr));
      if (corr < -.5) b.append(words.apply("\n모노로 합치면 소리가 작아질 수 있습니다."));
    }
    if (firstSound < 0) b.append(words.apply("\n전체 구간이 −60 dBFS 이하입니다."));
    else
      b.append(
          String.format(
              Locale.ROOT,
              words.apply("\n앞뒤 무음 %.3f / %.3f초"),
              firstSound / (double) rate,
              (frames - lastSound - 1) / (double) rate));
    return b.append(words.apply(
            "\n\n"
                + "첫 오디오 트랙을 16비트 PCM으로 변환해 측정했습니다. 다채널은 스테레오로 합칩니다. 무음 기준은 약 −60 dBFS입니다. 최대치 부근의"
                + " 샘플은 실제 왜곡을 확정하지 않습니다."))
        .toString();
  }

  /** What the numbers mean for the listener, in one sentence. */
  String verdict(int bits, int sampleRate) {
    if (firstSound < 0) return "소리가 거의 들어 있지 않은 파일입니다.";
    if (channels == 2 && Math.min(left, right) < Math.max(left, right) * 1e-4)
      return "한쪽에서만 소리가 나는 파일입니다.";
    if (hot > Math.max(20, frames / 20000))
      return "소리가 너무 크게 담겨 있어 큰 부분이 조금 찌그러져 들릴 수 있습니다.";
    if (correlation() < -.5) return "스피커 하나로 들으면 소리가 작아질 수 있는 파일입니다.";
    if (signal.peakDb - rms() < 8 && signal.loudness > -9)
      return "문제는 없지만, 작은 소리와 큰 소리의 차이가 적게 만들어진 음원입니다.";
    if (signal.peakDb < -20) return "문제는 없지만, 소리가 작게 담긴 파일입니다. 음량 평준화를 켜면 편하게 들을 수 있습니다.";
    return bits > 16 || sampleRate > 48000 ? "문제를 찾지 못했습니다. CD보다 자세하게 담긴 고음질 음원입니다."
        : "문제를 찾지 못했습니다. 그대로 들으셔도 좋습니다.";
  }

  static void show(Studio s, Track source) {
    Track t = source.copy();
    MainActivity a = s.a;
    AtomicBoolean cancel = new AtomicBoolean();
    Panel wait = new Panel(a, "음원 품질 분석");
    TextView percent = a.text("파일을 읽는 중", 15, a.ink);
    percent.setPadding(a.dp(4), 0, a.dp(4), a.dp(12));
    wait.view(percent);
    android.widget.ProgressBar bar =
        new android.widget.ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    bar.setMax(100);
    bar.setIndeterminate(t.duration <= 0);
    wait.view(bar);
    wait.onClose(() -> cancel.set(true));
    wait.also("중지", () -> cancel.set(true));
    SheetDialog d = wait.show();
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
                    a.organizer.ui(() -> bar.setProgress(n));
                  }
                });
            String report = q.report(a::tr), verdict = q.verdict(t.bitDepth, t.sampleRate);
            a.organizer.ui(
                () -> {
                  if (cancel.get() || !d.isShowing()) return;
                  d.dismiss();
                  result(s, t, q, verdict, report);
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

  private static void result(Studio s, Track t, Quality q, String verdict, String report) {
    MainActivity a = s.a;
    Panel panel = new Panel(a, "음원 품질 분석");
    TextView words = a.text(verdict, 19, a.ink);
    words.setTypeface(null, android.graphics.Typeface.BOLD);
    words.setLineSpacing(a.dp(3), 1);
    words.setPadding(a.dp(4), 0, a.dp(4), a.dp(10));
    panel.view(words);
    TextView name = a.text("", 13, a.muted);
    name.setText(Studio.label(t));
    name.setPadding(a.dp(4), 0, a.dp(4), a.dp(4));
    panel.view(name);
    panel.section("한눈에 보기");
    String[][] facts = {
      {"담긴 방식", t.format + (t.bitDepth > 0 ? " · " + t.bitDepth + "bit" : "")
          + String.format(Locale.ROOT, " · %.4g kHz", (t.sampleRate > 0 ? t.sampleRate : q.rate) / 1000f)},
      {"소리 크기", a.tr(q.signal.loudness < -20 ? "작은 편" : q.signal.loudness < -11 ? "보통" : "큰 편")},
      {"큰 소리와 작은 소리의 차이", a.tr(q.signal.peakDb - q.rms() < 8 ? "적은 편" : q.signal.peakDb - q.rms() < 16 ? "보통" : "큰 편")},
      {"최대 크기에 닿은 부분", q.hot == 0 ? a.tr("없음")
          : String.format(a.tr("%s초"), String.format(Locale.ROOT, "%.3f", q.hot / (double) q.rate))},
      {"앞뒤 빈 소리", q.firstSound < 0 ? "–" : String.format(a.tr("앞 %1$s초 · 뒤 %2$s초"),
          String.format(Locale.ROOT, "%.1f", q.firstSound / (double) q.rate),
          String.format(Locale.ROOT, "%.1f", (q.frames - q.lastSound - 1) / (double) q.rate))}
    };
    for (String[] fact : facts) {
      android.widget.LinearLayout row = a.row();
      row.setPadding(a.dp(4), a.dp(9), a.dp(4), a.dp(9));
      row.addView(a.text(fact[0], 14, a.muted), new android.widget.LinearLayout.LayoutParams(0, -2, 1));
      TextView value = a.text("", 14, a.ink);
      value.setText(fact[1]);
      value.setPadding(a.dp(12), 0, 0, 0);
      row.addView(value);
      panel.view(row);
    }
    panel.section("자세한 수치");
    panel.note(report);
    panel.also("보고서 저장", () -> s.writeText("Quality.txt", Studio.label(t) + "\n" + a.tr(verdict) + "\n\n" + report));
    panel.show();
  }
}
