package com.coolplayer.android;

import android.net.Uri;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Estimate editable line starts from 50 ms audio activity and text lengths, locally. */
final class LyricTiming implements AudioExport.Sink {
  final float[] power;
  int channels, frame, count, index;
  double energy;

  LyricTiming(long duration) {
    power = new float[(int) (duration / 50) + 4];
  }

  public void open(int rate, int ch) {
    channels = ch;
    frame = Math.max(1, rate / 20);
  }

  public void samples(ByteBuffer pcm) {
    while (pcm.remaining() >= channels * 2 && index < power.length) {
      int v = pcm.getShort();
      if (channels == 2) v = (v + pcm.getShort()) / 2;
      energy += (double) v * v;
      if (++count == frame) {
        power[index++] = (float) Math.sqrt(energy / frame);
        count = 0;
        energy = 0;
      }
    }
  }

  public void finish() {}

  String align(String raw) throws IOException {
    ArrayList<String> lines = new ArrayList<>();
    int sum = 0;
    for (String row : raw.split("\\r?\\n")) {
      if (LyricData.META.matcher(row.trim()).matches()) continue;
      String words = LyricData.STAMP.matcher(row).replaceAll("").trim();
      if (words.isEmpty()) continue;
      lines.add(words);
      sum += weight(words);
    }
    if (lines.isEmpty() || lines.size() > 1500 || index < lines.size() * 5) throw new IOException();
    float[] sorted = Arrays.copyOf(power, index);
    Arrays.sort(sorted);
    double gate = sorted[(index * 8) / 10] * .19;
    if (gate < 1) throw new IOException();
    double[] activity = new double[index + 1];
    for (int i = 0; i < index; i++)
      activity[i + 1] = activity[i] + Math.min(1, Math.max(0, power[i] / gate - .4));
    if (activity[index] < lines.size()) throw new IOException();
    int cursor = 0, units = 0, previous = -5;
    StringBuilder out = new StringBuilder();
    for (int n = 0; n < lines.size(); n++) {
      double target = activity[index] * units / sum;
      while (cursor < index - 1 && activity[cursor + 1] <= target) cursor++;
      int min = previous + 5, max = index - 5 * (lines.size() - n);
      int ideal = Math.max(min, Math.min(max, cursor)), best = ideal;
      double score = -Double.MAX_VALUE;
      for (int j = Math.max(min, ideal - 30); j <= Math.min(max, ideal + 30); j++) {
        double attack =
            (power[j] + power[j + 1] - power[Math.max(0, j - 1)] - power[Math.max(0, j - 2)])
                / gate;
        double value = Math.min(5, attack) - Math.abs(j - ideal) * .15;
        if (value > score) {
          score = value;
          best = j;
        }
      }
      String text = lines.get(n);
      out.append('[').append(Chapters.time(best * 50L)).append(']').append(text).append('\n');
      previous = best;
      units += weight(text);
    }
    return out.toString();
  }

  static int weight(String s) {
    return Math.max(4, Math.min(48, LyricData.norm(s.split(" ／ ", 2)[0]).length()));
  }

  static void draft(MainActivity a, Track t) {
    if (t.lyrics.trim().isEmpty() || t.duration < 1000 || t.duration > 1800000 || t.missing) {
      a.toast("가사가 있는 30분 이내 곡을 선택하세요. 원본 파일도 필요합니다.");
      return;
    }
    AtomicBoolean stop = new AtomicBoolean();
    SheetDialog progress =
        new SheetDialog.Builder(a)
            .setTitle("가사 싱크를 맞추는 중…")
            .setView(new android.widget.ProgressBar(a))
            .setMessage("음량과 가사 길이로 각 줄의 시작 시간을 계산합니다. 저장하기 전에 노래에 맞는지 확인하세요.")
            .setNegativeButton("취소", (d, w) -> stop.set(true))
            .show();
    progress.setOnDismissListener(d -> stop.set(true));
    a.batchIo.execute(
        () -> {
          try {
            LyricTiming sink = new LyricTiming(t.duration);
            AudioExport.decode(
                a, Uri.parse(t.uri), t.startMs, t.startMs + t.duration, sink, stop, p -> {});
            String draft = sink.align(t.lyrics);
            a.runOnUiThread(
                () -> {
                  if (a.destroyed || stop.get()) return;
                  progress.dismiss();
                  Lyrics.Result r =
                      Lyrics.Result.of(
                          "시간 추정", "", t.title, t.artist, t.album, t.duration / 1000d, draft);
                  r.reason = "음량 기반 초안 · 저장 후 줄별 보정 가능";
                  a.lyricTools.compare(t, r, () -> {});
                });
          } catch (Exception e) {
            a.runOnUiThread(
                () -> {
                  if (!a.destroyed && !stop.get()) {
                    progress.dismiss();
                    a.toast("시간을 추정할 수 없습니다. 들으며 줄별 시간 찍기를 이용하세요");
                  }
                });
          }
        });
  }
}
