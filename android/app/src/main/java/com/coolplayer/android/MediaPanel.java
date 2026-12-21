package com.coolplayer.android;

import android.content.*;
import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

/** Video and audio share the service's player, queue, focus, timeline and transport. */
final class MediaPanel {
  static final int SAVE = 61;
  final MainActivity a;
  final ExecutorService jobs = Executors.newSingleThreadExecutor();
  boolean video;
  TextureView screen;
  Player.Listener resize;

  final VideoLab lab;

  MediaPanel(MainActivity a) {
    lab = new VideoLab(a);
    this.a = a;
  }

  void detach() {
    lab.stop();
    PlaybackService s = PlaybackService.active();
    if (s != null && screen != null && s.surface == screen) s.video(null);
    if (resize != null && a.player != null) a.player.removeListener(resize);
    screen = null;
    resize = null;
  }

  void toggle() {
    if (a.vehicle) {
      a.toast("차량 연결 중에는 음악 모드만 사용할 수 있습니다.");
      return;
    }
    video = !video;
    a.showPhoneLyrics = false;
    a.fullLyrics = false;
    a.now = true;
    a.render();
  }

  void display(LinearLayout parent) {
    FrameLayout frame = new FrameLayout(a);
    frame.setBackgroundColor(Color.BLACK);
    parent.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
    TextureView view = screen = new TextureView(a);
    view.setKeepScreenOn(true);
    view.setContentDescription("동영상 · 눌러서 음악 모드로 전환");
    frame.addView(view, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
    view.setOnClickListener(v -> toggle());
    view.setOnLongClickListener(
        v -> {
          if (a.current() != null) lab.show(a.current());
          return true;
        });
    view.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fit(view));
    resize =
        new Player.Listener() {
          @Override
          public void onTracksChanged(Tracks tracks) {
            lab.apply(a.current());
          }

          @Override
          public void onVideoSizeChanged(VideoSize size) {
            fit(view);
          }
        };
    a.player.addListener(resize);
    view.post(
        () -> {
          PlaybackService s = PlaybackService.active();
          if (screen == view
              && s != null
              && a.visibleScreen
              && !a.vehicle
              && video
              && view.isAttachedToWindow()) {
            s.video(view);
            lab.apply(a.current());
            lab.attach();
          }
        });
  }

  void fit(TextureView v) {
    if (v != screen || a.player == null || v.getWidth() == 0 || v.getHeight() == 0) return;
    VideoSize size = a.player.getVideoSize();
    if (size.height <= 0 || size.width <= 0) return;
    float ratio =
        (size.width * size.pixelWidthHeightRatio / size.height) * v.getHeight() / v.getWidth();
    Matrix m = new Matrix();
    Library.Track t = a.current();
    if (t == null) return;
    int angle = VideoLab.delay(a.studio.get("rotate." + t.id)) * 90,
        zoom = VideoLab.delay(a.studio.get("zoom." + t.id));
    boolean swap = angle % 180 != 0;
    float width = v.getWidth(),
        height = v.getHeight(),
        source = size.width * size.pixelWidthHeightRatio;
    float sx = (swap ? height : width) / source,
        sy = (swap ? width : height) / size.height,
        scale =
            zoom == 1
                ? Math.max(sx, sy)
                : Math.min(sx, sy) * (zoom == 2 ? 1.5f : zoom == 3 ? 2 : 1);
    m.setScale(scale * source / width, scale * size.height / height, width / 2, height / 2);
    m.postRotate(angle, width / 2, height / 2);
    v.setTransform(m);
  }

