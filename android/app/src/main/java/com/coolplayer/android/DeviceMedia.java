package com.coolplayer.android;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Only enumerate device media after an explicit user action. No filesystem writes to originals. */
final class DeviceMedia {
  static final int AUDIO = 461, BOTH = 462;
  final MainActivity a;

  DeviceMedia(MainActivity a) { this.a = a; }

  void choose() {
    new SheetDialog.Builder(a).setTitle("기기 전체 검색")
        .setMessage("읽기 권한이 있는 파일에서 새 음악을 찾습니다. 검색 결과를 확인한 뒤 보관함에 추가할 수 있습니다. 동영상을 선택하면 직접 촬영한 영상도 포함될 수 있습니다.")
        .setItems(new String[]{"음악만 찾기", "음악과 동영상 찾기"}, (d, w) -> request(w == 1))
        .show();
  }

  boolean allowed(String name) {
    return a.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED;
  }

  void request(boolean videos) {
    int code = videos ? BOTH : AUDIO;
    ArrayList<String> needed = new ArrayList<>();
    if (Build.VERSION.SDK_INT < 33) {
      if (!allowed(Manifest.permission.READ_EXTERNAL_STORAGE)) needed.add(Manifest.permission.READ_EXTERNAL_STORAGE);
    } else {
      if (!allowed(Manifest.permission.READ_MEDIA_AUDIO)) needed.add(Manifest.permission.READ_MEDIA_AUDIO);
      if (videos && !allowed(Manifest.permission.READ_MEDIA_VIDEO)) {
        needed.add(Manifest.permission.READ_MEDIA_VIDEO);
        if (Build.VERSION.SDK_INT >= 34) needed.add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
      }
    }
    if (needed.isEmpty()) granted(code);
    else a.requestPermissions(needed.toArray(new String[0]), code);
  }

  void granted(int code) {
    boolean legacy = Build.VERSION.SDK_INT < 33 && allowed(Manifest.permission.READ_EXTERNAL_STORAGE);
    boolean audio = legacy || Build.VERSION.SDK_INT >= 33 && allowed(Manifest.permission.READ_MEDIA_AUDIO);
    boolean allVideo = legacy || Build.VERSION.SDK_INT >= 33 && allowed(Manifest.permission.READ_MEDIA_VIDEO);
    boolean video = code == BOTH && (allVideo || Build.VERSION.SDK_INT >= 34
        && allowed(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED));
    if (!audio && !video) {
      new SheetDialog.Builder(a).setTitle("파일을 읽을 권한이 없습니다")
          .setMessage("폴더를 선택하면 그 안의 파일을 가져올 수 있습니다. 하위 폴더도 포함됩니다.")
          .setPositiveButton("폴더 선택", (d,w) -> a.pickMusic(code == BOTH ? 3 : 1, "")).show();
      return;
    }
    if (a.importing || a.library == null) { a.toast("보관함을 준비하고 있습니다"); return; }
    String scope = (!audio ? a.tr("음악 접근 권한 없음") + "\n" : "") +
        (code == BOTH && !allVideo ? a.tr(video ? "선택한 동영상만 포함" : "동영상 접근 권한 없음") + "\n" : "");
    a.importing = true;
    Library snapshot = a.library.copy();
    AtomicBoolean stop = new AtomicBoolean();
    SheetDialog busy = SheetDialog.loading(a, "기기에서 찾는 중", "기존 보관함과 대조하고 있습니다");
    busy.setOnDismissListener(d -> stop.set(true));
    a.io.execute(() -> {
      Result result = new Result();
      try {
        result.scan(a, snapshot, audio, video, stop);
      } catch (Exception error) {
        result.error = true;
      }
      a.runOnUiThread(() -> {
        a.importing = false;
        if (a.destroyed || !busy.isShowing()) return;
        busy.dismiss();
        SheetDialog.Builder confirm = new SheetDialog.Builder(a).setTitle("검색 결과")
            .setMessage(scope + String.format(a.tr("새 음악 %1$d개 · 새 동영상 %2$d개"), result.audio, result.video) + "\n"
                + String.format(a.tr("이미 등록됨 %d개"), result.existing)
                + (result.error ? "\n" + a.tr("일부 저장소를 읽지 못했습니다. 권한을 확인해 주세요.") : ""));
        if (!result.files.isEmpty()) confirm.setPositiveButton("보관함에 추가", (d,w) -> add(result));
        confirm.show();
      });
    });
  }

  static final class Result {
    final LinkedHashMap<Uri, String> files = new LinkedHashMap<>();
    int audio, video, existing;
    boolean error;

