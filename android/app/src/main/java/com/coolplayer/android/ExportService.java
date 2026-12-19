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
    stop = new AtomicBoolean();
    try {
      c.startForegroundService(new Intent(c, ExportService.class).setData(target));
    } catch (RuntimeException e) {
      busy = false;
      state(c).edit().putString("error", "앱을 열고 다시 시도하세요.").apply();
    }
  }

  final Handler ui = new Handler(Looper.getMainLooper());
  boolean running;

  Notification notice(String title) {
    return new Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(title)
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
        new NotificationChannel(CHANNEL, "오디오 추출", NotificationManager.IMPORTANCE_LOW));
    String title = target == null ? "오디오 추출 중" : "오디오 저장 중";
    try {
      startForeground(1711, notice(title));
    } catch (RuntimeException e) {
      finishWork("백그라운드 실행이 제한되었습니다. 앱에서 다시 시도하세요.");
      return START_NOT_STICKY;
    }
    AtomicBoolean token = stop;
    new Thread(
            () -> {
              SharedPreferences p = state(this);
              File temp = null;
              try {
                Library lib = LibraryStore.get(this).editing();
                if (LibraryStore.get(this).failure != null) throw new IOException("보관함을 먼저 복구하세요.");
                if (p.contains("batch") && target == null) {
                  Concert.process(this, p, token);
                  finishWork(null);
                  return;
                }
                Library.Track src = Library.catalog(this).find(p.getString("source", ""));
                if (target == null) {
                  if (src == null || !src.uri.equals(p.getString("uri", "")))
                    throw new IOException("원본을 확인하세요.");
                  Uri uri = Uri.parse(src.uri);
                  AudioExport.Mode mode = AudioExport.Mode.valueOf(p.getString("mode", ""));
                  AudioExport.exportAudio.set(p.getInt("audio", 0));
                  boolean mix = p.contains("alternate");
                  String ext = mix ? "mp4" : AudioExport.extension(this, uri, mode);
                  temp = File.createTempFile("audio-", "." + ext, getNoBackupFilesDir());
                  if (mix) {
                    Library.Track alt = Library.catalog(this).find(p.getString("alternate", ""));
                    if (alt == null || !alt.uri.equals(p.getString("altUri", "")))
                      throw new IOException("대체 음원 연결을 확인하세요");
                    Replacement.render(
                        this, src, alt, p.getInt("delay", 0), temp, token, v -> progress = v);
                  } else
                    AudioExport.export(
                        this,
                        uri,
                        p.getLong("from", 0),
                        p.getLong("to", 0),
                        mode,
                        temp,
                        token,
                        v -> {
                          if (v >= progress + 2) {
                            progress = v;
                            try {
                              manager.notify(1711, notice(title));
                            } catch (SecurityException ignored) {
                            }
                          }
                        });
                  AudioExport.check(token);
                  if (!p.edit().putString("file", temp.getName()).remove("error").commit())
                    throw new IOException("저장공간 부족");
                  temp = null;
                  finishWork(null);
                  return;
                }
                File f = staged(this);
                if (f == null || !f.isFile()) throw new IOException("임시 파일이 없습니다.");
                if (!"content".equals(target.getScheme())
                    || Library.catalog(this).byDocument(target.toString()) != null)
                  throw new IOException("기존 파일을 덮어쓸 수 없습니다.");
                String fileId = MusicFiles.fileId(getContentResolver(), target);
                String original = p.getString("uri", src == null ? "" : src.uri);
                if (MusicFiles.key(original).equals(MusicFiles.key(target.toString()))
                    || (!original.isEmpty()
                        && fileId != null
                        && fileId.equals(
                            MusicFiles.fileId(getContentResolver(), Uri.parse(original)))))
                  throw new IOException("원본과 같은 위치입니다.");
                String alternate = p.getString("altUri", "");
                if (!alternate.isEmpty()
                    && (MusicFiles.key(alternate).equals(MusicFiles.key(target.toString()))
                        || fileId != null
                            && fileId.equals(
                                MusicFiles.fileId(getContentResolver(), Uri.parse(alternate)))))
                  throw new IOException("대체 음원과 같은 위치입니다");
                MediaPanel.transfer(this, f, target);
                Library.Track t = Library.empty(this).add(target);
                ui.post(
                    () -> {
                      if (src != null) {
                        t.title = src.title;
                        t.artist = src.artist;
                        t.album = src.album;
                        t.genre = src.genre;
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
                            else finishWork("파일은 저장했습니다. 보관함을 확인하세요.");
                          });
                    });
              } catch (Exception ex) {
                finishWork(
                    token.get()
                        ? "추출 중지"
                        : (target == null ? "추출 실패 · " : "저장 실패 · 불완전한 파일이 남을 수 있습니다. ")
                            + ex.getMessage());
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
    finishWork("시간 제한 · 다시 시도하세요.");
  }
}