  void menu(Library.Track t) {
    ArrayList<String> names = new ArrayList<>();
    if (t.video) names.add("동영상으로 재생");
    names.add("시간표로 곡 나누기");
    names.add("구간 추출");
    names.add("앨범아트와 가사 찾기");
    if (t.video) names.add("영상 설정");
    new SheetDialog.Builder(a)
        .setTitle(t.title)
        .setItems(
            names.toArray(new String[0]),
            (d, i) -> {
              if (t.video && i == 0) {
                if (a.vehicle) {
                  a.toast("차량 연결 중에는 음악 모드만 사용할 수 있습니다.");
                  return;
                }
                if (a.player == null) return;
                video = true;
                a.now = true;
                a.showPhoneLyrics = a.fullLyrics = false;
                if (a.current() != t) a.play(Collections.singletonList(t), 0);
                else if (!a.player.isPlaying()) a.toggle();
                a.render();
                return;
              }
              switch (i - (t.video ? 1 : 0)) {
                case 0:
                  split(t, "");
                  break;
                case 1:
                  range(t);
                  break;
                case 3:
                  lab.show(t);
                  break;
                case 2:
                  offer(Collections.singletonList(t));
                  break;
              }
            })
        .show();
  }

  void split(Library.Track src, String text) {
    LinearLayout box = a.column();
    EditText field = new EditText(a);
    field.setHint("00:00 가수 - 첫 곡\n04:12 가수 - 두 번째 곡\n1:03:05 앙코르");
    field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
    field.setGravity(Gravity.TOP);
    field.setMinLines(6);
    field.setMaxLines(12);
    field.setText(text);
    box.addView(field);
    new SheetDialog.Builder(a)
        .setTitle("시간표로 곡 나누기")
        .setView(box)
        .setMessage("한 줄에 시작 시각과 곡명을 입력하세요. 다음 시작 시각이 앞 곡의 끝입니다. 원본은 유지합니다.")
        .validate(() -> {
          try { Chapters.parse(src, field.getText().toString()); return true; }
          catch (IllegalArgumentException e) { field.setError(e.getMessage()); return false; }
        })
        .setPositiveButton(
            "미리 보기",
            (d, w) -> {
              String input = field.getText().toString();
              try {
                ArrayList<Library.Track> parts = Chapters.parse(src, input);
                StringBuilder list = new StringBuilder();
                for (Library.Track t : parts)
                  list.append(Library.time(t.startMs - src.startMs))
                      .append("  ")
                      .append(t.title)
                      .append("  ·  ")
                      .append(Library.time(t.duration))
                      .append('\n');
                new SheetDialog.Builder(a)
                    .setTitle(parts.size() + "곡 · 재생목록 만들기")
                    .setMessage(list.toString())
                    .setNegativeButton("수정", (dd, ww) -> split(src, input))
                    .setPositiveButton("추가", (dd, ww) -> commit(src, parts))
                    .show();
              } catch (IllegalArgumentException e) {
                a.toast(e.getMessage());
                split(src, input);
              }
            })
        .setNegativeButton("취소", null)
        .show();
  }

  void commit(Library.Track src, ArrayList<Library.Track> parts) {
    if (a.library.find(src.id) == null || LibraryStore.get(a).failure != null) return;
    HashMap<String, Library.Track> known = new HashMap<>();
    for (Library.Track t : a.library.tracks) if (t.clip()) known.put(t.mediaKey(), t);
    ArrayList<String> ids = new ArrayList<>();
    ArrayList<Library.Track> saved = new ArrayList<>();
    for (Library.Track t : parts) {
      Library.Track item = known.get(t.mediaKey());
      if (item == null) {
        item = t;
        a.library.append(item);
      }
      ids.add(item.id);
      saved.add(item);
    }
    String name = src.title;
    int n = 2;
    while (a.library.playlists.containsKey(name) && !a.library.playlists.get(name).equals(ids))
      name = src.title + " (" + (n++) + ")";
    a.library.playlists.put(name, ids);
    a.playlistFilter = name;
    a.albumFilter = a.query = "";
    a.tab = "목록";
    a.now = false;
    a.library.save(
        null,
        ok -> {
          if (ok && !a.destroyed) offer(saved);
        });
    a.render();
  }

