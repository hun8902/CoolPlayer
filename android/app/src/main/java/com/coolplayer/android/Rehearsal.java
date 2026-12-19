package com.coolplayer.android;

import android.content.*;
import android.media.*;
import android.net.Uri;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.util.*;

/** Recording is opt-in and scoped to the visible capture dialog. Never overwrites source audio. */
final class Rehearsal {
  final Studio s;
  final MainActivity a;
  MediaRecorder recorder;
  MediaPlayer player;
  ToneGenerator click;
  File active, export;
  SheetDialog recording, preview, metro;

  Rehearsal(Studio studio) {
    s = studio;
    a = s.a;
  }

  File dir() {
    return new File(a.getNoBackupFilesDir(), "practice_audio");
  }

  static String prefix(Track t) {
    return UUID.nameUUIDFromBytes(t.id.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString()
        + "-";
  }

  void show(Track t) {
    s.menu(
        "연습실",
        Studio.parts("마이크 녹음|녹음 목록|메트로놈|기준음 듣기|악보 PDF 열기"),
        i -> {
          if (i == 0) {
            if (a.vehicle || !a.visibleScreen) return;
            if (a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
              s.confirm(
                  "마이크 사용",
                  "권한을 허용한 후 녹음 메뉴를 다시 선택하세요. 녹음은 기기에만 저장됩니다.",
                  () ->
                      a.requestPermissions(
                          new String[] {android.Manifest.permission.RECORD_AUDIO}, 306));
              return;
            }
            new SheetDialog.Builder(a)
                .setTitle("연습 녹음")
                .setMessage("이어폰을 권장합니다. 마이크만 녹음하며 화면을 떠나거나 10분이 되면 중지합니다.")
                .setPositiveButton("녹음 시작", (d, w) -> start(t))
                .setNegativeButton("취소", null)
                .show();
          }
          if (i == 1) list(t);
          if (i == 2)
            a.prompt(
                "메트로놈 BPM · 40~220",
                "" + Math.max(40, AnalysisStore.bpm(t) > 0 ? AnalysisStore.bpm(t) : 100),
                v -> {
                  int bpm = Discovery.num(v);
                  if (bpm >= 40 && bpm <= 220) beat(bpm);
                  else a.toast("40~220으로 입력하세요");
                });
          if (i == 3)
            s.menu(
                "기준음 · 낮은 음량에서 시작하세요",
                Studio.parts("A3 · 220 Hz|A4 · 440 Hz|A5 · 880 Hz|1 kHz"),
                n -> tone(new int[] {220, 440, 880, 1000}[n]));
          if (i == 4)
            a.startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .setType("application/pdf")
                    .addCategory(Intent.CATEGORY_OPENABLE),
                307);
        });
  }

  boolean humming;

