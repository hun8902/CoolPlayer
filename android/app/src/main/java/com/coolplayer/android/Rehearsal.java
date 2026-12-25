package com.coolplayer.android;

import android.content.*;
import android.media.*;
import android.net.Uri;
import android.view.View;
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
  private SheetDialog room;
  private Runnable refill = () -> {}, waiting;
  private long asked;
  private boolean explained;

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

  /** Runs now when the microphone may be used, or as soon as the listener has allowed it. */
  private void microphone(String why, Runnable then) {
    if (allowed()) {
      then.run();
      return;
    }
    waiting = then;
    s.confirm("마이크 사용", why, "계속", () -> {
      asked = android.os.SystemClock.uptimeMillis();
      explained = a.shouldShowRequestPermissionRationale(android.Manifest.permission.RECORD_AUDIO);
      a.requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, 306);
    });
  }

  private boolean allowed() {
    return a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
        == android.content.pm.PackageManager.PERMISSION_GRANTED;
  }

  /** The answer to the system's question. */
  void permission() {
    if (allowed()) {
      resume();
      return;
    }
    boolean again = a.shouldShowRequestPermissionRationale(android.Manifest.permission.RECORD_AUDIO);
    // Once refused for good the system answers by itself, faster than anyone could.
    boolean forGood = !again && (explained || android.os.SystemClock.uptimeMillis() - asked < 500);
    if (!forGood) {
      waiting = null;
      a.toast("마이크를 허용하지 않아 녹음하지 않았습니다");
      return;
    }
    s.confirm("마이크가 꺼져 있습니다",
        "휴대전화 설정에서 이 앱의 마이크를 허용해야 녹음할 수 있습니다. 설정에서 '권한 → 마이크'를 켜고 돌아오면 바로 이어서 시작합니다.",
        "앱 설정 열기", () -> a.startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", a.getPackageName(), null))));
  }

  /** Also called when the app comes back from the system settings. */
  void resume() {
    if (waiting == null || !allowed()) return;
    Runnable go = waiting;
    waiting = null;
    a.handler.post(() -> {
      if (a.visibleScreen && !a.destroyed) go.run();
      else waiting = go;
    });
  }

  void show(Track t) {
    Panel panel = new Panel(a, "녹음 연습실");
    refill = () -> {
      panel.box.removeAllViews();
      fill(panel, t);
    };
    refill.run();
    panel.onClose(() -> refill = () -> {});
    room = panel.show();
  }

  private void fill(Panel panel, Track t) {
    TextView title = a.text("", 14, a.muted);
    title.setText(Studio.label(t));
    title.setPadding(a.dp(4), 0, a.dp(4), a.dp(10));
    panel.view(title);
    LinearLayout capture = a.pages.card();
    a.pages.row(capture, "wave", "따라 부르며 녹음하기", "이어폰을 쓰면 내 목소리만 깨끗하게 담깁니다. 녹음은 이 기기에만 저장됩니다",
        a.accent, () -> {
          if (a.vehicle) a.toast("운전 중에는 녹음할 수 없습니다");
          else microphone("따라 부르는 소리를 녹음하려면 마이크가 필요합니다. 녹음은 이 기기에만 저장됩니다.", () -> start(t));
        });
    panel.view(capture);
    panel.section("내 녹음");
    List<File> files = files(t);
    if (files.isEmpty()) panel.note("아직 녹음이 없습니다.");
    for (File f : files) {
      String name = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
          .format(new Date(f.lastModified()));
      SheetRow row = new SheetRow(a, "play", name, "0:00", () -> listen(f))
          .key("more", name + " " + a.tr("더 보기"), () -> choices(t, f, name))
          .key("trash", name + " " + a.tr("삭제"), () -> {
            File gone = new File(f.getPath() + ".gone");
            if (!f.renameTo(gone)) {
              a.toast("삭제하지 못했습니다");
              return;
            }
            refill.run();
            SheetUndo.show(a, room, "녹음을 지웠습니다", () -> {
              if (!gone.renameTo(f)) a.toast("되돌리지 못했습니다");
              refill.run();
            });
            a.handler.postDelayed(gone::delete, 60000);
          });
      panel.view(row.view);
      a.io.execute(() -> {
        long length = length(f);
        a.organizer.ui(() -> row.detail().setText(Library.time(length)));
      });
    }
    panel.section("연습 도구");
    LinearLayout tools = a.pages.card();
    a.pages.row(tools, "clock", "박자 맞추기 (메트로놈)", "", a.accent, () -> beat(t));
    a.pages.row(tools, "music", "기준음 듣기", "악기나 목소리 높이를 맞출 때", a.accent, this::tones);
    a.pages.row(tools, "folder", "악보 열기 (PDF)", "", a.accent, () -> a.startActivityForResult(
        new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/pdf").addCategory(Intent.CATEGORY_OPENABLE), 307));
    panel.view(tools);
  }

  private static long length(File f) {
    MediaMetadataRetriever r = new MediaMetadataRetriever();
    try {
      r.setDataSource(f.getPath());
      String ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
      return ms == null ? 0 : Long.parseLong(ms);
    } catch (RuntimeException e) {
      return 0;
    } finally {
      try {
        r.release();
      } catch (Exception ignored) {
      }
    }
  }

  private List<File> files(Track t) {
    File[] all = dir().listFiles();
    List<File> out = new ArrayList<>();
    if (all == null) return out;
    for (File f : all) {
      if (f.getName().endsWith(".gone")) {
        if (System.currentTimeMillis() - f.lastModified() > 86400000L && room == null) f.delete();
      } else if (f.isFile() && f.getName().startsWith(prefix(t)) && f.getName().endsWith(".m4a")) out.add(f);
    }
    out.sort(Comparator.comparingLong(File::lastModified).reversed());
    return out;
  }

  private void choices(Track t, File f, String name) {
    Panel panel = new Panel(a, name);
    panel.action("left", "이전 화면으로 돌아가기", panel::dismiss);
    panel.action("play", "녹음 듣기", () -> listen(f));
    panel.action("queue", "원곡과 합치고 음 비교하기", () -> Mixdown.show(this, t, f));
    panel.action("search", "이 녹음으로 곡 찾기", () -> Melody.search(s, Uri.fromFile(f)));
    panel.action("export", "파일로 저장", () -> {
      export = f;
      a.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("audio/mp4")
          .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, t.title + "-practice.m4a"), 308);
    });
    panel.show();
  }

  boolean humming, paused;
  private long kept, since;

  /** Time in the recording, without the pauses. */
  private long recorded() {
    return kept + (paused ? 0 : android.os.SystemClock.elapsedRealtime() - since);
  }

  void hum() {
    if (!a.visibleScreen || a.vehicle || recorder != null) return;
    microphone("흥얼거리는 소리로 곡을 찾으려면 마이크가 필요합니다. 소리는 이 기기 안에서만 살펴봅니다.",
        () -> s.confirm("흥얼거려서 찾기", "기억나는 부분을 5~20초 동안 불러 주세요. 찾고 나면 이 녹음은 지워집니다.", "녹음 시작",
            () -> start(null)));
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
      kept = 0;
      paused = false;
      since = android.os.SystemClock.elapsedRealtime();
      long limit = humming ? 20000 : 600000;
      LinearLayout box = a.column();
      TextView state = a.text("녹음 중", 14, a.muted), clock = a.text("0:00", 34, a.ink);
      state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
      clock.setTypeface(null, android.graphics.Typeface.BOLD);
      box.addView(state);
      a.space(box, 6);
      box.addView(clock);
      a.space(box, 10);
      ProgressBar level = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
      level.setMax(100);
      level.setProgressTintList(android.content.res.ColorStateList.valueOf(a.accent));
      level.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      box.addView(level, new LinearLayout.LayoutParams(-1, -2));
      a.space(box, 14);
      if (!humming) {
        Panel.Flow keys = new Panel.Flow(a);
        TextView[] hold = new TextView[1];
        hold[0] = a.button("잠깐 멈추기", () -> {
          if (recorder == null) return;
          try {
            if (paused) {
              recorder.resume();
              since = android.os.SystemClock.elapsedRealtime();
            } else {
              recorder.pause();
              kept = recorded();
              if (a.player != null) a.player.pause();
            }
            paused = !paused;
          } catch (IllegalStateException e) {
            a.toast("녹음을 멈추지 못했습니다");
          }
          state.setText(a.tr(paused ? "잠깐 멈춤" : "녹음 중"));
          hold[0].setText(a.tr(paused ? "이어서 녹음" : "잠깐 멈추기"));
        });
        keys.addView(hold[0]);
        keys.addView(a.button("원곡 재생 / 일시정지", () -> {
          if (a.current() != null && a.current().id.equals(t.id)) a.toggle();
          else a.play(Collections.singletonList(t), 0);
        }));
        box.addView(keys);
        TextView note = a.text("화면을 떠나면 그때까지의 녹음을 저장합니다. 최대 10분까지 녹음합니다.", 13, a.muted);
        note.setPadding(0, a.dp(12), 0, 0);
        box.addView(note);
      }
      recording =
          new SheetDialog.Builder(a)
              .setTitle(humming ? "흥얼거려 주세요 (최대 20초)" : "따라 부르며 녹음하기")
              .setView(box)
              .setPositiveButton(humming ? "멈추고 찾기" : "멈추고 저장", null)
              .setNegativeButton("버리기", (d, w) -> finish(false))
              .show();
      SheetDialog shown = recording;
      recording.setOnDismissListener(
          d -> {
            if (d == recording) finish(true);
          });
      clock.post(new Runnable() {
        public void run() {
          if (recorder == null || shown != recording) return;
          long now = recorded();
          clock.setText(Library.time(now));
          try {
            level.setProgress(paused ? 0 : (int) (100 * Math.sqrt(recorder.getMaxAmplitude() / 32767.)));
          } catch (IllegalStateException ignored) {
          }
          if (now >= limit) shown.dismiss();
          else clock.postDelayed(this, 100);
        }
      });
    } catch (Exception e) {
      finish(false);
      a.toast("녹음을 시작할 수 없습니다");
    }
  }

  void finish(boolean save) {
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
    if (room != null && room.isShowing()) refill.run();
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
      MediaPlayer sound = player;
      int length = Math.max(1, sound.getDuration());
      Panel panel = new Panel(a, "녹음 듣기");
      Panel.Dial at = panel.slider("위치", 0, 0, Math.max(1, length / 1000),
          n -> Library.time(n * 1000L) + " / " + Library.time(length), n -> {
            if (player == sound) sound.seekTo(Math.min(length, n * 1000));
          });
      LinearLayout keys = a.row();
      keys.setGravity(android.view.Gravity.CENTER);
      keys.addView(a.button("5초 뒤로", () -> jump(sound, -5000, length)));
      TextView[] play = new TextView[1];
      play[0] = a.icon("pause", a.tr("일시정지"), () -> {
        if (player != sound) return;
        if (sound.isPlaying()) sound.pause();
        else sound.start();
      });
      LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(a.dp(64), a.dp(56));
      middle.setMargins(a.dp(10), 0, a.dp(10), 0);
      keys.addView(play[0], middle);
      keys.addView(a.button("5초 앞으로", () -> jump(sound, 5000, length)));
      a.space(panel.box, 6);
      panel.view(keys);
      panel.onClose(() -> {
        if (player == sound) stopListening();
      });
      preview = panel.show();
      sound.start();
      play[0].post(new Runnable() {
        public void run() {
          if (player != sound) return;
          boolean playing = sound.isPlaying();
          if (!at.bar.isPressed()) at.set(Math.min(at.bar.getMax(), sound.getCurrentPosition() / 1000));
          a.setIcon(play[0], playing ? "pause" : "play", a.accent, 28);
          play[0].setContentDescription(a.tr(playing ? "일시정지" : "재생"));
          play[0].postDelayed(this, 150);
        }
      });
    } catch (Exception ex) {
      stopListening();
      a.toast("녹음을 열 수 없습니다");
    }
  }

  private void jump(MediaPlayer sound, int by, int length) {
    if (player == sound) sound.seekTo(Math.max(0, Math.min(length, sound.getCurrentPosition() + by)));
  }

  void stopListening() {
    if (player != null) player.release();
    player = null;
    preview = null;
  }

  private void beat(Track t) {
    int measured = t == null ? 0 : AnalysisStore.bpm(t);
    int[] set = {Math.max(40, Math.min(220, measured > 0 ? measured : 100)), 4};
    long[] beat = {0, 0};
    Panel panel = new Panel(a, "박자 맞추기 (메트로놈)");
    TextView count = a.text("", 40, a.accent);
    count.setTypeface(null, android.graphics.Typeface.BOLD);
    count.setGravity(android.view.Gravity.CENTER);
    count.setMinHeight(a.dp(64));
    panel.view(count);
    if (measured > 0) panel.note("이 곡의 빠르기에 맞춰 두었습니다.");
    Runnable tick = new Runnable() {
      public void run() {
        if (click == null) return;
        long place = beat[1] % set[1];
        count.setText(String.valueOf(place + 1));
        click.startTone(place == 0 ? ToneGenerator.TONE_PROP_ACK : ToneGenerator.TONE_PROP_BEEP, 50);
        beat[1]++;
        // Counted from the last beat, so a new speed takes over without a jump.
        beat[0] = Math.max(android.os.SystemClock.uptimeMillis(), beat[0] + 60000 / set[0]);
        a.handler.postAtTime(this, beat[0]);
      }
    };
    TextView[] key = new TextView[1];
    key[0] = a.button("시작", () -> {
      if (click != null) stopBeat(tick);
      else
        try {
          click = new ToneGenerator(AudioManager.STREAM_MUSIC, 25);
          beat[0] = android.os.SystemClock.uptimeMillis();
          beat[1] = 0;
          tick.run();
        } catch (RuntimeException e) {
          a.toast("메트로놈을 사용할 수 없습니다");
        }
      key[0].setText(a.tr(click == null ? "시작" : "멈추기"));
      if (click == null) count.setText("");
    });
    panel.slider("빠르기", set[0], 40, 220, v -> String.format(a.tr("1분에 %d번"), v), v -> set[0] = v);
    panel.choice("한 마디", new String[] {"2", "3", "4", "6"}, 2, i -> {
      set[1] = new int[] {2, 3, 4, 6}[i];
      beat[1] = 0;
    });
    a.space(panel.box, 14);
    panel.view(key[0]);
    panel.onClose(() -> stopBeat(tick));
    metro = panel.show();
  }

  private void stopBeat(Runnable tick) {
    if (tick != null) a.handler.removeCallbacks(tick);
    if (click != null) click.release();
    click = null;
  }

  private void tones() {
    Panel panel = new Panel(a, "기준음 듣기");
    panel.note("소리를 작게 해 두고 누르세요. 1초 동안 들립니다.");
    LinearLayout card = a.pages.card();
    String[] names = {"낮은 라", "가운데 라 (조율할 때 쓰는 음)", "높은 라", "소리 확인용 높은 음"};
    int[] hz = {220, 440, 880, 1000};
    for (int i = 0; i < hz.length; i++) {
      int note = hz[i];
      a.pages.row(card, "music", names[i], "", a.accent, () -> tone(note));
    }
    panel.view(card);
    panel.show();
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
    metro = null;
    finish(!humming);
    stopListening();
    stopBeat(null);
  }
}