  EditText time(String label, long ms) {
    EditText field = new EditText(a);
    field.setSingleLine(true);
    field.setHint(label);
    field.setContentDescription(label);
    field.setText(Chapters.time(ms));
    field.setSelectAllOnFocus(true);
    return field;
  }

  void range(Library.Track t) {
    LinearLayout box = a.column();
    EditText start = time("시작", 0), end = time("종료", t.duration);
    box.addView(a.text(a.tr("시작  ·  분:초.밀리초"), 13, a.muted));
    box.addView(start);
    box.addView(a.text(a.tr("종료"), 13, a.muted));
    box.addView(end);
    if (a.current() == t) {
      box.addView(
          a.button(
              "현재 위치를 시작으로", () -> start.setText(Chapters.time(a.player.getCurrentPosition()))));
      box.addView(
          a.button("현재 위치를 끝으로", () -> end.setText(Chapters.time(a.player.getCurrentPosition()))));
    }
    new SheetDialog.Builder(a)
        .setTitle("구간 추출")
        .setView(box)
        .setMessage("원본 그대로 복사하면 시작과 끝이 조금 달라질 수 있습니다. M4A나 MP3를 고르면 파일을 다시 인코딩합니다.")
        .validate(() -> {
          EditText field = start;
          try {
            long from = Chapters.millis(start.getText().toString());
            field = end;
            long to = Chapters.millis(end.getText().toString());
            if (to <= t.duration && to - from >= 250) return true;
            field.setError(a.tr("곡 안에서 0.25초 이상 선택하세요."));
          } catch (IllegalArgumentException e) {
            field.setError(e.getMessage());
          }
          field.requestFocus();
          return false;
        })
        .setPositiveButton(
            "형식 선택",
            (d, w) -> {
              try {
                long from = Chapters.millis(start.getText().toString()),
                    to = Chapters.millis(end.getText().toString());
                if (to > t.duration || to - from < 250)
                  throw new IllegalArgumentException("곡 안에서 0.25초 이상 선택하세요.");
                new SheetDialog.Builder(a)
                    .setTitle("추출 형식")
                    .setItems(
                        new String[] {
                          "원본 그대로 복사", "M4A · AAC", "MP3", "WAV · PCM 16", "FLAC · PCM 16"
                        },
                        (dd, ww) -> extract(t, from, to, AudioExport.Mode.values()[ww]))
                    .show();
              } catch (IllegalArgumentException e) {
                a.toast(e.getMessage());
              }
            })
        .setNegativeButton("취소", null)
        .show();
  }

  void extract(Library.Track source, long from, long to, AudioExport.Mode mode) {
    SharedPreferences p = ExportService.state(a);
    if (p.contains("source") || ExportService.busy) {
      exportStatus();
      return;
    }
    p.edit()
        .clear()
        .putString("source", source.id)
        .putString("uri", source.uri)
        .putString("title", source.title)
        .putLong("from", source.startMs + from)
        .putLong("to", source.startMs + to)
        .putBoolean("full", from == 0 && to == source.duration)
        .putInt("audio", Math.max(0, VideoLab.delay(a.studio.get("audio." + source.id))))
        .putString("mode", mode.name())
        .apply();
    ExportService.start(a, null);
    watch(true);
  }

  boolean watching;

  void watch(boolean autoSave) {
    if (watching) return;
    watching = true;
    TextView label = a.text("준비 중…", 15, a.ink);
    SheetDialog.Builder b =
        new SheetDialog.Builder(a)
            .setTitle("음원 추출")
            .setView(label)
            .setNegativeButton("백그라운드로", null);
    if (autoSave) b.setNeutralButton("중지", (d, w) -> ExportService.stop.set(true));
    SheetDialog dialog = b.show();
    dialog.setOnDismissListener(d -> watching = false);
    a.handler.postDelayed(
        new Runnable() {
          public void run() {
            if (a.destroyed || !dialog.isShowing()) return;
            if (ExportService.busy) {
              label.setText(autoSave ? "추출 중 " + ExportService.progress + "%" : "저장 중…");
              a.handler.postDelayed(this, 350);
              return;
            }
            dialog.dismiss();
            if (!a.visibleScreen) return;
            if (autoSave && ExportService.staged(a) != null) chooseTarget();
            else exportStatus();
          }
        },
        300);
  }

