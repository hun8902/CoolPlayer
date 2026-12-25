package com.coolplayer.android;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Only one export at a time. A completed file survives activity and process recreation. */
public final class ExportService extends Service {
  static final String CHANNEL = "audio-export";
  static volatile boolean busy;
  static volatile int progress;
  /** Which song is being made, in words for the notification and the progress sheet. */
  static volatile String now = "";
  static AtomicBoolean stop = new AtomicBoolean();

  static SharedPreferences state(Context c) {
    return c.getSharedPreferences("pending_audio", 0);
  }

  static File staged(Context c) {
    String file = state(c).getString("file", "");
    if (!file.matches("audio-[A-Za-z0-9_-]+\\.(m4a|mp3|webm|ogg|wav|flac|mp4)")) return null;
    File f = new File(c.getNoBackupFilesDir(), file);
    return f.exists() ? f : new File(c.getCacheDir(), file);
  }

  static void start(Context c, Uri target) {
    if (busy) return;
    busy = true;
    progress = 0;
    now = "";
    stop = new AtomicBoolean();
    try {
      c.startForegroundService(new Intent(c, ExportService.class).setData(target));
    } catch (RuntimeException e) {
      busy = false;
      state(c).edit().putString("error", "앱을 연 상태에서 다시 시도해 주세요.").apply();
    }
  }

  static String reason(Exception e) {
    String words = e.getMessage();
    if (words != null && words.matches("(?s).*[가-힣].*")) return words;
    return e instanceof SecurityException ? "파일이나 폴더를 열 권한이 없습니다. 다시 선택해 주세요."
        : "파일을 읽거나 저장하지 못했습니다. 저장공간과 파일 상태를 확인해 주세요.";
  }

  void show() {
    try {
      getSystemService(NotificationManager.class).notify(1711, notice());
    } catch (SecurityException ignored) {
    }
  }

  final Handler ui = new Handler(Looper.getMainLooper());
  boolean running;

  boolean saving;

  Notification notice() {
    String title = AppLanguage.text(this, saving ? "음원 파일 저장 중" : "음원 파일 만드는 중");
    return new Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(title)
        .setContentText(now)
        .setOnlyAlertOnce(true)
        .setProgress(100, progress, progress == 0)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 32, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
        .setOngoing(true)
        .build();
  }

  public IBinder onBind(Intent i) {
    return null;
  }

