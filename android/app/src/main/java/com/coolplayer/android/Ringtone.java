package com.coolplayer.android;

import android.content.*;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** A few seconds of a song as the phone's own sound. */
final class Ringtone {
  private static final String[] KINDS = {"전화 벨소리", "알림음", "알람음"};
  private static final int[] TYPES = {RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION, RingtoneManager.TYPE_ALARM};
  private static final String[] FOLDERS = {"Ringtones", "Notifications", "Alarms"};
  private static final String[] FLAGS = {MediaStore.Audio.Media.IS_RINGTONE, MediaStore.Audio.Media.IS_NOTIFICATION, MediaStore.Audio.Media.IS_ALARM};

  static void show(MainActivity a, Track t) {
    if (Build.VERSION.SDK_INT < 29) { a.toast("Android 10 이상에서 사용할 수 있습니다"); return; }
    if (t.duration < 2000) { a.toast("너무 짧은 곡입니다"); return; }
    int most = (int) (t.duration / 1000);
    long at = a.current() == t && a.player != null ? a.player.getCurrentPosition() : 0;
    int[] pick = {0, (int) Math.min(at / 1000, Math.max(0, most - 5)), Math.min(30, most)};
    Panel panel = new Panel(a, "벨소리로 설정");
    panel.choice("쓸 곳", KINDS, 0, i -> pick[0] = i);
    Runnable[] listen = {null};
    Panel.Dial from = panel.slider("시작", pick[1], 0, Math.max(1, most - 2), v -> Library.time(v * 1000L), v -> pick[1] = v);
    Panel.Dial length = panel.slider("길이", pick[2], 2, Math.max(3, Math.min(60, most)), v -> String.format(a.tr("%d초"), v), v -> pick[2] = v);
    panel.action("play", "이 부분 들어 보기", () -> {
      a.handler.removeCallbacks(listen[0]);
      if (a.player == null) return;
      if (a.current() != t) a.play(Collections.singletonList(t), 0);
      a.player.seekTo(pick[1] * 1000L);
      a.player.play();
      a.handler.postDelayed(listen[0], Math.min(pick[2], most - pick[1]) * 1000L);
    });
    listen[0] = () -> { if (a.player != null) a.player.pause(); };
    panel.note("소리 파일은 휴대폰의 벨소리 폴더에 저장되며 설정 앱에서도 고를 수 있습니다.");
    panel.onClose(() -> a.handler.removeCallbacks(listen[0]));
    panel.show("저장", () -> {
      if (pick[1] + 2 > most) return "시작 위치를 앞으로 옮겨 주세요";
      save(a, t, pick[0], pick[1] * 1000L, Math.min(t.duration, (pick[1] + pick[2]) * 1000L));
      return null;
    });
  }

  private static void save(MainActivity a, Track t, int kind, long from, long to) {
    SheetDialog busy = SheetDialog.loading(a, "벨소리로 설정", "소리를 자르는 중입니다");
    AtomicBoolean stop = new AtomicBoolean();
    busy.setOnCancelListener(d -> stop.set(true));
    a.io.execute(() -> {
      File cut = null;
      Uri made = null;
      try {
        cut = File.createTempFile("audio-", ".m4a", a.getNoBackupFilesDir());
        long start = t.startMs;
        AudioExport.export(a, Uri.parse(t.uri), start + from, start + to, AudioExport.Mode.AAC, cut, stop, p -> {});
        made = store(a, cut, t.title, kind);
        Uri uri = made;
        a.organizer.ui(() -> {
          busy.dismiss();
          use(a, kind, uri);
        });
      } catch (InterruptedIOException cancelled) {
        a.organizer.ui(busy::dismiss);
      } catch (Exception | OutOfMemoryError e) {
        android.util.Log.w("CoolPlayer", "Ringtone failed", e);
        a.organizer.ui(() -> {
          busy.dismiss();
          a.toast("벨소리를 만들지 못했습니다. 다른 곡으로 해 보세요.");
        });
      } finally {
        if (cut != null) cut.delete();
      }
    });
  }

  static Uri store(Context c, File sound, String title, int kind) throws IOException {
    ContentValues v = new ContentValues();
    v.put(MediaStore.MediaColumns.DISPLAY_NAME, AudioExport.safeName(title) + ".m4a");
    v.put(MediaStore.MediaColumns.TITLE, title);
    v.put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4");
    v.put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDERS[kind]);
    v.put(FLAGS[kind], true);
    v.put(MediaStore.MediaColumns.IS_PENDING, 1);
    ContentResolver cr = c.getContentResolver();
    Uri uri = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
    if (uri == null) throw new IOException();
    try (OutputStream out = cr.openOutputStream(uri)) {
      Files.copy(sound.toPath(), out);
    } catch (IOException | RuntimeException e) {
      cr.delete(uri, null, null);
      throw e;
    }
    v.clear();
    v.put(MediaStore.MediaColumns.IS_PENDING, 0);
    cr.update(uri, v, null, null);
    return uri;
  }

  private static void use(MainActivity a, int kind, Uri uri) {
    if (Settings.System.canWrite(a)) {
      apply(a, kind, uri);
      return;
    }
    new SheetDialog.Builder(a).setTitle("파일을 저장했습니다")
        .setMessage("바로 바꾸려면 다음 화면에서 ‘시스템 설정 변경’을 허용하고 돌아오세요. 허용하지 않아도 휴대폰의 소리 설정에서 직접 고를 수 있습니다.")
        .setPositiveButton("허용하러 가기", (d, w) -> {
          a.resumed = () -> { if (Settings.System.canWrite(a)) apply(a, kind, uri); };
          try {
            a.startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + a.getPackageName())));
          } catch (ActivityNotFoundException e) {
            a.toast("휴대폰의 소리 설정에서 골라 주세요");
          }
        }).setNegativeButton("나중에", null).show();
  }

  private static void apply(MainActivity a, int kind, Uri uri) {
    try {
      RingtoneManager.setActualDefaultRingtoneUri(a, TYPES[kind], uri);
      a.toast(a.tr(KINDS[kind]) + " · " + a.tr("바꿨습니다"));
    } catch (RuntimeException e) {
      a.toast("휴대폰의 소리 설정에서 골라 주세요");
    }
  }
}