  void exportStatus() {
    SharedPreferences p = ExportService.state(a);
    if (ExportService.busy) {
      watch(!p.contains("file"));
      return;
    }
    if (p.contains("batchDone")) {
      a.toast(p.getInt("batchDone", 0) + "곡 저장 완료");
      p.edit().remove("batchDone").apply();
      return;
    }
    if (p.contains("saved")) {
      Library.Track t = a.library.find(p.getString("saved", ""));
      p.edit().remove("saved").apply();
      a.render();
      a.toast("저장하고 보관함에 추가했습니다.");
      if (t != null) offer(Collections.singletonList(t));
      return;
    }
    if (!p.contains("source")) {
      a.toast("대기 중인 작업이 없습니다.");
      return;
    }
    File f = ExportService.staged(a);
    boolean ready = f != null && f.isFile();
    new SheetDialog.Builder(a)
        .setTitle(ready ? "저장할 위치 선택" : "음원 추출 다시 시도")
        .setMessage(
            p.getString("title", "")
                + (p.contains("batch") ? " · " + p.getInt("index", 0) + "곡 완료 · 미완료 곡부터 재개" : "")
                + "\n"
                + p.getString("error", ""))
        .setNegativeButton("닫기", null)
        .setNeutralButton(
            "작업 삭제",
            (d, w) -> {
              if (!ExportService.busy) {
                if (f != null) f.delete();
                p.edit().clear().apply();
              }
            })
        .setPositiveButton(
            ready ? "저장 위치 선택" : "다시 추출",
            (d, w) -> {
              if (ready) chooseTarget();
              else {
                p.edit().remove("file").apply();
                ExportService.start(a, null);
                watch(true);
              }
            })
        .show();
  }

  void chooseTarget() {
    File f = ExportService.staged(a);
    if (f == null) return;
    String ext = f.getName().substring(f.getName().lastIndexOf('.') + 1);
    String mime =
        ext.equals("mp4")
            ? "video/mp4"
            : ext.equals("mp3") ? "audio/mpeg" : ext.equals("m4a") ? "audio/mp4" : "audio/" + ext;
    try {
      a.startActivityForResult(
          new Intent(Intent.ACTION_CREATE_DOCUMENT)
              .addCategory(Intent.CATEGORY_OPENABLE)
              .setType(mime)
              .putExtra(
                  Intent.EXTRA_TITLE,
                  ExportService.state(a)
                          .getString("title", "Audio")
                          .replaceAll("[/\\\\:*?\"<>|]", "_")
                      + "."
                      + ext)
              .addFlags(
                  Intent.FLAG_GRANT_READ_URI_PERMISSION
                      | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                      | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),
          SAVE);
    } catch (ActivityNotFoundException e) {
      a.toast("파일 저장 앱을 찾을 수 없습니다.");
    }
  }

  static void transfer(Context c, File tmp, Uri target) throws Exception {
    try (InputStream in = new FileInputStream(tmp);
        OutputStream out = c.getContentResolver().openOutputStream(target, "wt")) {
      if (out == null) throw new IOException("저장 위치를 열 수 없습니다.");
      byte[] buf = new byte[65536];
      int n;
      while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
    }
  }