  void hum() {
    if (!a.visibleScreen || a.vehicle || recorder != null) return;
    if (a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
      s.confirm(
          "마이크 사용",
          "허밍은 기기에서만 분석합니다. 허용 후 다시 녹음을 선택하세요.",
          () -> a.requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, 306));
      return;
    }
    s.confirm("허밍 녹음 시작", "음이 바뀌는 선율을 5~20초 동안 불러 주세요. 검색용 녹음은 분석 후 삭제됩니다.", () -> start(null));
  }

  void start(Track t) {
    if (!a.visibleScreen || a.vehicle || recorder != null) return;
    try {
      if (!dir().isDirectory() && !dir().mkdir()) throw new IOException();
      humming = t == null;
      if (humming && a.player != null) a.player.pause();
      active =
          humming
              ? File.createTempFile("hum-", ".m4a", a.getCacheDir())
              : File.createTempFile(prefix(t) + System.currentTimeMillis() + "-", ".m4a", dir());
      recorder =
          android.os.Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(a) : new MediaRecorder();
      recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
      recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
      recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
      recorder.setAudioEncodingBitRate(128000);
      recorder.setAudioSamplingRate(44100);
      recorder.setOutputFile(active);
      recorder.prepare();
      recorder.start();
      LinearLayout box = a.column();
      Chronometer clock = new Chronometer(a);
      clock.setTextColor(a.ink);
      clock.setTextSize(25);
      box.addView(clock);
      clock.start();
      if (!humming)
        box.addView(
            a.button(
                "원곡 재생 / 일시정지",
                () -> {
                  if (a.current() == t) a.toggle();
                  else a.play(Collections.singletonList(t), 0);
                }));
      recording =
          new SheetDialog.Builder(a)
              .setTitle(humming ? "허밍 녹음 중 · 최대 20초" : "마이크 녹음 중")
              .setView(box)
              .setPositiveButton(humming ? "중지 · 검색" : "중지 · 저장", null)
              .setNegativeButton("버리기", (d, w) -> finish(false))
              .show();
      recording.setOnDismissListener(
          d -> {
            if (d == recording) finish(true);
          });
      a.handler.postDelayed(timeout, humming ? 20000 : 600000);
    } catch (Exception e) {
      finish(false);
      a.toast("녹음을 시작할 수 없습니다");
    }
  }

  final Runnable timeout =
      () -> {
        if (recording != null) recording.dismiss();
      };

  void finish(boolean save) {
    a.handler.removeCallbacks(timeout);
    if (recorder == null) return;
    try {
      recorder.stop();
    } catch (Exception e) {
      if (save) a.toast("녹음이 너무 짧거나 저장하지 못했습니다");
      save = false;
    } finally {
      recorder.release();
      recorder = null;
    }
    if (humming) {
      File temp = active;
      if (save && a.visibleScreen) Melody.search(s, Uri.fromFile(temp), temp);
      else if (temp != null) temp.delete();
      humming = false;
    } else if (!save && active != null) active.delete();
    else if (save) a.toast("연습실에 저장했습니다");
    active = null;
    recording = null;
  }

  void list(Track t) {
    File[] files =
        dir()
            .listFiles(
                f ->
                    f.isFile()
                        && f.getName().startsWith(prefix(t))
                        && f.getName().endsWith(".m4a"));
    if (files == null || files.length == 0) {
      a.toast("연습 녹음이 없습니다");
      return;
    }
    Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
    String[] labels =
        Arrays.stream(files)
            .map(f -> java.text.DateFormat.getDateTimeInstance().format(new Date(f.lastModified())))
            .toArray(String[]::new);
    s.menu(
        t.title,
        labels,
        i -> {
          File f = files[i];
          s.menu(
              labels[i],
              Studio.parts("녹음 듣기|M4A 내보내기|삭제|원곡 믹싱 · 음정 비교|이 녹음으로 허밍 검색"),
              n -> {
                if (n == 3) Mixdown.show(this, t, f);
                if (n == 4) Melody.search(s, Uri.fromFile(f));
                if (n == 0) listen(f);
                if (n == 1) {
                  export = f;
                  a.startActivityForResult(
                      new Intent(Intent.ACTION_CREATE_DOCUMENT)
                          .setType("audio/mp4")
                          .addCategory(Intent.CATEGORY_OPENABLE)
                          .putExtra(Intent.EXTRA_TITLE, t.title + "-practice.m4a"),
                      308);
                }
                if (n == 2)
                  s.confirm(
                      "녹음 삭제", labels[i], () -> a.toast(f.delete() ? "삭제했습니다" : "삭제하지 못했습니다"));
              });
        });
  }

  void result(int code, Uri uri) {
    if (uri == null) return;
    if (code == 307) {
      try {
        a.startActivity(
            new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
      } catch (Exception e) {
        a.toast("PDF 뷰어가 필요합니다");
      }
    }
    if (code == 308) {
      File f = export;
      export = null;
      if (f == null) {
        a.toast("파일을 다시 선택하세요");
        return;
      }
      a.io.execute(
          () -> {
            try {
              if (!"content".equals(uri.getScheme())
                  || Library.catalog(a).byDocument(uri.toString()) != null) throw new IOException();
              MediaPanel.transfer(a, f, uri);
              a.toast("내보냈습니다");
            } catch (Exception e) {
              a.toast("저장할 수 없습니다");
            }
          });
    }
  }

  void listen(File f) {
    if (a.player != null) a.player.pause();
    try {
      player = new MediaPlayer();
      player.setDataSource(f.getAbsolutePath());
      player.prepare();
      player.start();
      preview = new SheetDialog.Builder(a).setTitle("녹음 듣기").setPositiveButton("닫기", null).show();
      preview.setOnDismissListener(d -> stopListening());
      player.setOnCompletionListener(
          p -> {
            if (preview != null) preview.dismiss();
          });
    } catch (Exception ex) {
      stopListening();
      a.toast("녹음을 열 수 없습니다");
    }
  }

  void stopListening() {
    if (player != null) player.release();
    player = null;
    preview = null;
  }

  void beat(int bpm) {
    try {
      click = new ToneGenerator(AudioManager.STREAM_MUSIC, 25);
    } catch (Exception ex) {
      a.toast("메트로놈을 사용할 수 없습니다");
      return;
    }
    metro =
        new SheetDialog.Builder(a)
            .setTitle(bpm + " BPM · 4/4")
            .setPositiveButton("중지", null)
            .show();
    metro.setOnDismissListener(d -> stopBeat());
    long start = android.os.SystemClock.uptimeMillis();
    a.handler.post(
        new Runnable() {
          long beat;

          public void run() {
            if (click == null || metro == null || !metro.isShowing()) return;
            click.startTone(
                beat % 4 == 0 ? ToneGenerator.TONE_PROP_ACK : ToneGenerator.TONE_PROP_BEEP, 50);
            beat =
                Math.max(
                    beat + 1, (android.os.SystemClock.uptimeMillis() - start) * bpm / 60000 + 1);
            a.handler.postAtTime(this, start + beat * 60000 / bpm);
          }
        });
  }

  void stopBeat() {
    if (click != null) click.release();
    click = null;
    metro = null;
  }

  void tone(int hz) {
    a.io.execute(
        () -> {
          int rate = 44100;
          short[] data = new short[rate];
          for (int j = 0; j < rate; j++)
            data[j] =
                (short)
                    (Math.sin(2 * Math.PI * hz * j / rate)
                        * 1200
                        * Math.min(1, Math.min(j, rate - 1 - j) / 500.));
          AudioTrack tone = null;
          try {
            tone =
                new AudioTrack.Builder()
                    .setAudioAttributes(
                        new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                    .setAudioFormat(
                        new AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(rate * 2)
                    .build();
            tone.write(data, 0, data.length);
            if (a.visibleScreen) {
              tone.play();
              Thread.sleep(1050);
            }
          } catch (Exception ignored) {
          } finally {
            if (tone != null) tone.release();
          }
        });
  }

  void stop() {
    if (recording != null) recording.dismiss();
    if (preview != null) preview.dismiss();
    if (metro != null) metro.dismiss();
    finish(!humming);
    stopListening();
    stopBeat();
  }
}
