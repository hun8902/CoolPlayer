package com.coolplayer.android;

import android.content.*;
import android.net.Uri;
import android.widget.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class Mixdown {
  static short mix(int a, int b, int music, int voice) {
    return (short) Math.max(-32768, Math.min(32767, (a * music + b * voice) / 100));
  }

  static String render(
      File dest, Melody back, Melody mic, int delta, int music, int voice, AtomicBoolean cancel)
      throws Exception {
    int offset = delta * 16;
    int end = Math.max(back.count, mic.count - offset);
    StringBuilder csv = new StringBuilder("seconds,reference_hz,voice_hz,cents\n");
    try (LosslessWriter writer = new LosslessWriter(dest, false, cancel)) {
      writer.open(16000, 1);
      ByteBuffer data = ByteBuffer.allocate(3200).order(ByteOrder.LITTLE_ENDIAN);
      for (int i = 0; i < end; i += 1600) {
        AudioExport.check(cancel);
        data.clear();
        for (int j = i; j < Math.min(end, i + 1600); j++) {
          int k = j + offset;
          data.putShort(
              mix(
                  j < back.count ? back.pcm[j] : 0,
                  k >= 0 && k < mic.count ? mic.pcm[k] : 0,
                  music,
                  voice));
        }
        data.flip();
        writer.samples(data);
        double f = i + 640 <= back.count ? Melody.pitch(back.pcm, i) : 0;
        double g =
            i + offset >= 0 && i + offset + 640 <= mic.count
                ? Melody.pitch(mic.pcm, i + offset)
                : 0;
        csv.append(i / 16000.)
            .append(',')
            .append(Math.round(f))
            .append(',')
            .append(Math.round(g))
            .append(',');
        if (f > 0 && g > 0) csv.append(Math.round(1200 * Math.log(g / f) / Math.log(2)));
        csv.append('\n');
      }
      writer.finish();
    }
    return csv.toString();
  }

  static void show(Rehearsal r, Library.Track song, File recording) {
    show(r, song, recording, new int[] {0, 0, 40, 60});
  }

  /** @param set where the song starts in seconds, how many twentieths of a second the voice moves, two volumes */
  static void show(Rehearsal r, Library.Track song, File recording, int[] set) {
    MainActivity a = r.a;
    Panel panel = new Panel(a, "원곡과 합치고 음 비교하기");
    int last = song.duration > 0 ? (int) Math.max(1, (song.duration - 1) / 1000) : 3600;
    panel.slider("녹음을 시작한 원곡 위치", Math.min(last, set[0]), 0, last, n -> Library.time(n * 1000L), n -> set[0] = n);
    panel.slider("녹음 옮기기", set[1], -200, 200, n -> n == 0 ? "그대로"
        : String.format(a.tr(n > 0 ? "%.2f초 앞으로" : "%.2f초 뒤로"), Math.abs(n) / 20f), n -> set[1] = n);
    panel.note("합친 소리에서 목소리가 늦게 들리면 앞으로 옮기세요.");
    panel.slider("원곡 크기", set[2], 0, 100, n -> n + "%", n -> set[2] = n);
    panel.slider("녹음 크기", set[3], 0, 100, n -> n + "%", n -> set[3] = n);
    panel.show("합치기", () -> {
      start(r, song.copy(), recording, set);
      return null;
    });
  }

  /** How far from the song's note, in hundredths of a semitone, whichever octave was sung. */
  static double[] distance(String csv) {
    double total = 0;
    int pairs = 0;
    for (String row : csv.split("\n")) {
      String[] cells = row.split(",", -1);
      if (cells.length != 4 || cells[3].isEmpty() || cells[3].equals("cents")) continue;
      double off = Math.abs(Double.parseDouble(cells[3])) % 1200;
      total += Math.min(off, 1200 - off);
      pairs++;
    }
    return new double[] {pairs, pairs == 0 ? 0 : total / pairs};
  }

  static String verdict(double[] distance) {
    if (distance[0] < 5) return "비교할 만큼 또렷한 음을 찾지 못했습니다. 이어폰을 쓰고 조금 더 크게 불러 보세요.";
    if (distance[1] < 35) return "원곡과 음이 아주 잘 맞습니다.";
    if (distance[1] < 80) return "대체로 잘 맞습니다. 조금 벗어난 곳이 있습니다.";
    if (distance[1] < 150) return "음이 벗어난 곳이 꽤 있습니다. 어려운 부분을 구간 반복으로 연습해 보세요.";
    return "원곡과 다른 높이로 부른 곳이 많습니다. 녹음 위치가 맞는지도 확인해 보세요.";
  }

  static void start(
      Rehearsal r, Library.Track t, File file, int[] set) {
    MainActivity a = r.a;
    int from = set[0], shift = set[1] * 50, back = set[2], mic = set[3];
    AtomicBoolean stop = new AtomicBoolean();
    SheetDialog wait =
        new SheetDialog.Builder(a)
            .setTitle("원곡과 합치는 중")
            .setNegativeButton("중지", (x, w) -> stop.set(true))
            .show();
    wait.setOnCancelListener(x -> stop.set(true));
    a.io.execute(
        () -> {
          File output = null;
          try {
            Melody vocal = Melody.decode(a, Uri.fromFile(file), 0, 600, stop);
            int length = (vocal.count + 15999) / 16000;
            if (t.duration > 0)
              length = Math.min(length, (int) ((t.duration - from * 1000L + 999) / 1000));
            Melody music =
                Melody.decode(a, Uri.parse(t.uri), t.startMs + from * 1000L, length, stop);
            music.count = Math.min(music.count, vocal.count);
            File[] old =
                a.getCacheDir()
                    .listFiles(
                        f ->
                            f.getName().startsWith("mix-")
                                && f.getName().endsWith(".wav")
                                && f.lastModified() < System.currentTimeMillis() - 86400000L);
            if (old != null) for (File f : old) f.delete();
            output = File.createTempFile("mix-", ".wav", a.getCacheDir());
            String csv = render(output, music, vocal, shift, back, mic, stop);
            AudioExport.check(stop);
            File result = output;
            a.organizer.ui(
                () -> {
                  wait.dismiss();
                  if (stop.get()) {
                    result.delete();
                    return;
                  }
                  Panel panel = new Panel(a, "합친 결과");
                  TextView words = a.text(verdict(distance(csv)), 17, a.ink);
                  words.setPadding(a.dp(4), 0, a.dp(4), a.dp(8));
                  words.setLineSpacing(a.dp(3), 1);
                  panel.view(words);
                  panel.note("반주가 적고 한 사람이 부른 부분일수록 정확합니다.");
                  panel.action("play", "합친 소리 듣기", () -> r.listen(result));
                  panel.action("settings", "다시 맞추기", () -> {
                    panel.dismiss();
                    show(r, t, file, set);
                  });
                  panel.action("export", "합친 소리 저장", () -> {
                    r.export = result;
                    a.startActivityForResult(
                        new Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .setType("audio/wav")
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .putExtra(Intent.EXTRA_TITLE, "CoolPlayer-mix.wav"),
                        308);
                  });
                  panel.action("export", "음 비교표 저장 (CSV)", () -> r.s.writeText("Pitch.csv", csv));
                  panel.show();
                });
          } catch (Exception e) {
            if (output != null) output.delete();
            a.organizer.ui(wait::dismiss);
            if (!stop.get()) a.toast("녹음과 원곡을 확인하세요");
          }
        });
  }
}
