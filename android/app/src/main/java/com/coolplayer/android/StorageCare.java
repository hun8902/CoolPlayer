package com.coolplayer.android;

import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.text.format.Formatter;
import java.io.File;
import java.util.*;

/** Reclaim only generated files. Never delete a music document or an external lyric. */
final class StorageCare {
  static void retain(Set<String> used, String raw) {
    if (raw.isEmpty()) return;
    used.add(raw);
    used.add(MusicFiles.key(raw));
    Uri uri = Uri.parse(raw);
    if (DocumentsContract.isTreeUri(uri)) {
      try {
        used.add(
            DocumentsContract.buildTreeDocumentUri(
                    uri.getAuthority(), DocumentsContract.getTreeDocumentId(uri))
                .toString());
      } catch (RuntimeException ignored) {
      }
    }
  }

  static void auto(Context c) {
    Context app = c.getApplicationContext();
    AnalysisStore.work.execute(
        () -> {
          try {
            inspect(app, true, false);
          } catch (RuntimeException ignored) {
          }
        });
  }

  static String inspect(Context c, boolean clean, boolean grants) {
    LibraryStore store = LibraryStore.get(c);
    if (store.failure != null) throw new IllegalStateException();
    Library lib = store.catalog();
    Set<String> art = new HashSet<>(), used = new HashSet<>(), ids = new HashSet<>();
    for (Library.Track t : lib.page(0, lib.tracks.size())) {
      ids.add(t.id);
      art.add(t.art);
      retain(used, t.uri);
      retain(used, t.lyricUri);
    }
    for (Library before : store.retained())
      for (Library.Track t : before.tracks) {
        ids.add(t.id);
        art.add(t.art);
        retain(used, t.uri);
        retain(used, t.lyricUri);
      }
    retain(used, ExportService.state(c).getString("uri", ""));
    retain(used, ExportService.state(c).getString("tree", ""));
    retain(used, ExportService.state(c).getString("altUri", ""));
    retain(used, c.getSharedPreferences("backupTarget", 0).getString("uri", ""));
    used.addAll(c.getSharedPreferences("sync", 0).getStringSet("trees", Collections.emptySet()));
    File pending = ExportService.staged(c);
    long images = 0, temp = 0, freed = 0;
    for (File dir :
        new File[] {
          c.getFilesDir(),
          new File(c.getFilesDir(), "experience"),
          c.getCacheDir(),
          c.getNoBackupFilesDir()
        }) {
      File[] files = dir.listFiles();
      if (files == null) continue;
      for (File f : files) {
        String name = f.getName();
        boolean cover =
            name.matches(".*\\.(jpg|png)")
                && (dir.equals(c.getFilesDir()) || dir.getName().equals("experience"));
        boolean staging = name.matches("audio-[\\w-]+\\.(m4a|webm|mp3|ogg|flac|wav|mp4)");
        if (!cover && !staging) continue;
        long bytes = f.length();
        if (cover) images += bytes;
        else temp += bytes;
        if (!clean || System.currentTimeMillis() - f.lastModified() < 86400000L) continue;
        if (cover
            && (!name.matches("[a-fA-F0-9-]{36}(-art-[0-9]+)?\\.jpg") || art.contains(f.getPath())))
          continue;
        if (staging && (ExportService.busy || f.equals(pending))) continue;
        if (f.delete()) freed += bytes;
      }
    }
    AnalysisStore.open(c);
    Set<String> stale = new HashSet<>(AnalysisStore.tracks.keySet());
    stale.removeAll(ids);
    if (clean) AnalysisStore.invalidate(c, stale);
    int released = 0;
    if (clean && grants) {
      for (UriPermission grant : c.getContentResolver().getPersistedUriPermissions()) {
        Uri u = grant.getUri();
        if (used.contains(u.toString()) || used.contains(MusicFiles.key(u.toString()))) continue;
        try {
          c.getContentResolver()
              .releasePersistableUriPermission(
                  u,
                  (grant.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
                      | (grant.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0));
          released++;
        } catch (SecurityException ignored) {
        }
      }
    }
    return "표지  "
        + Formatter.formatFileSize(c, images)
        + "\n임시 파일  "
        + Formatter.formatFileSize(c, temp)
        + "\n분석 DB  "
        + Formatter.formatFileSize(c, c.getDatabasePath("analysis.db").length())
        + "\n"
        + (clean
            ? "정리한 파일 "
                + Formatter.formatFileSize(c, freed)
                + " · 분석 "
                + stale.size()
                + "곡 · 권한 "
                + released
                + "개"
            : "24시간이 지난 미사용 파일, 불필요한 분석 기록과 문서 접근 권한만 정리합니다. 저장 대기 파일은 유지됩니다.");
  }

  static void show(MainActivity a, boolean clean) {
    AnalysisStore.work.execute(
        () -> {
          try {
            String msg = inspect(a, clean, clean);
            a.runOnUiThread(
                () -> {
                  if (a.destroyed) return;
                  SheetDialog.Builder b =
                      new SheetDialog.Builder(a)
                          .setTitle(clean ? "정리 결과" : "저장공간 관리")
                          .setMessage(msg)
                          .setNegativeButton("닫기", null);
                  if (!clean)
                    b.setPositiveButton(
                        "미사용 데이터 정리",
                        (d, w) -> {
                          if (!a.importing && !ExportService.busy && !FolderSync.busy.get())
                            show(a, true);
                          else a.toast("파일 작업이 끝난 뒤 시도하세요.");
                        });
                  b.show();
                });
          } catch (Exception e) {
            a.toast("저장공간을 확인할 수 없습니다.");
          }
        });
  }
}
