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
    r.s.form(
        "곡과 녹음 믹싱 · 16 kHz 모노 WAV",
        Studio.parts("원곡 시작 위치 (초)|녹음 지연 보정 ms · 양수는 앞당김|원곡 음량 %|녹음 음량 %"),
        new String[] {"0", "0", "40", "60"},
        v -> {
          try {
            int from = Integer.parseInt(v[0]),
                shift = Integer.parseInt(v[1]),
                back = Integer.parseInt(v[2]),
                mic = Integer.parseInt(v[3]);
            if (from < 0
                || from > 86400
                || shift < -10000
                || shift > 10000
                || back < 0
                || back > 100
                || mic < 0
                || mic > 100
                || song.duration > 0 && from * 1000L >= song.duration)
              throw new IllegalArgumentException();
            start(r, song.copy(), recording, from, shift, back, mic);
          } catch (Exception e) {
            r.a.toast("곡 범위, 지연 ±10000 ms, 음량 0~100%를 확인하세요");
          }
        });
  }

  static void start(
      Rehearsal r, Library.Track t, File file, int from, int shift, int back, int mic) {
    MainActivity a = r.a;
    AtomicBoolean stop = new AtomicBoolean();
    SheetDialog wait =
        new SheetDialog.Builder(a)
            .setTitle("음정 비교 및 믹싱 중")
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
                  int pairs = 0;
                  double total = 0;
                  for (String row : csv.split("\n")) {
                    String[] cells = row.split(",");
                    if (cells.length == 4 && !cells[3].equals("cents")) {
                      pairs++;
                      total += Math.abs(Double.parseDouble(cells[3]));
                    }
                  }
                  String summary =
                      pairs == 0
                          ? "비교 가능한 음정이 없습니다"
                          : pairs + "구간 · 평균 절대 차이 " + Math.round(total / pairs) + "센트";
                  r.s.menu(
                      summary + " · 단일 선율 기준 추정",
                      Studio.parts("믹스 듣기|믹스 WAV 저장|음정 비교 CSV 저장|다시 조절"),
                      i -> {
                        if (i == 0) r.listen(result);
                        if (i == 1) {
                          r.export = result;
                          a.startActivityForResult(
                              new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                  .setType("audio/wav")
                                  .addCategory(Intent.CATEGORY_OPENABLE)
                                  .putExtra(Intent.EXTRA_TITLE, "CoolPlayer-mix.wav"),
                              308);
                        }
                        if (i == 2) r.s.writeText("Pitch.csv", csv);
                        if (i == 3) {
                          result.delete();
                          show(r, t, file);
                        }
                      });
                });
          } catch (Exception e) {
            if (output != null) output.delete();
            a.organizer.ui(wait::dismiss);
            if (!stop.get()) a.toast("녹음과 원곡을 확인하세요");
          }
        });
  }
}
