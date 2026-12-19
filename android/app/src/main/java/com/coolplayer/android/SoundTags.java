package com.coolplayer.android;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.tensorflow.lite.Interpreter;

final class SoundTags {
  final String[] labels;
  final double[] score = new double[521];
  final List<String> scenes = new ArrayList<>();
  int windows;

  SoundTags(Context c, Melody pcm, AtomicBoolean cancel) throws Exception {
    try (InputStream in = c.getAssets().open("yamnet_labels.txt")) {
      labels = new String(Library.readBytes(in, 32000), StandardCharsets.UTF_8).split("\\r?\\n");
    }
    ByteBuffer model;
    try (InputStream in = c.getAssets().open("yamnet.tflite")) {
      byte[] weights = Library.readBytes(in, 6000000);
      model = ByteBuffer.allocateDirect(weights.length).order(ByteOrder.nativeOrder());
      model.put(weights);
      model.rewind();
    }
    try (Interpreter engine = new Interpreter(model, new Interpreter.Options().setNumThreads(2))) {
      int n = engine.getInputTensor(0).numElements();
      if (n < 8000
          || n > 64000
          || labels.length != 521
          || engine.getOutputTensor(0).numElements() != 521) throw new IOException();
      ByteBuffer samples = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder());
      ByteBuffer out = ByteBuffer.allocateDirect(521 * 4).order(ByteOrder.nativeOrder());
      for (int pos = 0; pos < pcm.count; pos += n) {
        AudioExport.check(cancel);
        samples.rewind();
        out.rewind();
        for (int j = pos; j < pos + n; j++)
          samples.putFloat(j < pcm.count ? pcm.pcm[j] / 32768f : 0);
        samples.rewind();
        engine.run(samples, out);
        for (int i = 0; i < 521; i++) score[i] += out.getFloat(i * 4);
        if (scenes.size() < 40) {
          String kind =
              out.getFloat(62 * 4) > .35
                  ? "박수"
                  : out.getFloat(61 * 4) > .45 ? "환호" : out.getFloat(0) > .65 ? "말소리" : "";
          if (!kind.isEmpty()) scenes.add(Library.time(pos * 1000L / 16000) + " " + kind);
        }
        windows++;
      }
      for (int i = 0; i < 521; i++) score[i] /= Math.max(1, windows);
    }
  }

  List<Integer> top(int from, int to) {
    List<Integer> ids = new ArrayList<>();
    for (int i = from; i <= to; i++) if (score[i] >= .005) ids.add(i);
    ids.sort(Comparator.comparingDouble(i -> -score[i]));
    return ids.subList(0, Math.min(3, ids.size()));
  }

  String describe(List<Integer> ids) {
    StringBuilder b = new StringBuilder();
    for (int i : ids)
      b.append(String.format(Locale.ROOT, "%s  %.1f%%\n", labels[i], score[i] * 100));
    return ids.isEmpty() ? "뚜렷한 후보 없음\n" : b.toString();
  }

  static void show(Studio s, Library.Track t) {
    MainActivity a = s.a;
    AtomicBoolean stop = new AtomicBoolean();
    SheetDialog d =
        new SheetDialog.Builder(a)
            .setTitle("기기에서 장르·악기 분석 중")
            .setMessage("곡 앞부분 최대 90초")
            .setNegativeButton("중지", (x, w) -> stop.set(true))
            .show();
    d.setOnCancelListener(x -> stop.set(true));
    a.io.execute(
        () -> {
          try {
            Melody pcm =
                Melody.decode(
                    a,
                    Uri.parse(t.uri),
                    t.startMs,
                    t.duration > 0 ? (int) Math.min(90, (t.duration + 999) / 1000) : 90,
                    stop);
            SoundTags result = new SoundTags(a, pcm, stop);
            List<Integer> genres = result.top(211, 259), sounds = result.top(134, 210);
            String report =
                "장르 후보\n"
                    + result.describe(genres)
                    + "\n악기 후보\n"
                    + result.describe(sounds)
                    + "\n"
                    + String.join("\n", result.scenes)
                    + "\n\nYAMNet 평균 점수 · 실제 장르와 다를 수 있습니다.";
            a.organizer.ui(
                () -> {
                  d.dismiss();
                  if (stop.get()) return;
                  new SheetDialog.Builder(a)
                      .setTitle(t.title)
                      .setMessage(report)
                      .setNegativeButton("닫기", null)
                      .setNeutralButton("결과 저장", (x, w) -> s.writeText("SoundTags.txt", report))
                      .setPositiveButton(
                          "보관함에 적용…",
                          (x, w) -> {
                            List<Integer> options = new ArrayList<>(genres);
                            options.addAll(sounds);
                            s.menu(
                                "장르 교체 또는 악기 태그 추가",
                                options.stream()
                                    .map(i -> (i >= 211 ? "장르 · " : "태그 · ") + result.labels[i])
                                    .toArray(String[]::new),
                                k -> {
                                  int id = options.get(k);
                                  String name = result.labels[id].replace(',', ' ');
                                  if (id >= 211) {
                                    t.genre = name;
                                    t.editedFields |= 128;
                                  } else if (!Arrays.asList(t.tags.split(",")).contains(name))
                                    t.tags += (t.tags.isEmpty() ? "" : ",") + name;
                                  t.invalidate();
                                  a.library.save(t);
                                  a.render();
                                });
                          })
                      .show();
                });
          } catch (Exception | LinkageError e) {
            a.organizer.ui(d::dismiss);
            if (!stop.get()) a.toast("기기와 오디오 형식을 확인하세요");
          }
        });
  }
}
