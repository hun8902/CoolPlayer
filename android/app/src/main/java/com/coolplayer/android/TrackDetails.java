package com.coolplayer.android;

import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.text.format.Formatter;
import android.widget.*;
import androidx.media3.common.PlaybackException;
import java.util.*;

final class TrackDetails {
  static int number(MediaFormat f, String key) {
    try {
      return f.getInteger(key);
    } catch (Exception ignored) {
      return 0;
    }
  }

  static String describe(MainActivity a, Library.Track t) throws Exception {
    Uri uri = Uri.parse(t.uri);
    StringBuilder msg =
        new StringBuilder(
            t.artist + "\n" + t.album + "\n\n" + t.format + " · " + Library.time(t.duration));
    try (android.os.ParcelFileDescriptor fd = a.getContentResolver().openFileDescriptor(uri, "r")) {
      if (fd != null && fd.getStatSize() >= 0)
        msg.append("\n").append(Formatter.formatFileSize(a, fd.getStatSize()));
    }
    MediaExtractor extractor = new MediaExtractor();
    try {
      extractor.setDataSource(a, uri, null);
      for (int i = 0; i < extractor.getTrackCount(); i++) {
        MediaFormat f = extractor.getTrackFormat(i);
        String mime = f.getString(MediaFormat.KEY_MIME);
        if (mime == null || !(mime.startsWith("audio/") || mime.startsWith("video/"))) continue;
        msg.append("\n").append(mime);
        int rate = number(f, MediaFormat.KEY_SAMPLE_RATE),
            channels = number(f, MediaFormat.KEY_CHANNEL_COUNT),
            bits = number(f, MediaFormat.KEY_BIT_RATE);
        if (rate == 0 && mime.startsWith("audio/")) rate = t.sampleRate;
        if (rate > 0) msg.append(" · ").append(rate).append(" Hz");
        if (channels > 0) msg.append(" · ").append(channels).append(" ch");
        if (bits > 0) msg.append(" · ").append(bits / 1000).append(" kbps");
      }
      if (t.bitDepth > 0) msg.append(" · ").append(t.bitDepth).append(" bit");
    } finally {
      extractor.release();
    }
    MediaMetadataRetriever meta = new MediaMetadataRetriever();
    try {
      meta.setDataSource(a, uri);
      String b = meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
      if (b != null) msg.append("\n").append(String.format(a.tr("전체 평균 %d kbps"), Long.parseLong(b) / 1000));
    } finally {
      meta.release();
    }
    if (t.clip())
      msg.append("\n")
          .append(String.format(a.tr("원본 구간  %1$s – %2$s"), Chapters.time(t.startMs), Chapters.time(t.endMs)));
    return msg.toString();
  }

  static void show(MainActivity a, Library.Track t) {
    if (RemoteGuard.details(a, t)) return;
    a.io.execute(
        () -> {
          String description;
          try {
            description = describe(a, t);
          } catch (Exception e) {
            description =
                t.artist
                    + "\n"
                    + t.album
                    + "\n"
                    + t.format
                    + " · "
                    + Library.time(t.duration)
                    + "\n"
                    + a.tr("파일 권한 또는 형식을 확인하세요.");
          }
          String msg = description + "\n\n" + t.uri;
          a.organizer.ui(
              () ->
                  new SheetDialog.Builder(a)
                      .setTitle(t.title)
                      .setMessage(msg)
                      .setPositiveButton("닫기", null)
                      .setNeutralButton("파일 다시 연결", (d, w) -> a.organizer.relink(t))
                      .show());
        });
  }

