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
    long freed = 0;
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
        if (!clean || System.currentTimeMillis() - f.lastModified() < 86400000L) continue;
        if (cover
            && (!name.matches("[a-fA-F0-9-]{36}(-art-[0-9]+)?\\.jpg") || art.contains(f.getPath())))
          continue;
        if (staging && (ExportService.busy || f.equals(pending))) continue;
        if (f.delete()) freed += bytes;
      }
    }
    freed += Incoming.sweep(c, used, clean);
    AnalysisStore.open(c);
    Set<String> stale = new HashSet<>(AnalysisStore.tracks.keySet());
    stale.removeAll(ids);
    if (clean) AnalysisStore.invalidate(c, stale);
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
        } catch (SecurityException ignored) {
        }
      }
    }
    return clean ? Formatter.formatFileSize(c, freed) : "";
  }

  static long size(File f) {
    File[] inside = f.listFiles();
    if (inside == null) return f.length();
    long sum = 0;
    for (File one : inside) sum += size(one);
    return sum;
  }

  /** Everything the app keeps on this device, sorted by what a listener would call it. */
  static LinkedHashMap<String, Long> areas(Context c) {
    LinkedHashMap<String, Long> out = new LinkedHashMap<>();
    for (String name : new String[] {"서버에서 저장한 곡", "서버 곡 임시 저장", "비공개 보관함", "녹음", "앨범 표지",
        "다른 앱에서 받은 곡", "검색한 가사", "보관함과 분석 기록", "임시 파일"}) out.put(name, 0L);
    for (File root : new File[] {c.getFilesDir(), c.getNoBackupFilesDir(), c.getCacheDir(), c.getCodeCacheDir(),
        c.getDatabasePath("x").getParentFile()}) {
      File[] files = root == null ? null : root.listFiles();
      if (files == null) continue;
      boolean kept = root.equals(c.getNoBackupFilesDir());
      for (File f : files) {
        String name = f.getName();
        String area = name.equals("studio_music") ? kept ? "서버에서 저장한 곡" : "서버 곡 임시 저장"
            : name.equals("vault") ? "비공개 보관함" : name.equals("practice_audio") ? "녹음"
            : name.equals(Incoming.FOLDER) ? "다른 앱에서 받은 곡" : name.equals("lyric-answers") || name.equals("lyric-meaning") ? "검색한 가사"
            : name.equals("experience") || root.equals(c.getFilesDir()) && name.matches(".*\\.(jpg|png)") ? "앨범 표지"
            : root.equals(c.getCacheDir()) || root.equals(c.getCodeCacheDir())
                || name.matches("(audio-|restore-).*") ? "임시 파일" : "보관함과 분석 기록";
        out.merge(area, size(f), Long::sum);
      }
    }
    return out;
  }

  private static void wipe(File f) {
    File[] inside = f.listFiles();
    if (inside != null) for (File one : inside) wipe(one);
    f.delete();
  }

  static void show(MainActivity a, boolean clean) {
    AnalysisStore.work.execute(() -> {
      try {
        String freed = inspect(a, clean, clean);
        Map<String, Long> areas = areas(a);
        a.runOnUiThread(() -> { if (!a.destroyed) draw(a, areas, freed); });
      } catch (Exception e) {
        a.toast("저장공간을 확인할 수 없습니다.");
      }
    });
  }

  private static void draw(MainActivity a, Map<String, Long> areas, String freed) {
    long all = 0;
    for (long bytes : areas.values()) all += bytes;
    Panel panel = new Panel(a, "저장공간 관리");
    android.widget.TextView total = a.text(Formatter.formatFileSize(a, all), 26, a.ink);
    total.setTypeface(null, android.graphics.Typeface.BOLD);
    total.setPadding(a.dp(4), 0, 0, a.dp(4));
    panel.view(total);
    panel.note(freed.isEmpty() ? "이 앱이 쓰는 용량입니다. 휴대폰에 있는 원본 음악 파일은 들어 있지 않습니다."
        : a.tr("비운 용량") + " · " + freed);
    for (Map.Entry<String, Long> area : areas.entrySet()) {
      if (area.getValue() == 0) continue;
      android.widget.LinearLayout row = a.row();
      row.setPadding(a.dp(4), a.dp(11), a.dp(4), a.dp(11));
      row.addView(a.text(area.getKey(), 15, a.ink), new android.widget.LinearLayout.LayoutParams(0, -2, 1));
      row.addView(a.text(Formatter.formatFileSize(a, area.getValue()), 14, a.muted));
      panel.view(row);
    }
    panel.space(10);
    if (areas.get("서버 곡 임시 저장") > 0)
      panel.action("trash", "서버 곡 임시 저장 비우기", () -> {
        panel.dismiss();
        AnalysisStore.work.execute(() -> {
          wipe(new File(a.getCacheDir(), "studio_music"));
          show(a, false);
        });
      });
    panel.action("trash", "쓰지 않는 파일 정리", () -> {
      if (a.importing || ExportService.busy || FolderSync.busy.get()) {
        a.toast("파일 작업이 끝난 뒤 시도하세요.");
        return;
      }
      panel.dismiss();
      show(a, true);
    });
    panel.note("");
    panel.note("하루가 지난 임시 파일, 보관함에 없는 곡의 표지와 분석 기록만 지웁니다. 저장한 곡과 녹음은 그대로 둡니다.");
    panel.show();
  }
}