  @Override
  public int onStartCommand(Intent i, int flags, int id) {
    if (running) return START_NOT_STICKY;
    running = true;
    Uri target = i.getData();
    NotificationManager manager = getSystemService(NotificationManager.class);
    manager.createNotificationChannel(
        new NotificationChannel(CHANNEL, AppLanguage.text(this, "음원 파일 만들기"), NotificationManager.IMPORTANCE_LOW));
    saving = target != null;
    try {
      startForeground(1711, notice());
    } catch (RuntimeException e) {
      finishWork("앱을 연 상태에서 다시 시도해 주세요.");
      return START_NOT_STICKY;
    }
    AtomicBoolean token = stop;
    new Thread(
            () -> {
              SharedPreferences p = state(this);
              File temp = null;
              try {
                Library lib = LibraryStore.get(this).editing();
                if (LibraryStore.get(this).failure != null) throw new IOException("보관함을 먼저 복구해 주세요.");
                if (p.contains("batch") && target == null) {
                  Concert.process(this, p, token);
                  finishWork(null);
                  return;
                }
                Library.Track src = Library.catalog(this).find(p.getString("source", ""));
                if (target == null) {
                  if (src == null || !src.uri.equals(p.getString("uri", "")))
                    throw new IOException("원본 음원을 찾을 수 없습니다. 보관함에서 곡을 확인해 주세요.");
                  Uri uri = Uri.parse(src.uri);
                  AudioExport.Mode mode = AudioExport.Mode.valueOf(p.getString("mode", ""));
                  now = src.title;
                  AudioExport.exportAudio.set(p.getInt("audio", 0));
                  boolean mix = p.contains("alternate");
                  String ext = mix ? "mp4" : AudioExport.extension(this, uri, mode);
                  temp = File.createTempFile("audio-", "." + ext, getNoBackupFilesDir());
                  if (mix) {
                    Library.Track alt = Library.catalog(this).find(p.getString("alternate", ""));
                    if (alt == null || !alt.uri.equals(p.getString("altUri", "")))
                      throw new IOException("바꿔 넣을 음원을 찾을 수 없습니다. 보관함에서 곡을 확인해 주세요.");
                    Replacement.render(
                        this, src, alt, p.getInt("delay", 0), temp, token, v -> progress = v);
                  } else
                    AudioExport.export(
                        this,
                        uri,
                        p.getLong("from", 0),
                        p.getLong("to", 0),
                        mode,
                        p.getInt("kbps", 0),
                        temp,
                        token,
                        v -> {
                          if (v >= progress + 2) {
                            progress = v;
                            show();
                          }
                        });
                  AudioExport.check(token);
                  if (!mix)
                    temp = AudioExport.tagged(this, temp, src, p.getLong("from", 0) - src.startMs,
                        p.getLong("to", 0) - src.startMs);
                  if (!p.edit().putString("file", temp.getName()).remove("error").commit())
                    throw new IOException("저장공간이 부족합니다.");
                  temp = null;
                  finishWork(null);
                  return;
                }
                File f = staged(this);
                if (f == null || !f.isFile()) throw new IOException("만들어 둔 파일이 없습니다. 처음부터 다시 만들어 주세요.");
                if (!"content".equals(target.getScheme())
                    || Library.catalog(this).byDocument(target.toString()) != null)
                  throw new IOException("보관함에 있는 파일에는 덮어쓸 수 없습니다. 다른 이름을 입력해 주세요.");
                String fileId = MusicFiles.fileId(getContentResolver(), target);
                String original = p.getString("uri", src == null ? "" : src.uri);
                if (MusicFiles.key(original).equals(MusicFiles.key(target.toString()))
                    || (!original.isEmpty()
                        && fileId != null
                        && fileId.equals(
                            MusicFiles.fileId(getContentResolver(), Uri.parse(original)))))
                  throw new IOException("원본 파일에는 덮어쓸 수 없습니다. 다른 이름을 입력해 주세요.");
                String alternate = p.getString("altUri", "");
                if (!alternate.isEmpty()
                    && (MusicFiles.key(alternate).equals(MusicFiles.key(target.toString()))
                        || fileId != null
                            && fileId.equals(
                                MusicFiles.fileId(getContentResolver(), Uri.parse(alternate)))))
                  throw new IOException("바꿔 넣을 음원에는 덮어쓸 수 없습니다. 다른 이름을 입력해 주세요.");
                MediaPanel.transfer(this, f, target);
                Library.Track t = Library.empty(this).add(target);
                ui.post(
                    () -> {
                      if (src != null) {
                        t.title = src.title;
                        t.artist = src.artist;
                        t.album = src.album;
                        t.albumArtist = src.albumArtist;
                        t.genre = src.genre;
                        t.year = src.year;
                        t.number = src.number;
                        t.disc = src.disc;
                        t.composer = src.composer;
                        t.art = src.art;
                        if (p.getBoolean("full", false)) t.lyrics = src.lyrics;
                      }
                      if (lib.byDocument(t.uri) != null) {
                        done(f, lib.byDocument(t.uri));
                        return;
                      }
                      lib.append(t);
                      lib.save(
                          null,
                          ok -> {
                            if (ok) done(f, t);
                            else finishWork("파일은 저장했지만 보관함에 추가하지 못했습니다.");
                          });
                    });
              } catch (Exception ex) {
                finishWork(
                    token.get()
                        ? "중간에 멈췄습니다."
                        : reason(ex) + (target == null ? "" : "\n저장 위치에 완성되지 않은 파일이 남아 있을 수 있습니다."));
              } finally {
                AudioExport.exportAudio.remove();
                if (temp != null) temp.delete();
              }
            },
            "CoolPlayer-export")
        .start();
    return START_NOT_STICKY;
  }

  void done(File f, Library.Track t) {
    state(this).edit().clear().putString("saved", t.id).apply();
    f.delete();
    finishWork(null);
  }

  void finishWork(String error) {
    ui.post(
        () -> {
          if (error != null) state(this).edit().putString("error", error).apply();
          running = false;
          busy = false;
          stopForeground(STOP_FOREGROUND_REMOVE);
          stopSelf();
        });
  }

  @Override
  public void onTimeout(int id, int type) {
    stop.set(true);
    finishWork("시간이 너무 오래 걸려 멈췄습니다. 다시 시도해 주세요.");
  }
}