  static String diagnosis(int code) {
    if (code == PlaybackException.ERROR_CODE_IO_NO_PERMISSION)
      return "파일 읽기 권한이 없습니다. 파일이나 폴더를 다시 선택하세요.";
    if (code == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
      return "파일을 찾을 수 없습니다. 이동, 삭제 또는 저장장치 연결을 확인하세요.";
    if (code >= 3000 && code < 5000) return "파일 형식 또는 코덱을 지원하지 않거나 파일이 손상되었습니다.";
    if (code >= 5000 && code < 6000) return "오디오 출력 기기를 확인하세요.";
    return "파일과 저장장치 연결을 확인하세요.";
  }

  static void error(MainActivity a, Library.Track t, PlaybackException e) {
    if (RemoteGuard.show(a, t, e)) return;
    if (a.destroyed || !a.visibleScreen) return;
    SheetDialog.Builder b =
        new SheetDialog.Builder(a)
            .setTitle("재생할 수 없습니다")
            .setMessage((t == null ? "" : t.title + "\n\n") + diagnosis(e.errorCode))
            .setNegativeButton("자세히", (d, w) -> new SheetDialog.Builder(a).setTitle("오류 정보")
                .setMessage(e.getErrorCodeName() + " (" + e.errorCode + ")" + (t == null ? "" : "\n" + t.format + "\n" + place(t))).show())
            .setPositiveButton(
                "다시 시도",
                (d, w) -> {
                  if (a.player != null) {
                    a.player.prepare();
                    a.player.play();
                  }
                });
    if (t != null) b.setNeutralButton("파일 다시 연결", (d, w) -> a.organizer.relink(t));
    b.show();
  }

  /** A folder and file name a person can find again, never a content address. */
  static String place(Library.Track t) {
    if (t.uri.startsWith("file:")) return SongOrder.file(t);
    String folder = LibraryCleanup.folder(t).replaceFirst("^primary:", "내장 저장공간/");
    int split = folder.indexOf(" · ");
    if (split >= 0) folder = folder.substring(split + 3);
    return (folder.isEmpty() ? "" : folder + "/") + SongOrder.file(t);
  }

  /** Every song passed over since the list was last opened. */
  static void skipped(MainActivity a, Map<String, PlaybackException> broken) {
    List<Library.Track> songs = new ArrayList<>();
    List<String> names = new ArrayList<>();
    for (Map.Entry<String, PlaybackException> e : broken.entrySet()) {
      Library.Track t = a.library.find(e.getKey());
      if (t == null) continue;
      songs.add(t);
      names.add(t.title + "\n" + a.tr(diagnosis(e.getValue().errorCode)));
    }
    if (songs.size() == 1) { error(a, songs.get(0), broken.get(songs.get(0).id)); return; }
    a.studio.menu("재생하지 못한 곡", names.toArray(new String[0]), i -> error(a, songs.get(i), broken.get(songs.get(i).id)));
  }

  static void change(Library.Track t, String title, long from, long to, long duration) {
    if (!t.clip() || title.trim().isEmpty() || from < 0 || to > duration || to - from < 250)
      throw new IllegalArgumentException("제목과 원본 안의 0.25초 이상 구간을 확인하세요.");
    t.title = title.trim();
    t.startMs = from;
    t.endMs = to;
    t.duration = to - from;
  }

  static void edit(MainActivity a, Library.Track t) {
    a.io.execute(
        () -> {
          MediaMetadataRetriever r = new MediaMetadataRetriever();
          try {
            r.setDataSource(a, Uri.parse(t.uri));
            long duration =
                Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            a.organizer.ui(
                () -> {
                  LinearLayout box = a.column();
                  EditText title = new EditText(a);
                  title.setSingleLine();
                  title.setText(t.title);
                  box.addView(title);
                  EditText start = a.media.time("시작", t.startMs), end = a.media.time("종료", t.endMs);
                  box.addView(a.text("시작", 13, a.muted));
                  box.addView(start);
                  box.addView(a.text("종료", 13, a.muted));
                  box.addView(end);
                  new SheetDialog.Builder(a)
                      .setTitle("구간 편집")
                      .setMessage(String.format(a.tr("원본 길이 %s"), Chapters.time(duration)))
                      .setView(box)
                      .setNegativeButton("취소", null)
                      .setPositiveButton(
                          "저장",
                          (d, w) -> {
                            try {
                              if (a.library.find(t.id) != t) return;
                              Library.Track next = t.copy();
                              change(
                                  next,
                                  title.getText().toString(),
                                  Chapters.millis(start.getText().toString()),
                                  Chapters.millis(end.getText().toString()),
                                  duration);
                              for (Library.Track other : a.library.tracks)
                                if (other != t && other.mediaKey().equals(next.mediaKey()))
                                  throw new IllegalArgumentException("이미 같은 구간이 있습니다.");
                              long shift = t.startMs - next.startMs;
                              if (shift != 0 && !t.lyrics.isEmpty()) {
                                android.content.SharedPreferences p =
                                    a.getSharedPreferences("settings", 0);
                                p.edit()
                                    .putLong(
                                        "offset:" + t.id, p.getLong("offset:" + t.id, 0) + shift)
                                    .apply();
                              }
                              a.library.replace(next);
                              a.library.save(
                                  next,
                                  ok -> {
                                    if (ok)
                                      FolderSync.reload(
                                          a.getApplicationContext(),
                                          Collections.singleton(next.id));
                                  });
                              a.getSharedPreferences("positions", 0).edit().remove(t.id).apply();
                              a.render();
                            } catch (IllegalArgumentException e) {
                              a.toast(e.getMessage());
                            }
                          })
                      .show();
                });
          } catch (Exception e) {
            a.toast("원본 길이를 확인할 수 없습니다.");
          } finally {
            try {
              r.release();
            } catch (Exception ignored) {
            }
          }
        });
  }
}
