package com.coolplayer.android;

import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.text.format.DateUtils;
import java.io.*;
import java.util.*;
import org.json.*;

/** One place for the daily backup, a copy by hand and going back. */
final class BackupPanel {
  static final int FOLDER = 301;
  /** Older automatic backups are cleared so that the folder does not fill up. */
  private static final int KEEP = 7;
  private final MainActivity a;
  private boolean afterPick;

  BackupPanel(MainActivity a) { this.a = a; }

  static SharedPreferences target(Context c) { return c.getSharedPreferences("backupTarget", 0); }

  static String folder(String tree) {
    try {
      String id = DocumentsContract.getTreeDocumentId(Uri.parse(tree));
      return id.startsWith("primary:") ? "내장 저장공간/" + id.substring(8) : id.replaceFirst("^[^:]*:", "");
    } catch (RuntimeException e) {
      return "";
    }
  }

  static String folder(Context c, String tree) {
    return folder(tree).replaceFirst("^내장 저장공간/", AppLanguage.text(c, "내장 저장공간/"));
  }

  /** In words a listener can act on, never an exception's own text or "null". */
  static String reason(Throwable e) {
    String text = String.valueOf(e.getMessage());
    if (e instanceof SecurityException || e instanceof FileNotFoundException) return "폴더를 열 수 없습니다. 폴더를 다시 골라 주세요.";
    if (text.contains("ENOSPC") || text.contains("No space")) return "저장 공간이 부족합니다.";
    if (text.matches("(?s).*[가-힣].*")) return text;
    return "백업 파일을 저장하지 못했습니다. 폴더를 바꿔 보세요.";
  }

  void show() {
    SharedPreferences p = target(a);
    String tree = p.getString("uri", "");
    long last = p.getLong("last", 0);
    Panel panel = new Panel(a, "백업 및 복원");
    panel.note(last == 0 ? "아직 백업하지 않았습니다." : a.tr("마지막 백업") + " · " + DateUtils.formatDateTime(a, last,
        DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_ABBREV_MONTH));
    String error = p.getString("error", "");
    if (!error.isEmpty()) panel.note(a.tr("최근 백업 실패") + " · " + a.tr(error));
    panel.toggle("하루 한 번 자동 백업", !tree.isEmpty() && !p.getBoolean("off", false), on -> {
      p.edit().putBoolean("off", !on).apply();
      if (!on || !tree.isEmpty()) return;
      panel.dismiss();
      pick(false);
    });
    panel.action("history", "지금 백업", () -> {
      panel.dismiss();
      if (tree.isEmpty()) pick(true);
      else run(true);
    });
    a.settingRow(panel.box, "folder", "백업 폴더", tree.isEmpty() ? "고르지 않음" : folder(a, tree), () -> {
      panel.dismiss();
      pick(false);
    });
    panel.action("export", "다른 곳에 한 번만 저장", () -> {
      panel.dismiss();
      a.organizer.pick(LibraryPanel.BACKUP, "application/zip", name(System.currentTimeMillis()));
    });
    panel.section("복원");
    panel.action("folder", "백업 파일에서 복원", () -> { panel.dismiss(); a.organizer.pick(LibraryPanel.RESTORE, "*/*", null); });
    if (LibraryArchive.previous(a).isFile())
      panel.action("repeat", "복원하기 전 상태로 돌아가기", () -> { panel.dismiss(); a.organizer.preview(null); });
    panel.section("백업에 들어가는 것");
    panel.note("곡 정보, 재생목록, 저장한 구간, 가사, 앨범 표지, 즐겨찾기와 별점, 청취 기록, 앱 설정. 파일은 암호화되지 않습니다.");
    panel.section("따로 보관해야 하는 것");
    panel.note("음악과 동영상 파일, 녹음, 비공개 보관함, 서버에서 저장한 곡과 비밀번호, 음악 알람, 블루투스 자동 재생 설정.");
    panel.show();
  }

  static String name(long now) {
    return "CoolPlayer-" + new java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.ROOT).format(new Date(now)) + ".zip";
  }

  private void pick(boolean backup) {
    afterPick = backup;
    try {
      a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), FOLDER);
    } catch (ActivityNotFoundException e) {
      a.toast("파일 선택 앱을 확인하세요.");
    }
  }

  void picked(Uri uri) {
    if (uri == null) return;
    a.getContentResolver().takePersistableUriPermission(uri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    target(a).edit().putString("uri", uri.toString()).putBoolean("off", false).remove("error").apply();
    run(true);
    if (!afterPick) show();
  }

  void run(boolean manual) {
    SharedPreferences p = target(a);
    String path = p.getString("uri", "");
    long now = System.currentTimeMillis();
    if (path.isEmpty() || !manual && (p.getBoolean("off", false) || now - p.getLong("last", 0) < 86_400_000L)) return;
    Library snap = a.library.snapshot();
    a.io.execute(() -> {
      ContentResolver cr = a.getContentResolver();
      try {
        Uri tree = Uri.parse(path);
        Uri root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        Uri dest = DocumentsContract.createDocument(cr, root, "application/zip", name(now));
        if (dest == null) throw new FileNotFoundException();
        try (OutputStream out = cr.openOutputStream(dest)) {
          LibraryArchive.capture(a, snap).write(out);
        } catch (Exception e) {
          DocumentsContract.deleteDocument(cr, dest);
          throw e;
        }
        if (!path.equals(p.getString("uri", ""))) return;
        p.edit().putLong("last", now).remove("error").putString("made", prune(cr, p.getString("made", "[]"), dest)).apply();
        if (manual) a.toast("백업을 저장했습니다");
      } catch (Exception e) {
        p.edit().putString("error", reason(e)).apply();
        if (manual) a.toast(a.tr("백업하지 못했습니다") + " · " + a.tr(reason(e)));
      }
    });
  }

  /** Only files this app made and wrote down are ever removed. */
  private static String prune(ContentResolver cr, String made, Uri latest) throws JSONException {
    List<String> all = new ArrayList<>();
    JSONArray old = new JSONArray(made);
    for (int i = 0; i < old.length(); i++) all.add(old.getString(i));
    all.add(latest.toString());
    while (all.size() > KEEP) {
      try {
        DocumentsContract.deleteDocument(cr, Uri.parse(all.get(0)));
      } catch (Exception gone) {
        // Moved or deleted by hand; it is no longer ours to look after.
      }
      all.remove(0);
    }
    return new JSONArray(all).toString();
  }
}
