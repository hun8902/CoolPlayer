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
    view.setContentDescription(a.tr("동영상 · 눌러서 음악 모드로 전환"));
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
    names.add("긴 음원을 곡별로 나누기");
    names.add("음원 파일로 저장");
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
                  Concert.show(a.studio, t);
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

  /** The timetable typed as text. The names are looked over once more before anything is saved. */
  void split(Library.Track src, String text) {
    split(src, text, Collections.emptyList());
  }

  /** @param before the songs being changed, when this recording was split earlier. */
  void split(Library.Track src, String text, List<Library.Track> before) {
    Panel p = new Panel(a, before.isEmpty() ? "긴 음원을 곡별로 나누기" : "나눈 곡의 이름과 시간 고치기");
    p.note("한 줄에 시작 시간과 곡 이름을 입력해 주세요. 다음 곡이 시작하는 곳에서 앞 곡이 끝납니다. 원본 파일은 바뀌지 않습니다.");
    Panel.Field field = p.text("시간표", text).lines(8);
    field.input.setHint(a.tr("00:00 가수 - 첫 곡\n04:12 가수 - 두 번째 곡\n1:03:05 앙코르"));
    field.input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
    field.input.setMaxLines(14);
    field.rule(v -> {
      try {
        Chapters.parse(src, v);
        return null;
      } catch (IllegalArgumentException e) {
        return Chapters.words(a, e);
      }
    });
    p.show("다음", () -> {
      Concert.names(a.studio, src, Chapters.parse(src, field.text()), "", before);
      return null;
    });
  }

  void commit(Library.Track src, ArrayList<Library.Track> parts) {
    commit(src, parts, Collections.emptyList(), Collections.emptyList());
  }

  /** Of the songs that share some of the sound, the one that began closest to where this one begins. */
  private static Library.Track nearest(List<Library.Track> from, Library.Track part) {
    Library.Track best = null;
    long least = Long.MAX_VALUE;
    for (Library.Track t : from) {
      long apart = Math.abs(t.startMs - part.startMs);
      if (Math.min(t.endMs, part.endMs) > Math.max(t.startMs, part.startMs) && apart < least) {
        least = apart;
        best = t;
      }
    }
    return best;
  }

  /**
   * @param search the parts to look up lyrics for once they are saved.
   * @param before songs from an earlier split. They keep their lyrics, stars and playlists and only
   *     get new times; the ones that are no longer needed leave the library.
   */
  void commit(Library.Track src, ArrayList<Library.Track> parts, List<Library.Track> search, List<Library.Track> before) {
    if (a.library.find(src.id) == null || LibraryStore.get(a).failure != null) return;
    HashMap<String, Library.Track> known = new HashMap<>();
    for (Library.Track t : a.library.tracks) if (t.clip()) known.put(t.mediaKey(), t);
    List<Library.Track> left = new ArrayList<>(), original = new ArrayList<>();
    ArrayList<String> old = new ArrayList<>();
    for (Library.Track t : before)
      if (a.library.find(t.id) == t) {
        left.add(t);
        original.add(t.copy());
        old.add(t.id);
      }
    for (Library.Track t : parts) left.remove(known.get(t.mediaKey()));
    ArrayList<String> ids = new ArrayList<>();
    ArrayList<Library.Track> saved = new ArrayList<>();
    Set<String> moved = new HashSet<>(), dropped = new HashSet<>();
    SharedPreferences settings = a.getSharedPreferences("settings", 0);
    SharedPreferences.Editor offsets = settings.edit(), back = settings.edit(), positions = a.getSharedPreferences("positions", 0).edit();
    for (Library.Track t : parts) {
      Library.Track item = known.get(t.mediaKey()), near = item == null ? nearest(left, t) : null;
      if (near != null) {
        left.remove(near);
        item = near.copy();
        item.startMs = t.startMs;
        item.endMs = t.endMs;
        item.duration = t.duration;
        if (near.startMs != t.startMs && !near.lyrics.isEmpty()) {
          String key = "offset:" + near.id;
          long at = settings.getLong(key, 0);
          offsets.putLong(key, at + near.startMs - t.startMs);
          back.putLong(key, at);
        }
        positions.remove(near.id);
        moved.add(near.id);
        a.library.replace(item);
      }
      if (item == null) {
        item = t;
        a.library.append(item);
      } else {
        item.title = t.title;
        item.artist = t.artist;
        item.album = t.album;
        item.number = t.number;
        if (item.art.isEmpty()) item.art = t.art;
        item.invalidate();
      }
      ids.add(item.id);
      if (search.contains(t)) saved.add(item);
    }
    offsets.apply();
    positions.apply();
    String name = null;
    if (!old.isEmpty())
      for (Map.Entry<String, ArrayList<String>> e : a.library.playlists.entrySet())
        if (e.getValue().equals(old)) name = e.getKey();
    for (Library.Track t : left) dropped.add(t.id);
    if (!dropped.isEmpty()) {
      a.library.tracks.removeIf(t -> dropped.contains(t.id));
      for (ArrayList<String> list : a.library.playlists.values()) list.removeAll(dropped);
      a.library.reindex();
      PlaybackService.removeDeleted(dropped);
    }
    if (name == null) {
      name = src.title;
      int n = 2;
      while (a.library.playlists.containsKey(name) && !a.library.playlists.get(name).equals(ids))
        name = src.title + " (" + (n++) + ")";
    }
    a.library.playlists.put(name, ids);
    a.playlistFilter = name;
    a.albumFilter = a.query = "";
    a.tab = "목록";
    a.now = false;
    a.library.save(
        null,
        ok -> {
          if (!ok || a.destroyed) return;
          FolderSync.reload(a.getApplicationContext(), moved);
          if (dropped.isEmpty()) a.toast(TagEditor.say(a, "%1$d곡으로 나눠 재생목록에 담았습니다.", ids.size()));
          else a.undo.show(TagEditor.say(a, "%1$d곡으로 바꾸고, 합친 %2$d곡은 보관함에서 뺐습니다.", ids.size(), dropped.size()), () -> {
            back.apply();
            Set<String> changed = new HashSet<>();
            for (Library.Track t : original)
              if (a.library.find(t.id) != null) {
                a.library.replace(t);
                changed.add(t.id);
              }
            LibraryStore.get(a).undo(a); // Brings the removed songs and the lists back, and saves.
            FolderSync.reload(a.getApplicationContext(), changed);
          });
          if (saved.isEmpty()) return;
          LyricJob.enqueue(a, saved, LyricJob.FILL);
          a.lyricTools.progress();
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

  /** The format and quality of a new file. The last choice is offered again. */
  final class Format {
    final AudioExport.Mode[] modes = {AudioExport.Mode.MP3, AudioExport.Mode.AAC, AudioExport.Mode.FLAC,
        AudioExport.Mode.WAV, AudioExport.Mode.ORIGINAL};
    final Map<AudioExport.Mode, View> qualities = new EnumMap<>(AudioExport.Mode.class);
    final Map<AudioExport.Mode, Integer> rates = new EnumMap<>(AudioExport.Mode.class);
    final TextView about;
    final java.util.function.LongSupplier length;
    AudioExport.Mode mode = AudioExport.Mode.MP3;

    Format(Panel p, java.util.function.LongSupplier length) {
      this.length = length;
      SharedPreferences last = a.getSharedPreferences("settings", 0);
      int selected = 0;
      for (int i = 0; i < modes.length; i++)
        if (modes[i].name().equals(last.getString("export.mode", ""))) selected = i;
      mode = modes[selected];
      p.choice("파일 형식", new String[] {"MP3", "M4A (AAC)", "FLAC", "WAV", "원본 그대로"}, selected, i -> {
        mode = modes[i];
        draw();
      });
      for (AudioExport.Mode m : new AudioExport.Mode[] {AudioExport.Mode.MP3, AudioExport.Mode.AAC}) {
        int[] choices = AudioExport.rates(m);
        int saved = last.getInt("export.kbps." + m, AudioExport.DEFAULT_KBPS), at = -1;
        String[] names = new String[choices.length];
        for (int i = 0; i < choices.length; i++) {
          names[i] = choices[i] + " kbps";
          if (choices[i] == saved || choices[i] == AudioExport.DEFAULT_KBPS && at < 0) at = i;
        }
        rates.put(m, choices[at]);
        Panel inner = new Panel(a, "");
        inner.section("음질 · 숫자가 클수록 좋고 파일이 커집니다");
        inner.choice("", names, at, i -> {
          rates.put(m, choices[i]);
          draw();
        });
        inner.box.setPadding(0, a.dp(18), 0, 0);
        qualities.put(m, inner.box);
        p.view(inner.box);
      }
      p.note("");
      about = (TextView) p.box.getChildAt(p.box.getChildCount() - 1);
      about.setPadding(a.dp(4), a.dp(12), a.dp(4), a.dp(4));
      draw();
    }

    int kbps() { return rates.getOrDefault(mode, 0); }

    void draw() {
      for (Map.Entry<AudioExport.Mode, View> e : qualities.entrySet())
        e.getValue().setVisibility(e.getKey() == mode ? View.VISIBLE : View.GONE);
      String words;
      switch (mode) {
        case MP3: words = "거의 모든 기기에서 재생됩니다."; break;
        case AAC: words = "MP3와 비슷한 크기에서 소리가 조금 더 좋습니다."; break;
        case FLAC: words = "음질이 떨어지지 않습니다. 파일이 큽니다."; break;
        case WAV: words = "압축하지 않아 파일이 가장 큽니다. 표지와 곡 정보를 보여 주지 않는 앱이 많습니다."; break;
        default: words = "변환하지 않고 그대로 복사합니다. 시작과 끝이 조금 달라질 수 있습니다.";
      }
      long size = kbps() * Math.max(0, length.getAsLong()) / 8;
      about.setText(a.tr(words) + (size == 0 ? "" : "\n" + TagEditor.say(a, "예상 크기 약 %1$s",
          android.text.format.Formatter.formatShortFileSize(a, size))));
    }

    void remember() {
      SharedPreferences.Editor e = a.getSharedPreferences("settings", 0).edit().putString("export.mode", mode.name());
      if (kbps() > 0) e.putInt("export.kbps." + mode, kbps());
      e.apply();
    }
  }

  /** Whether another export is still waiting. It is shown instead of starting a second one. */
  private boolean occupied() {
    if (TagEditor.busy.get()) {
      a.toast("다른 파일을 저장하고 있습니다. 끝난 뒤 다시 시도해 주세요.");
      return true;
    }
    if (!ExportService.busy && !ExportService.state(a).contains("source")) return false;
    exportStatus();
    return true;
  }

  /** One file per song, in a folder the user picks. */
  void export(List<Library.Track> tracks) {
    ArrayList<String> ids = new ArrayList<>();
    long[] length = {0};
    Library.Track only = null;
    for (Library.Track t : tracks) {
      if (t == null || t.missing || t.duration <= 0) continue;
      ids.add(t.id);
      length[0] += t.duration;
      only = t;
    }
    if (ids.isEmpty()) {
      a.toast("파일로 저장할 수 있는 곡이 없습니다.");
      return;
    }
    if (tracks.size() == 1) {
      range(only);
      return;
    }
    if (occupied()) return;
    Panel p = new Panel(a, TagEditor.say(a, "%1$d곡을 파일로 저장", ids.size()));
    p.note("선택한 폴더에 곡마다 파일을 하나씩 만듭니다. 제목, 가수, 앨범, 표지, 가사도 함께 들어갑니다. 원본 파일은 바뀌지 않습니다.");
    if (ids.size() < tracks.size())
      p.note(TagEditor.say(a, "파일을 찾을 수 없는 %1$d곡은 빼고 저장합니다.", tracks.size() - ids.size()));
    Format format = new Format(p, () -> length[0]);
    p.show("저장할 폴더 선택", () -> {
      format.remember();
      a.getSharedPreferences("export_draft", 0).edit().putString("ids", new JSONArray(ids).toString())
          .putString("mode", format.mode.name()).putInt("kbps", format.kbps()).apply();
      try {
        a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 304);
        return null;
      } catch (ActivityNotFoundException e) {
        return "폴더를 고를 수 있는 앱이 없습니다.";
      }
    });
  }

  private String checkTime(Library.Track t, String text) {
    try {
      return Chapters.millis(text) > t.duration ? "곡 길이보다 긴 시간입니다." : null;
    } catch (IllegalArgumentException e) {
      return Chapters.words(a, e);
    }
  }

  void range(Library.Track t) {
    if (occupied()) return;
    Panel p = new Panel(a, "음원 파일로 저장");
    p.note("새 파일을 만듭니다. 원본 파일은 바뀌지 않습니다. 일부만 저장하려면 시작과 끝을 바꿔 주세요.");
    Panel.Field start = p.text("시작", Chapters.time(0)).rule(v -> checkTime(t, v));
    Panel.Field end = p.text("끝", Chapters.time(t.duration)).rule(v -> checkTime(t, v));
    if (a.current() == t && a.player != null) {
      p.space(8);
      p.action("clock", "지금 듣는 위치를 시작으로", () -> start.input.setText(Chapters.time(a.player.getCurrentPosition())));
      p.action("clock", "지금 듣는 위치를 끝으로", () -> end.input.setText(Chapters.time(a.player.getCurrentPosition())));
    }
    Format format = new Format(p, () -> {
      try {
        return Chapters.millis(end.text()) - Chapters.millis(start.text());
      } catch (IllegalArgumentException e) {
        return 0;
      }
    });
    android.text.TextWatcher watcher = new android.text.TextWatcher() {
      public void beforeTextChanged(CharSequence s, int from, int count, int after) {}
      public void onTextChanged(CharSequence s, int from, int before, int count) {}
      public void afterTextChanged(android.text.Editable s) { format.draw(); }
    };
    start.input.addTextChangedListener(watcher);
    end.input.addTextChangedListener(watcher);
    p.show("파일 만들기", () -> {
      long from = Chapters.millis(start.text()), to = Chapters.millis(end.text());
      if (to - from < 250) return "끝은 시작보다 0.25초 이상 뒤여야 합니다.";
      format.remember();
      extract(t, from, to, format.mode, format.kbps());
      return null;
    });
  }

  void extract(Library.Track source, long from, long to, AudioExport.Mode mode, int kbps) {
    if (occupied()) return;
    ExportService.state(a).edit()
        .clear()
        .putString("source", source.id)
        .putString("uri", source.uri)
        .putString("title", source.title)
        .putString("name", AudioExport.fileName(source))
        .putLong("from", source.startMs + from)
        .putLong("to", source.startMs + to)
        .putBoolean("full", from == 0 && to == source.duration)
        .putInt("audio", Math.max(0, VideoLab.delay(a.studio.get("audio." + source.id))))
        .putString("mode", mode.name())
        .putInt("kbps", kbps)
        .apply();
    ExportService.start(a, null);
    watch(true);
  }

  boolean watching;

  void watch(boolean autoSave) {
    if (watching) return;
    watching = true;
    LinearLayout box = a.column();
    TextView label = a.text("준비하고 있습니다", 15, a.ink);
    label.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(10));
    ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    bar.setIndeterminate(true);
    box.addView(label);
    box.addView(bar, new LinearLayout.LayoutParams(-1, a.dp(24)));
    box.addView(a.text("창을 닫아도 계속 진행합니다.", 13, a.muted));
    SheetDialog.Builder b =
        new SheetDialog.Builder(a)
            .setTitle(autoSave ? "음원 파일 만드는 중" : "음원 파일 저장 중")
            .setView(box);
    if (autoSave) b.setNeutralButton("멈추기", (d, w) -> ExportService.stop.set(true));
    SheetDialog dialog = b.show();
    dialog.setOnDismissListener(d -> watching = false);
    a.handler.postDelayed(
        new Runnable() {
          public void run() {
            if (a.destroyed || !dialog.isShowing()) return;
            if (ExportService.busy) {
              if (autoSave) {
                bar.setIndeterminate(ExportService.progress == 0);
                bar.setProgress(ExportService.progress);
                label.setText(ExportService.now + (ExportService.now.isEmpty() ? "" : "\n") + ExportService.progress + "%");
              }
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

  private void batchResult(SharedPreferences p) {
    int saved = p.getInt("batchDone", 0), plain = p.getInt("untagged", 0);
    JSONArray failed;
    try {
      failed = new JSONArray(p.getString("failed", "[]"));
    } catch (JSONException e) {
      failed = new JSONArray();
    }
    p.edit().clear().apply();
    String done = TagEditor.say(a, "%1$d곡을 파일로 저장했습니다.", saved);
    if (failed.length() == 0 && plain == 0) {
      a.toast(done);
      return;
    }
    StringBuilder b = new StringBuilder(done);
    if (plain > 0) b.append("\n").append(TagEditor.say(a, "%1$d곡에는 곡 정보와 표지를 넣지 못했습니다.", plain));
    if (failed.length() > 0) {
      b.append("\n\n").append(TagEditor.say(a, "%1$d곡은 저장하지 못했습니다. 재생되는 파일인지 확인해 주세요.", failed.length()));
      for (int i = 0; i < Math.min(8, failed.length()); i++) b.append("\n· ").append(failed.optString(i));
      if (failed.length() > 8) b.append("\n").append(TagEditor.say(a, "외 %1$d곡", failed.length() - 8));
    }
    new SheetDialog.Builder(a).setTitle(failed.length() == 0 ? "저장했습니다" : "일부만 저장했습니다")
        .setMessage(b.toString()).setNegativeButton("닫기", null).show();
  }

  void exportStatus() {
    SharedPreferences p = ExportService.state(a);
    if (ExportService.busy) {
      watch(!p.contains("file"));
      return;
    }
    if (p.contains("batchDone")) {
      batchResult(p);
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
      a.toast("진행 중인 작업이 없습니다.");
      return;
    }
    File f = ExportService.staged(a);
    boolean ready = f != null && f.isFile(), batch = p.contains("batch");
    StringBuilder words = new StringBuilder(p.getString("title", ""));
    if (batch) words.append("\n").append(TagEditor.say(a, "%1$d곡까지 마쳤습니다. 나머지 곡부터 이어서 만듭니다.", p.getInt("index", 0)));
    if (ready) words.append("\n").append(a.tr("파일은 다 만들었습니다. 저장할 위치만 고르면 됩니다."));
    if (!p.getString("error", "").isEmpty()) words.append("\n\n").append(a.tr(p.getString("error", "")));
    new SheetDialog.Builder(a)
        .setTitle(ready ? "저장할 위치 선택" : "파일을 다 만들지 못했습니다")
        .setMessage(words.toString())
        .setNegativeButton("닫기", null)
        .setNeutralButton(
            "이 작업 삭제",
            (d, w) -> {
              if (!ExportService.busy) {
                if (f != null) f.delete();
                p.edit().clear().apply();
              }
            })
        .setPositiveButton(
            ready ? "저장할 위치 선택" : batch ? "이어서 만들기" : "다시 만들기",
            (d, w) -> {
              if (ready) chooseTarget();
              else {
                p.edit().remove("file").remove("error").apply();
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
    SharedPreferences p = ExportService.state(a);
    String name = p.getString("name", "");
    if (name.isEmpty()) name = AudioExport.safeName(p.getString("title", "Audio"));
    try {
      a.startActivityForResult(
          new Intent(Intent.ACTION_CREATE_DOCUMENT)
              .addCategory(Intent.CATEGORY_OPENABLE)
              .setType(AudioExport.mime(ext))
              .putExtra(Intent.EXTRA_TITLE, name + "." + ext)
              .addFlags(
                  Intent.FLAG_GRANT_READ_URI_PERMISSION
                      | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                      | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),
          SAVE);
    } catch (ActivityNotFoundException e) {
      a.toast("파일을 저장할 수 있는 앱이 없습니다.");
    }
  }

  static void transfer(Context c, File tmp, Uri target) throws Exception {
    try (InputStream in = new FileInputStream(tmp);
        OutputStream out = c.getContentResolver().openOutputStream(target, "wt")) {
      if (out == null) throw new IOException("저장할 위치를 열 수 없습니다. 다른 위치를 골라 주세요.");
      byte[] buf = new byte[65536];
      int n;
      while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
    }
  }

  void result(Uri target) {
    if (target == null) {
      a.toast("만든 파일은 보관하고 있습니다. 설정의 ‘음원 추출 내역’에서 다시 저장할 수 있습니다.");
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
          String summary = String.format(a.tr("표지 %d개 저장"), covers);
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