  void result(Uri target) {
    if (target == null) {
      a.toast("설정의 오디오 추출 작업에서 다시 저장할 수 있습니다.");
      return;
    }
    if (ExportService.busy || ExportService.staged(a) == null) return;
    try {
      a.getContentResolver()
          .takePersistableUriPermission(
              target,
              Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    } catch (Exception ignored) {
      try {
        a.getContentResolver()
            .takePersistableUriPermission(target, Intent.FLAG_GRANT_READ_URI_PERMISSION);
      } catch (Exception e) {
        a.toast("다시 열 때 파일 접근 권한이 필요할 수 있습니다.");
      }
    }
    ExportService.start(a, target);
    watch(false);
  }

  void offer(List<Library.Track> items) {
    offer(items, true);
  }

  void offer(List<Library.Track> items, boolean includeLyrics) {
    ArrayList<Library.Track> pending = new ArrayList<>();
    boolean wantLyrics = false, wantCovers = false;
    for (Library.Track t : items) {
      boolean empty = includeLyrics && LyricJob.eligible(t, LyricJob.FILL);
      if (empty || t.art.isEmpty()) pending.add(t);
      wantLyrics |= empty;
      wantCovers |= t.art.isEmpty();
    }
    if (pending.isEmpty()) return;
    boolean videoSource = false;
    for (Library.Track t : pending) if (t.video && t.art.isEmpty()) videoSource = true;
    if (!wantCovers) { a.offerBatchLyrics(pending); return; }
    if (!wantLyrics) {
      new SheetDialog.Builder(a).setTitle("앨범아트 찾기")
          .setMessage("표지가 없는 곡만 찾습니다. 온라인 검색 시 곡명, 가수, 앨범명을 iTunes에 보냅니다.")
          .setItems(videoSource ? new String[] {"표지만 검색", "동영상에서 표지 만들기"}
              : new String[] {"표지만 검색"}, (d, w) -> match(pending, w + 2))
          .setNegativeButton("나중에", null).show();
      return;
    }
    String[] options =
        videoSource
            ? new String[] {"표지와 가사 검색", "가사만", "표지만 검색", "동영상에서 표지 만들기"}
            : new String[] {"표지와 가사 검색", "가사만", "표지만 검색"};
    new SheetDialog.Builder(a)
        .setTitle("앨범아트와 가사 찾기")
        .setMessage(
            "비어 있는 항목만 채웁니다. 검색할 때 곡명, 가수, 앨범명과 녹음 ID를 iTunes와 가사 서비스에 보냅니다. "
                + "동영상 표지를 찾지 못하면 영상 속 장면을 사용합니다.")
        .setItems(
            options,
            (d, w) -> {
              if (w == 1) a.offerBatchLyrics(pending);
              else match(pending, w);
            })
        .setNegativeButton("나중에", null)
        .show();
  }

  static String coverUrl(JSONArray matches, Library.Track t) {
    for (int i = 0; i < matches.length(); i++) {
      JSONObject song = matches.optJSONObject(i);
      if (song == null) continue;
      String art = song.optString("artworkUrl100");
      if (!art.startsWith("https://")
          || !LyricsAuto.sameArtist(t.artist, song.optString("artistName"))
          || !LyricsAuto.sameTitle(t.title, song.optString("trackName"), t.artist)) continue;
      if (t.duration > 0
          && song.optLong("trackTimeMillis") > 0
          && Math.abs(song.optLong("trackTimeMillis") - t.duration) > 12000) continue;
      return art.replace("100x100bb", "600x600bb");
    }
    return "";
  }

  static byte[] cover(Context c, Library.Track t) throws Exception {
    try {
      String query = Lyrics.enc(t.artist + " " + t.title);
      String json =
          Lyrics.request(
              "https://itunes.apple.com/search?media=music&entity=song&limit=12&term=" + query);
      String url = coverUrl(new JSONObject(json).getJSONArray("results"), t);
      if (!url.isEmpty()) {
        java.net.HttpURLConnection conn =
            (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        conn.setReadTimeout(12000);
        conn.setConnectTimeout(10000);
        try (InputStream in = conn.getInputStream()) {
          return Library.readBytes(in, 12000000);
        } finally {
          conn.disconnect();
        }
      }
    } catch (Exception ignored) {
    }
    return t.video ? frame(c, t) : null;
  }

  static byte[] frame(Context c, Library.Track t) throws Exception {
    MediaMetadataRetriever r = new MediaMetadataRetriever();
    try {
      r.setDataSource(c, Uri.parse(t.uri));
      Bitmap image =
          r.getScaledFrameAtTime(
              (t.startMs + Math.min(t.duration / 3, 5000)) * 1000,
              MediaMetadataRetriever.OPTION_CLOSEST,
              800,
              800);
      if (image == null) return null;
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      try {
        image.compress(Bitmap.CompressFormat.JPEG, 90, out);
        return out.toByteArray();
      } finally {
        image.recycle();
      }
    } finally {
      r.release();
    }
  }

  void match(ArrayList<Library.Track> items, int mode) {
    AtomicBoolean stop = new AtomicBoolean();
    TextView status = a.text("검색 준비 중…", 14, a.ink);
    SheetDialog dialog =
        new SheetDialog.Builder(a)
            .setTitle("앨범아트와 가사 찾기")
            .setView(status)
            .setNegativeButton("취소", (d, w) -> stop.set(true))
            .create();
    dialog.setOnDismissListener(d -> stop.set(true));
    dialog.show();
    ArrayList<Library.Track> snapshots = new ArrayList<>();
    for (Library.Track t : items) if (t.art.isEmpty()) snapshots.add(t.copy());
    a.batchIo.execute(
        () -> {
          int n = 0, covers = 0;
          for (Library.Track t : snapshots) {
            if (stop.get() || a.destroyed) return;
            int count = ++n;
            a.runOnUiThread(
                () ->
                    status.setText(
                        String.format(
                            Locale.getDefault(),
                            "%d / %d  ·  %s",
                            count,
                            snapshots.size(),
                            t.title)));
            String art = "";
            if (t.art.isEmpty())
              try {
                byte[] data = mode == 3 ? (t.video ? frame(a, t) : null) : cover(a, t);
                if (data != null) art = a.writeArt(t, data);
              } catch (Exception ignored) {
              }
            String foundArt = art;
            CountDownLatch done = new CountDownLatch(1);
            boolean[] applied = {false, false};
            a.runOnUiThread(
                () -> {
                  Library.Track live = a.library.find(t.id);
                  if (stop.get()
                      || a.destroyed
                      || live == null
                      || !live.title.equals(t.title)
                      || !live.artist.equals(t.artist)) {
                    if (!foundArt.isEmpty()) new File(foundArt).delete();
                    done.countDown();
                    return;
                  }
                  if (live.art.isEmpty() && !foundArt.isEmpty()) {
                    live.art = foundArt;
                    applied[0] = true;
                  } else if (!foundArt.isEmpty()) new File(foundArt).delete();
                  if (!applied[0]) {
                    done.countDown();
                    return;
                  }
                  a.library.save(
                      live,
                      ok -> {
                        if (!ok) applied[0] = applied[1] = false;
                        if (!a.destroyed && ok && applied[0] && a.player != null) {
                          for (int i = 0; i < a.player.getMediaItemCount(); i++)
                            if (a.player.getMediaItemAt(i).mediaId.equals(t.id))
                              a.player.replaceMediaItem(i, live.media());
                          PlayerWidget.updateAll(a, a.player);
                        }
                        done.countDown();
                      });
                });
            try {
              done.await();
              if (applied[0]) covers++;
              if (n < items.size()) Thread.sleep(1100);
            } catch (InterruptedException e) {
              return;
            }
          }
          String summary = "표지 " + covers + "개 저장";
          a.runOnUiThread(
              () -> {
                if (!a.destroyed && !stop.get()) {
                  dialog.dismiss();
                  a.render();
                  a.toast(summary);
                  if (mode == 0) {
                    List<Library.Track> lyrics = new ArrayList<>();
                    for (Library.Track song : items)
                      if (LyricData.missing(song) && !LyricData.protectedSong(song))
                        lyrics.add(song);
                    if (!lyrics.isEmpty()) {
                      LyricJob.enqueue(a, lyrics, LyricJob.FILL);
                      a.lyricTools.progress();
                    }
                  }
                }
              });
        });
  }
}
