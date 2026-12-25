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

  /** What the file holds, each value under its name. */
  static Map<String, String> facts(MainActivity a, Library.Track t) {
    Map<String, String> out = new LinkedHashMap<>();
    out.put("가수", t.artist);
    out.put("앨범", t.album + (t.year.isEmpty() ? "" : " · " + t.year));
    out.put("장르", t.genre);
    out.put("길이", Library.time(t.duration));
    if (t.clip()) out.put("원본에서 잘라낸 곳", Chapters.time(t.startMs) + " – " + Chapters.time(t.endMs));
    Uri uri = Uri.parse(t.uri);
    String size = "";
    try (android.os.ParcelFileDescriptor fd = a.getContentResolver().openFileDescriptor(uri, "r")) {
      if (fd != null && fd.getStatSize() >= 0) size = " · " + Formatter.formatFileSize(a, fd.getStatSize());
    } catch (Exception e) {
      out.put("상태", a.tr("파일을 열 수 없습니다. 권한이나 저장장치 연결을 확인하세요."));
    }
    out.put("파일", t.format + size);
    MediaExtractor extractor = new MediaExtractor();
    try {
      extractor.setDataSource(a, uri, null);
      for (int i = 0; i < extractor.getTrackCount(); i++) {
        MediaFormat f = extractor.getTrackFormat(i);
        String mime = f.getString(MediaFormat.KEY_MIME);
        if (mime == null) continue;
        List<String> parts = new ArrayList<>();
        if (mime.startsWith("audio/")) {
          int rate = number(f, MediaFormat.KEY_SAMPLE_RATE), channels = number(f, MediaFormat.KEY_CHANNEL_COUNT),
              bits = number(f, MediaFormat.KEY_BIT_RATE);
          if (rate == 0) rate = t.sampleRate;
          if (rate > 0) parts.add(new java.text.DecimalFormat("0.#").format(rate / 1000d) + " kHz");
          if (t.bitDepth > 0) parts.add(String.format(a.tr("%d비트"), t.bitDepth));
          if (channels > 0) parts.add(a.tr(channels == 1 ? "모노" : channels == 2 ? "스테레오" : channels + " ch"));
          if (bits > 0) parts.add(bits / 1000 + " kbps");
          if (!parts.isEmpty()) out.putIfAbsent("소리", String.join(" · ", parts));
        } else if (mime.startsWith("video/"))
          out.putIfAbsent("화면", number(f, MediaFormat.KEY_WIDTH) + " × " + number(f, MediaFormat.KEY_HEIGHT));
      }
    } catch (Exception ignored) {
      // The rest is still worth showing.
    } finally {
      extractor.release();
    }
    out.put("위치", place(t));
    out.values().removeIf(v -> v.trim().isEmpty());
    return out;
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
    a.io.execute(() -> {
      Map<String, String> facts = facts(a, t);
      a.organizer.ui(() -> {
        Panel panel = new Panel(a, t.title);
        LinearLayout card = a.pages.card();
        card.setPadding(a.dp(16), a.dp(8), a.dp(16), a.dp(8));
        for (Map.Entry<String, String> e : facts.entrySet()) {
          LinearLayout row = a.row();
          row.setGravity(android.view.Gravity.TOP);
          row.setPadding(0, a.dp(8), 0, a.dp(8));
          row.addView(a.text(e.getKey(), 14, a.muted), new LinearLayout.LayoutParams(a.dp(92), -2));
          android.widget.TextView value = a.text(e.getValue(), 15, a.ink);
          value.setTextIsSelectable(true);
          row.addView(value, new LinearLayout.LayoutParams(0, -2, 1));
          card.addView(row);
        }
        panel.view(card);
        panel.space(8);
        panel.action("edit", "곡 정보 편집", () -> { panel.dismiss(); TagEditor.open(a, Collections.singletonList(t)); });
        panel.action("link", "파일 다시 연결", () -> { panel.dismiss(); a.organizer.relink(t); });
        panel.show();
      });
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

  /** A time to type, or to take from the song while it is being heard. */
  private static Panel.Field moment(Panel panel, Library.Track t, String name, long at) {
    MainActivity a = panel.a;
    Panel.Field field = panel.text(name, Chapters.time(at));
    field.rule(v -> {
      try {
        Chapters.millis(v);
        return null;
      } catch (IllegalArgumentException e) {
        return "1:23.5처럼 분:초로 적어 주세요";
      }
    });
    if (a.current() == t && a.player != null) panel.action("clock", String.format(a.tr("지금 듣는 곳을 %s으로"), a.tr(name)),
        () -> field.input.setText(Chapters.time(t.startMs + a.player.getCurrentPosition())));
    return field;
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
                  Panel panel = new Panel(a, "구간 시작과 끝 바꾸기");
                  panel.note(String.format(a.tr("원본 길이 %s"), Chapters.time(duration)));
                  Panel.Field title = panel.text("제목", t.title).rule(v -> v.isEmpty() ? "제목을 입력해 주세요" : null);
                  Panel.Field start = moment(panel, t, "시작", t.startMs), end = moment(panel, t, "끝", t.endMs);
                  panel.show("저장", () -> {
                    if (a.library.find(t.id) != t) return "곡이 바뀌었습니다. 다시 열어 주세요";
                    Library.Track next = t.copy();
                    try {
                      change(next, title.text(), Chapters.millis(start.text()), Chapters.millis(end.text()), duration);
                    } catch (IllegalArgumentException e) {
                      return "원본 안에서 0.25초보다 긴 구간을 정해 주세요";
                    }
                    for (Library.Track other : a.library.tracks)
                      if (other != t && other.mediaKey().equals(next.mediaKey())) return "이미 같은 구간이 있습니다.";
                    long shift = t.startMs - next.startMs;
                    if (shift != 0 && !t.lyrics.isEmpty()) {
                      android.content.SharedPreferences p = a.getSharedPreferences("settings", 0);
                      p.edit().putLong("offset:" + t.id, p.getLong("offset:" + t.id, 0) + shift).apply();
                    }
                    a.library.replace(next);
                    a.library.save(next, ok -> {
                      if (ok) FolderSync.reload(a.getApplicationContext(), Collections.singleton(next.id));
                    });
                    a.getSharedPreferences("positions", 0).edit().remove(t.id).apply();
                    a.render();
                    return null;
                  });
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