    void scan(Context c, Library lib, boolean music, boolean videos, AtomicBoolean stop) throws IOException {
      Set<String> known = new HashSet<>();
      ContentResolver cr = c.getContentResolver();
      for (Track t : lib.tracks) {
        if (stop.get()) return;
        if (t.clip()) continue;
        Uri u = Uri.parse(t.uri);
        if ("content".equals(u.getScheme()) && !"media".equals(u.getAuthority()) &&
            !"com.android.externalstorage.documents".equals(u.getAuthority())) {
          if ("com.android.providers.media.documents".equals(u.getAuthority())) {
            String file = MusicFiles.fileId(cr, u);
            if (file != null) known.add(file);
          }
        }
      }
      Set<String> volumes = Build.VERSION.SDK_INT >= 29 ? MediaStore.getExternalVolumeNames(c)
          : Collections.singleton("external");
      for (String volume : volumes) {
        for (boolean movie : new boolean[] {false, true}) {
          if (movie ? !videos : !music) continue;
          Uri collection = movie ? MediaStore.Video.Media.getContentUri(volume)
              : MediaStore.Audio.Media.getContentUri(volume);
          boolean modern = Build.VERSION.SDK_INT >= 29;
          String[] fields = modern ? new String[]{"_id", "_display_name", "relative_path"}
              : new String[]{"_id", "_display_name", "_data"};
          String selection = "_size > 0" + (modern ? " AND is_pending=0" : "")
              + (Build.VERSION.SDK_INT >= 30 ? " AND is_trashed=0" : "");
          try (Cursor rows = cr.query(collection, fields, selection, null, "_id ASC")) {
            if (rows == null) { error = true; continue; }
            while (rows.moveToNext()) {
              if (stop.get() || Thread.currentThread().isInterrupted()) return;
              Uri uri = ContentUris.withAppendedId(collection, rows.getLong(0));
              String path = rows.getString(2);
              String document = "";
              if (path != null && rows.getString(1) != null) {
                if (modern) document = ("external_primary".equals(volume) ? "primary" : volume)
                    + ":" + path + rows.getString(1);
                else if (path.startsWith("/storage/emulated/0/"))
                  document = "primary:" + path.substring("/storage/emulated/0/".length());
              }
              if (lib.byDocument(uri.toString()) != null || (!document.isEmpty() &&
                  lib.byDocument(android.provider.DocumentsContract.buildDocumentUri(
                      "com.android.externalstorage.documents", document).toString()) != null)
                  || (!known.isEmpty() && known.contains(MusicFiles.fileId(cr, uri)))) {
                existing++;
                continue;
              }
              if (files.put(uri, document) == null) { if (movie) video++; else audio++; }
            }
          } catch (RuntimeException unreadable) { error = true; }
        }
      }
    }
  }

  void add(Result result) {
    if (a.importing) return;
    a.importing = true;
    AtomicBoolean stopped = new AtomicBoolean();
    LinearLayout panel = a.column();
    TextView progress = a.text("파일 정보를 읽고 있습니다", 15, a.ink);
    ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    bar.setMax(result.files.size());
    panel.addView(progress);
    panel.addView(bar);
    SheetDialog dialog = new SheetDialog.Builder(a).setTitle("보관함에 추가 중").setView(panel)
        .setNegativeButton("여기까지만 추가", (d,w) -> stopped.set(true)).show();
    panel.addView(a.text("창을 닫아도 계속 가져옵니다.", 13, a.muted));
    a.importStatus = dialog;
    a.io.execute(() -> {
      Library imported = Library.empty(a);
      int n = 0;
      for (Map.Entry<Uri,String> file : result.files.entrySet()) {
        if (stopped.get() || a.destroyed || Thread.currentThread().isInterrupted()) break;
        try {
          Track t = imported.add(file.getKey());
          t.mediaDocument = file.getValue();
        } catch (Exception e) { imported.failed(file.getKey(), e); }
        int current = ++n;
        if (current == 1 || current % 10 == 0 || current == result.files.size()) a.runOnUiThread(() -> {
          bar.setProgress(current);
          progress.setText(String.format(Locale.getDefault(), "%d / %d", current, bar.getMax()));
        });
      }
      a.runOnUiThread(() -> {
        a.importing = false;
        a.importStatus = null;
        if (a.destroyed) return;
        dialog.dismiss();
        int added = 0;
        for (Track t : imported.tracks) {
          if (a.library.byDocument(t.uri) != null || (!t.mediaDocument.isEmpty()
              && a.library.hasDocument(t.documentKey()))) {
            if (!t.art.isEmpty()) new File(t.art).delete();
            continue;
          }
          a.library.append(t);
          added++;
        }
        String message = String.format(a.tr("새로 추가 %1$d개 · 읽지 못함 %2$d개"), added, imported.failedFiles.size());
        if (!imported.failedFiles.isEmpty()) new SheetDialog.Builder(a).setTitle("읽지 못한 파일")
            .setMessage(String.join("\n\n", imported.failedFiles)).setPositiveButton("확인", null).show();
        if (added == 0) { a.toast(message); return; }
        List<Track> fresh = new ArrayList<>(a.library.tracks.subList(a.library.tracks.size() - added, a.library.tracks.size()));
        a.library.save(null, ok -> {
          if (a.destroyed) return;
          a.toast(ok ? message : "보관함 저장 실패");
          if (!ok) return;
          if (LyricJob.prefs(a).getBoolean("auto", false)) LyricJob.auto(a, fresh);
          else if (imported.failedFiles.isEmpty()) a.offerNewLyrics(fresh);
        });
        a.render();
      });
    });
  }
}
