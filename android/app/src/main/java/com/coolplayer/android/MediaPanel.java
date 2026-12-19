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

  MediaPanel(MainActivity a) {
    this.a = a;
  }

  void detach() {
    PlaybackService s = PlaybackService.active;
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
    view.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fit(view));
    resize =
        new Player.Listener() {
          @Override
          public void onVideoSizeChanged(VideoSize size) {
            fit(view);
          }
        };
    a.player.addListener(resize);
    view.post(
        () -> {
          PlaybackService s = PlaybackService.active;
          if (screen == view
              && s != null
              && a.visibleScreen
              && !a.vehicle
              && video
              && view.isAttachedToWindow()) s.video(view);
        });
  }

  void fit(TextureView v) {
    if (v != screen || a.player == null || v.getWidth() == 0 || v.getHeight() == 0) return;
    VideoSize size = a.player.getVideoSize();
    if (size.height <= 0 || size.width <= 0) return;
    float ratio =
        (size.width * size.pixelWidthHeightRatio / size.height) * v.getHeight() / v.getWidth();
    Matrix m = new Matrix();
    m.setScale(Math.min(1, ratio), Math.min(1, 1 / ratio), v.getWidth() / 2f, v.getHeight() / 2f);
    v.setTransform(m);
  }

  void menu(Library.Track t) {
    ArrayList<String> names = new ArrayList<>();
    if (t.video) names.add("동영상으로 재생");
    names.add("시간표로 곡 나누기");
    names.add("음원 추출 · 구간 저장");
    names.add("앨범아트 · 가사 자동 매칭");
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
        .setTitle("음원 추출 · 구간 저장")
        .setView(box)
        .setMessage("원본 복사는 압축 프레임 경계에 맞춥니다. M4A와 MP3 변환은 다시 인코딩합니다.")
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
                        new String[] {"원본 오디오 복사 · 지원 코덱", "M4A · AAC", "MP3"},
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
    Library.Track t = source.copy();
    AtomicBoolean stop = new AtomicBoolean();
    TextView status = a.text("준비 중…", 15, a.ink);
    SheetDialog dialog =
        new SheetDialog.Builder(a)
            .setTitle("오디오 추출")
            .setView(status)
            .setNegativeButton("취소", (d, w) -> stop.set(true))
            .create();
    dialog.setOnDismissListener(d -> stop.set(true));
    dialog.show();
    jobs.execute(
        () -> {
          File tmp = null;
          try {
            Uri uri = Uri.parse(t.uri);
            String ext = AudioExport.extension(a, uri, mode);
            File file = tmp = File.createTempFile("audio-", "." + ext, a.getCacheDir());
            int[] last = {-1};
            AudioExport.export(
                a,
                uri,
                t.startMs + from,
                t.startMs + to,
                mode,
                file,
                stop,
                v -> {
                  if (last[0] != v) {
                    last[0] = v;
                    a.runOnUiThread(
                        () ->
                            status.setText(
                                String.format(Locale.getDefault(), "%s  ·  %d%%", t.title, v)));
                  }
                });
            a.runOnUiThread(
                () -> {
                  if (a.destroyed || stop.get()) {
                    file.delete();
                    return;
                  }
                  dialog.dismiss();
                  a.getSharedPreferences("pending_audio", 0)
                      .edit()
                      .putString("file", file.getName())
                      .putString("source", t.id)
                      .putBoolean("full", from == 0 && to == t.duration)
                      .apply();
                  String mime =
                      ext.equals("mp3")
                          ? "audio/mpeg"
                          : ext.equals("webm")
                              ? "audio/webm"
                              : ext.equals("ogg") ? "audio/ogg" : "audio/mp4";
                  try {
                    a.startActivityForResult(
                        new Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType(mime)
                            .putExtra(
                                Intent.EXTRA_TITLE,
                                t.title.replaceAll("[/\\\\:*?\"<>|]", "_") + "." + ext)
                            .addFlags(
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),
                        SAVE);
                  } catch (ActivityNotFoundException e) {
                    result(null);
                    a.toast("파일 저장 앱을 찾을 수 없습니다.");
                  }
                });
          } catch (Exception e) {
            if (tmp != null) tmp.delete();
            a.runOnUiThread(
                () -> {
                  if (!a.destroyed && !stop.get()) {
                    dialog.dismiss();
                    a.toast("추출 실패 · " + e.getMessage());
                  }
                });
          }
        });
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
    SharedPreferences p = a.getSharedPreferences("pending_audio", 0);
    String file = p.getString("file", ""), id = p.getString("source", "");
    boolean full = p.getBoolean("full", false);
    p.edit().clear().apply();
    if (!file.matches("audio-[A-Za-z0-9_-]+\\.(m4a|mp3|webm|ogg)")) {
      if (target != null) a.toast("추출 파일을 다시 만들어 주세요.");
      return;
    }
    File tmp = new File(a.getCacheDir(), file);
    if (target == null) {
      tmp.delete();
      return;
    }
    if (a.library.byDocument(target.toString()) != null || !"content".equals(target.getScheme())) {
      tmp.delete();
      a.toast("기존 파일을 덮어쓸 수 없습니다.");
      return;
    }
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
    Library.Track src = a.library.find(id);
    jobs.execute(
        () -> {
          boolean saved = false;
          try {
            if (!tmp.isFile()) throw new IOException("임시 파일이 없습니다.");
            if (src != null) {
              String srcKey = MusicFiles.fileId(a.getContentResolver(), Uri.parse(src.uri));
              if (srcKey != null
                  && srcKey.equals(MusicFiles.fileId(a.getContentResolver(), target)))
                throw new IOException("원본 파일과 같은 위치입니다.");
            }
            transfer(a, tmp, target);
            saved = true;
            Library.Track t = Library.empty(a).add(target);
            a.runOnUiThread(
                () -> {
                  if (a.destroyed) return;
                  if (a.library.byDocument(t.uri) != null) {
                    a.toast("저장했습니다.");
                    return;
                  }
                  if (src != null) {
                    t.title = src.title;
                    t.artist = src.artist;
                    t.album = src.album;
                    t.genre = src.genre;
                    t.art = src.art;
                    if (full) t.lyrics = src.lyrics;
                  }
                  a.library.append(t);
                  a.library.save(
                      null,
                      ok -> {
                        if (ok && !a.destroyed) {
                          a.toast("저장하고 보관함에 추가했습니다.");
                          offer(Collections.singletonList(t));
                        }
                      });
                  a.render();
                });
            tmp.delete();
          } catch (Exception e) {
            if (saved) {
              tmp.delete();
              a.toast("파일은 저장했지만 보관함에 추가하지 못했습니다.");
            } else
              a.runOnUiThread(
                  () -> {
                    if (a.destroyed) return;
                    new SheetDialog.Builder(a)
                        .setTitle("저장 실패")
                        .setMessage("저장 위치에 불완전한 파일이 남을 수 있습니다. " + e.getMessage())
                        .setNegativeButton("닫기", null)
                        .setPositiveButton(
                            "다시 시도",
                            (d, w) -> {
                              if (src != null) a.media.range(src);
                            })
                        .show();
                    tmp.delete();
                  });
          }
        });
  }

  void offer(List<Library.Track> items) {
    ArrayList<Library.Track> pending = new ArrayList<>();
    for (Library.Track t : items) if (t.lyrics.trim().isEmpty() || t.art.isEmpty()) pending.add(t);
    if (pending.isEmpty()) return;
    boolean videoSource = false;
    for (Library.Track t : pending) if (t.video && t.art.isEmpty()) videoSource = true;
    String[] options =
        videoSource
            ? new String[] {"표지와 가사 검색", "가사만", "표지만 검색", "영상 장면을 표지로 · 오프라인"}
            : new String[] {"표지와 가사 검색", "가사만", "표지만 검색"};
    new SheetDialog.Builder(a)
        .setTitle("앨범아트 · 가사 자동 매칭")
        .setMessage(
            "빈 항목만 찾습니다. 검색 시 곡명과 가수 정보를 iTunes 및 기존 가사 검색 서비스에 전송합니다. 일치하는 표지가 없으면 영상 프레임을 사용합니다.")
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
            .setTitle("앨범아트 · 가사 자동 매칭")
            .setView(status)
            .setNegativeButton("취소", (d, w) -> stop.set(true))
            .create();
    dialog.setOnDismissListener(d -> stop.set(true));
    dialog.show();
    ArrayList<Library.Track> snapshots = new ArrayList<>();
    for (Library.Track t : items) snapshots.add(t.copy());
    a.batchIo.execute(
        () -> {
          int n = 0, covers = 0, lyrics = 0;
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
            String art = "", words = "";
            if (t.art.isEmpty())
              try {
                byte[] data = mode == 3 ? (t.video ? frame(a, t) : null) : cover(a, t);
                if (data != null) art = a.writeArt(t, data);
              } catch (Exception ignored) {
              }
            if (mode == 0 && !stop.get() && t.lyrics.trim().isEmpty())
              try {
                words = Lyrics.automatic(a, t);
              } catch (Exception ignored) {
              }
            String foundArt = art, foundLyrics = words;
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
                  if (live.lyrics.trim().isEmpty()
                      && foundLyrics != null
                      && !foundLyrics.trim().isEmpty()) {
                    live.lyrics = foundLyrics;
                    applied[1] = true;
                  }
                  if (!applied[0] && !applied[1]) {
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
              if (applied[1]) lyrics++;
              if (n < items.size()) Thread.sleep(1100);
            } catch (InterruptedException e) {
              return;
            }
          }
          String summary = "표지 " + covers + "개 · 가사 " + lyrics + "개 저장";
          a.runOnUiThread(
              () -> {
                if (!a.destroyed && !stop.get()) {
                  dialog.dismiss();
                  a.render();
                  a.toast(summary);
                }
              });
        });
  }
}
