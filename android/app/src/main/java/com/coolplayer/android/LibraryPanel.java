package com.coolplayer.android;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class LibraryPanel {
  static final int TREE = 170,
      RELINK = 171,
      EXPORT = 172,
      IMPORT = 173,
      BACKUP = 174,
      RESTORE = 175;
  final MainActivity a;

  LibraryPanel(MainActivity a) {
    this.a = a;
  }

  SharedPreferences task() {
    return a.getSharedPreferences("documents", 0);
  }

  void settings(LinearLayout box, LinearLayout files, LinearLayout records) {
    a.settingRow(box, "album", "폴더 자동 동기화", FolderSync.trees(a).size() + "개", this::folders);
    a.settingRow(files, "link", "연결 끊긴 파일 찾기", "", this::check);
    a.settingRow(records, "queue", "M3U · M3U8 가져오기", "", () -> pick(IMPORT, "*/*", null));
    a.settingRow(files, "history", "백업 및 복원", "ZIP", this::archive);
    if (LibraryStore.get(a).undo != null) a.settingRow(
        box,
        "repeat",
        "보관함 변경 되돌리기",
        "",
        () -> LibraryStore.get(a).undo(a));
  }

  void folders() {
    ArrayList<String> roots = new ArrayList<>(FolderSync.trees(a));
    ArrayList<String> menu = new ArrayList<>(Arrays.asList("자동 동기화 폴더 추가", "지금 동기화"));
    for (String root : roots) menu.add("관리 · " + Uri.decode(Uri.parse(root).getLastPathSegment()));
    new SheetDialog.Builder(a)
        .setTitle("폴더 자동 동기화")
        .setMessage(
            "앱을 열 때와 백그라운드에서 매시간 확인합니다. 배터리 상태에 따라 늦어질 수 있습니다. 사라진 파일은 기록을 보존합니다.\n"
                + FolderSync.prefs(a).getString("report", ""))
        .setItems(
            menu.toArray(new String[0]),
            (d, w) -> {
              if (w == 0) {
                pick(TREE, null, null);
                return;
              }
              if (w == 1) {
                sync(true);
                return;
              }
              String root = roots.get(w - 2);
              new SheetDialog.Builder(a)
                  .setTitle("동기화 폴더")
                  .setMessage(Uri.decode(root) + "\n해제해도 보관함과 원본 파일은 유지됩니다.")
                  .setNeutralButton("권한 다시 선택", (dd, ww) -> pick(TREE, null, null))
                  .setPositiveButton(
                      "동기화 해제",
                      (dd, ww) -> {
                        FolderSync.register(a, root, false);
                        a.render();
                      })
                  .setNegativeButton("닫기", null)
                  .show();
            })
        .show();
  }

  void sync(boolean force) {
    if (FolderSync.trees(a).isEmpty()) {
      if (force) a.toast("폴더를 먼저 등록하세요.");
      return;
    }
    FolderSync.refresh(
        a,
        force,
        () -> {
          if (!a.destroyed) {
            if (force) a.toast(FolderSync.prefs(a).getString("report", ""));
            if (a.visibleScreen) a.render();
          }
        });
  }

  void pick(int code, String mime, String filename) {
    Intent i =
        new Intent(
            code == TREE
                ? Intent.ACTION_OPEN_DOCUMENT_TREE
                : filename == null ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT);
    if (code != TREE) i.addCategory(Intent.CATEGORY_OPENABLE).setType(mime);
    if (filename != null) i.putExtra(Intent.EXTRA_TITLE, filename);
    if (code == TREE || code == RELINK)
      i.addFlags(
          Intent.FLAG_GRANT_READ_URI_PERMISSION
              | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
              | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    try {
      a.startActivityForResult(i, code);
    } catch (ActivityNotFoundException e) {
      a.toast("파일 선택 앱을 확인하세요.");
    }
  }

  void relink(Library.Track t) {
    task().edit().putString("track", t.id).apply();
    pick(RELINK, "*/*", null);
  }

  void export(String name) {
    task().edit().putString("list", name).apply();
    new SheetDialog.Builder(a)
        .setTitle("재생목록 내보내기")
        .setItems(
            new String[] {"M3U8 · UTF-8", "M3U · UTF-8"},
            (d, w) ->
                pick(
                    EXPORT,
                    "audio/x-mpegurl",
                    name.replace('/', '_') + (w == 0 ? ".m3u8" : ".m3u")))
        .show();
  }

  void check() {
    Library snapshot = a.library.copy();
    SheetDialog loading = SheetDialog.loading(a, "파일 연결 확인", "음악 파일을 확인하고 있습니다");
    a.io.execute(
        () -> {
          Map<String, String> broken = new LinkedHashMap<>();
          Set<String> tested = new HashSet<>();
          Set<String> absent = new HashSet<>();
          for (Library.Track t : snapshot.tracks) {
            if (a.destroyed) return;
            if (!tested.add(MusicFiles.key(t.uri))) continue;
            try (android.os.ParcelFileDescriptor fd =
                a.getContentResolver().openFileDescriptor(Uri.parse(t.uri), "r")) {
              if (fd == null) throw new IOException();
            } catch (FileNotFoundException e) {
              Uri uri = Uri.parse(t.uri);
              boolean media = "media".equals(uri.getAuthority());
              String permission = android.os.Build.VERSION.SDK_INT >= 33
                  ? (t.video ? "android.permission.READ_MEDIA_VIDEO" : "android.permission.READ_MEDIA_AUDIO")
                  : "android.permission.READ_EXTERNAL_STORAGE";
              boolean accessible = media
                  ? a.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
                  : "file".equals(uri.getScheme()) || a.checkUriPermission(uri, android.os.Process.myPid(),
                      android.os.Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                          == android.content.pm.PackageManager.PERMISSION_GRANTED;
              if (accessible) absent.add(MusicFiles.key(t.uri));
              broken.put(t.id, (accessible ? "파일을 찾지 못함 · " : "접근 권한 확인 · ") + t.title);
            } catch (SecurityException e) {
              broken.put(t.id, "접근 권한 · " + t.title);
            } catch (Exception e) {
              broken.put(t.id, "이동 또는 열기 실패 · " + t.title);
            }
          }
          ui(
              () -> {
                if (!loading.isShowing()) return;
                loading.dismiss();
                if (broken.isEmpty()) {
                  new SheetDialog.Builder(a).setTitle("파일 확인 완료").setMessage("모든 파일을 열 수 있습니다.").show();
                  return;
                }
                ArrayList<String> ids = new ArrayList<>(broken.keySet());
                ArrayList<Library.Track> missing = new ArrayList<>();
                for (Library.Track t : snapshot.tracks)
                  if (absent.contains(MusicFiles.key(t.uri))) missing.add(t);
                SheetDialog.Builder report = new SheetDialog.Builder(a)
                    .setTitle("연결 끊긴 파일 · " + ids.size() + "개")
                    .setMessage("곡을 눌러 원본 파일을 다시 선택하세요. 읽기 권한이 없거나 일시적으로 열리지 않는 파일은 일괄 제거하지 않습니다.")
                    .setItems(broken.values().toArray(new String[0]), (d, w) -> {
                      Library.Track t = a.library.find(ids.get(w));
                      if (t != null) relink(t);
                    });
                if (!missing.isEmpty())
                  report.setPositiveButton("찾지 못한 항목 정리 · " + missing.size() + "개", (d,w) ->
                      a.cleanup.confirm("연결 끊긴 항목 정리", "이동하거나 저장장치를 분리한 파일도 포함될 수 있습니다.", missing));
                report.show();
              });
        });
  }

  void ui(Runnable r) {
    a.runOnUiThread(
        () -> {
          if (!a.destroyed) r.run();
        });
  }

  boolean result(int code, Uri uri, int flags) {
    if (code < TREE || code > RESTORE) return false;
    if (uri == null || !"content".equals(uri.getScheme())) return true;
    if (code == TREE || code == RELINK) {
      try {
        int mask =
            Intent.FLAG_GRANT_READ_URI_PERMISSION
                | (flags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
          a.getContentResolver().takePersistableUriPermission(uri, mask);
        } catch (SecurityException e) {
          a.getContentResolver()
              .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
      } catch (Exception e) {
        a.toast("지속적인 읽기 권한을 허용할 위치를 선택하세요.");
        return true;
      }
    }
    if (code == TREE) {
      if (!android.provider.DocumentsContract.isTreeUri(uri)) {
        a.toast("폴더를 선택하세요.");
        return true;
      }
      FolderSync.register(a, uri.toString(), true);
      sync(true);
      return true;
    }
    if (code == RESTORE) {
      preview(uri);
      return true;
    }
    Library snapshot = a.library.copy();
    if (code == BACKUP) {
      backup(snapshot, uri);
      return true;
    }
    String id = task().getString("track", ""), name = task().getString("list", "");
    a.io.execute(
        () -> {
          try {
            ContentResolver cr = a.getContentResolver();
            if (code == RELINK) {
              Library.Track n = Library.empty(a).add(uri);
              n.fingerprint = FolderSync.hash(a, uri, new AtomicBoolean());
              ui(
                  () -> {
                    Library.Track t = a.library.find(id);
                    if (t == null) return;
                    Library.Track existing = a.library.byDocument(n.uri);
                    if (existing != null
                        && !MusicFiles.key(t.uri).equals(MusicFiles.key(existing.uri))) {
                      a.toast("이미 보관함에 있는 파일입니다.");
                      return;
                    }
                    new SheetDialog.Builder(a)
                        .setTitle("파일 다시 연결")
                        .setMessage(
                            t.title
                                + " → "
                                + n.title
                                + "\n같은 원본을 참조하는 모든 구간과 가사, 표지, 기록을 유지합니다."
                                + (!t.fingerprint.isEmpty() && !t.fingerprint.equals(n.fingerprint)
                                    ? "\n파일 내용이 이전과 다릅니다."
                                    : ""))
                        .setNegativeButton("취소", null)
                        .setPositiveButton(
                            "연결",
                            (d, w) -> {
                              if (!MusicFiles.key(t.uri).equals(MusicFiles.key(n.uri)))
                                FolderSync.exclude(a, t, true);
                              else n.tree = t.tree;
                              Set<String> ids = FolderSync.link(a.library, t, n);
                              if (ids == null) {
                                FolderSync.exclude(a, t, false);
                                a.toast("구간보다 짧은 파일입니다.");
                                return;
                              }
                              FolderSync.exclude(a, t, false);
                              a.library.save(
                                  null,
                                  ok -> {
                                    if (ok) FolderSync.reload(a.getApplicationContext(), ids);
                                  });
                              a.render();
                            })
                        .show();
                  });
            } else if (code == EXPORT) {
              if (snapshot.byDocument(uri.toString()) != null) throw new IOException();
              try (OutputStream out = cr.openOutputStream(uri, "wt")) {
                PlaylistIO.write(a, snapshot, name, out);
              }
              a.toast("재생목록을 저장했습니다.");
            } else if (code == IMPORT) {
              try (InputStream in = cr.openInputStream(uri)) {
                PlaylistIO parsed = PlaylistIO.parse(a, snapshot, in);
                ui(
                    () -> {
                      if (parsed.ids.isEmpty()) {
                        a.toast("보관함에 일치하는 곡이 없습니다.");
                        return;
                      }
                      a.prompt(
                          "가져오기 " + parsed.ids.size() + "곡 · 제외 " + parsed.skipped + "곡",
                          parsed.title,
                          value -> {
                            String key = value.trim();
                            if (key.isEmpty()) return;
                            int suffix = 2;
                            while (a.library.playlists.containsKey(key))
                              key = value.trim() + " (" + suffix++ + ")";
                            parsed.ids.removeIf(k -> a.library.find(k) == null);
                            a.library.playlists.put(key, parsed.ids);
                            a.library.save();
                            a.render();
                            a.toast("재생목록을 추가했습니다.");
                          });
                    });
              }
            }
          } catch (Exception e) {
            a.toast("파일을 처리하지 못했습니다. 형식과 접근 권한을 확인하세요.");
          }
        });
    return true;
  }

  void archive() {
    ArrayList<String> menu = new ArrayList<>(Arrays.asList("백업 만들기", "백업 파일에서 복원"));
    if (LibraryArchive.previous(a).isFile()) menu.add("복원 직전 상태로 돌아가기");
    new SheetDialog.Builder(a)
        .setTitle("백업 및 복원")
        .setMessage(
            "재생목록, 저장한 구간, 가사, 앨범아트, 이퀄라이저, 앱 설정과 청취 기록을 ZIP 파일로 저장합니다. ZIP 파일은 암호화되지 않습니다.\n\n"
                + "음악과 동영상 원본은 따로 복사하세요. 새 기기에서는 폴더 접근 권한을 다시 허용해야 합니다.")
        .setItems(
            menu.toArray(new String[0]),
            (d, w) -> {
              if (w == 0)
                pick(
                    BACKUP, "application/zip", "CoolPlayer-" + System.currentTimeMillis() + ".zip");
              else if (w == 1) pick(RESTORE, "*/*", null);
              else preview(null);
            })
        .show();
  }

  void backup(Library lib, Uri uri) {
    Listening.io.execute(
        () -> {
          try {
            if (lib.byDocument(uri.toString()) != null) throw new IOException();
            LibraryArchive data = LibraryArchive.capture(a, lib);
            try (OutputStream out = a.getContentResolver().openOutputStream(uri, "wt")) {
              data.write(out);
            }
            a.toast("백업을 저장했습니다.");
          } catch (Exception e) {
            a.toast("백업 실패 · " + e.getMessage());
          }
        });
  }

  void preview(Uri uri) {
    a.io.execute(
        () -> {
          try (InputStream in =
              uri == null
                  ? new FileInputStream(LibraryArchive.previous(a))
                  : a.getContentResolver().openInputStream(uri)) {
            LibraryArchive next = LibraryArchive.read(a, in);
            a.runOnUiThread(
                () -> {
                  if (a.destroyed) {
                    next.discard();
                    return;
                  }
                  SheetDialog dialog =
                      new SheetDialog.Builder(a)
                          .setTitle("현재 보관함을 교체할까요?")
                          .setMessage(
                              next.library.tracks.size()
                                  + "곡 · 재생목록 "
                                  + next.library.playlists.size()
                                  + "개\n현재 보관함과 설정을 먼저 기기에 백업합니다. 복원 후 폴더와 파일 접근 권한을 확인하세요.")
                          .setNegativeButton("취소", (d, w) -> next.discard())
                          .setPositiveButton("복원", (d, w) -> restore(next))
                          .show();
                  dialog.setOnCancelListener(d -> next.discard());
                });
          } catch (Exception e) {
            a.toast("백업을 읽을 수 없습니다. 기존 보관함을 유지합니다.");
          }
        });
  }

  void restore(LibraryArchive next) {
    if (a.importing
        || ExportService.busy
        || FolderSync.busy.get()
        || LibraryStore.get(a).failure != null) {
      next.discard();
      a.toast("진행 중인 작업이나 보관함 상태를 확인하세요.");
      return;
    }
    if (AnalysisJob.pending(a)) AnalysisJob.pause(a);
    if (a.player != null) a.player.pause();
    PlaybackService live = PlaybackService.active();
    if (live != null) {
      live.tools.history.sync(live.player, -1, live.tools.driving());
      live.tools.history.reset(live.player);
    }
    Library old = a.library.copy();
    long expected = LibraryStore.get(a).nextRevision();
    SheetDialog wait =
        new SheetDialog.Builder(a).setTitle("백업을 복원하는 중…").setView(new ProgressBar(a)).show();
    wait.setCancelable(false);
    Context c = a.getApplicationContext();
    Listening.io.execute(
        () -> {
          try {
            LibraryArchive prior = LibraryArchive.capture(c, old);
            File previous = LibraryArchive.previous(c),
                temp = File.createTempFile("restore-", ".tmp", c.getNoBackupFilesDir());
            try {
              try (OutputStream out = new FileOutputStream(temp)) {
                prior.write(out);
              }
              Files.move(
                  temp.toPath(),
                  previous.toPath(),
                  StandardCopyOption.ATOMIC_MOVE,
                  StandardCopyOption.REPLACE_EXISTING);
            } finally {
              temp.delete();
            }
            if (LibraryStore.get(c).nextRevision() != expected
                || !LibraryArchive.journal(c).edit().putLong("expected", expected).commit())
              throw new IOException("보관함 변경 · 다시 시도하세요.");
            try {
              next.installExtras(c);
            } catch (Exception e) {
              prior.installExtras(c);
              if (!LibraryArchive.journal(c).edit().clear().commit())
                throw new IOException("복구 기록 저장 실패");
              throw e;
            }
            a.runOnUiThread(
                () -> {
                  LibraryStore store = LibraryStore.get(c);
                  Library editor = store.editing();
                  store.irreversible();
                  editor.load(next.library);
                  editor.save(
                      null,
                      ok -> {
                        if (!ok) {
                          editor.load(old);
                          Listening.io.execute(
                              () -> {
                                try {
                                  prior.installExtras(c);
                                  if (!LibraryArchive.journal(c).edit().clear().commit())
                                    throw new IOException("복구 기록 저장 실패");
                                } catch (Exception error) {
                                  android.util.Log.e(
                                      "CoolPlayer", "Restore rollback pending", error);
                                }
                              });
                          if (!a.destroyed) {
                            wait.dismiss();
                            a.showRecovery();
                          }
                          return;
                        }
                        LibraryArchive.journal(c).edit().clear().apply();
                        PlaybackService s = PlaybackService.active();
                        if (s != null && s.player != null) {
                          s.tools.continuity.suspended = true;
                          try {
                            s.player.clearMediaItems();
                          } finally {
                            s.tools.continuity.suspended = false;
                          }
                        }
                        c.getSharedPreferences("playback", 0).edit().remove("queue").apply();
                        FolderSync.schedule(c);
                        AnalysisStore.work.execute(
                            () -> {
                              AnalysisStore.open(c);
                              AnalysisStore.invalidate(
                                  c, new HashSet<>(AnalysisStore.tracks.keySet()));
                            });
                        if (!a.destroyed) {
                          wait.dismiss();
                          a.now = false;
                          a.playlistFilter = a.albumFilter = "";
                          a.colors();
                          a.render();
                          a.toast("복원 완료 · 연결 끊긴 파일 찾기에서 권한을 확인하세요.");
                        }
                      });
                });
          } catch (Exception e) {
            next.discard();
            ui(
                () -> {
                  wait.dismiss();
                  a.toast("복원 실패 · " + e.getMessage());
                });
          }
        });
  }
}
