package com.coolplayer.android;

import android.content.*;
import android.graphics.*;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import com.coolplayer.android.Library.Track;
import java.nio.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class VideoLab implements Runnable {
  final MainActivity a;
  final Studio s;
  ExoPlayer second, master;
  String primary;
  boolean audioWasDisabled;
  int delay;
  long duration;

  VideoLab(MainActivity a) {
    this.a = a;
    s = a.studio;
  }

  void stop() {
    a.handler.removeCallbacks(this);
    if (second != null) {
      second.release();
      second = null;
      if (master != null
          && PlaybackService.active() != null
          && PlaybackService.active().player == master)
        master.setTrackSelectionParameters(
            master
                .getTrackSelectionParameters()
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, audioWasDisabled)
                .build());
    }
    master = null;
  }

  void attach() {
    stop();
    Track t = a.current();
    PlaybackService p = PlaybackService.active();
    if (t == null
        || p == null
        || !t.video
        || a.vehicle
        || p.player == null
        || !a.media.video
        || !a.visibleScreen) return;
    Track alt = a.library.find(s.get("alt." + t.id));
    delay = delay(s.get("delay." + t.id));
    if (alt == null && delay == 0) return;
    if (alt == null) alt = t;
    primary = t.id;
    duration = alt.duration;
    master = p.player;
    audioWasDisabled =
        master.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO);
    try {
      second = new ExoPlayer.Builder(a.getApplicationContext()).build();
      second.setAudioAttributes(master.getAudioAttributes(), false);
      second.setTrackSelectionParameters(
          second
              .getTrackSelectionParameters()
              .buildUpon()
              .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
              .build());
      second.setVolume(master.getVolume());
      Track source = alt;
      second.addListener(
          new Player.Listener() {
            public void onTracksChanged(Tracks tracks) {
              if (second != null) select(second, source);
            }
          });
      second.setMediaItem(alt.media());
      second.prepare();
      master.setTrackSelectionParameters(
          master
              .getTrackSelectionParameters()
              .buildUpon()
              .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
              .build());
      run();
    } catch (RuntimeException e) {
      stop();
      a.toast("대체 음원을 열 수 없습니다");
    }
  }

  public void run() {
    if (second == null) return;
    if (a.vehicle
        || !a.visibleScreen
        || master.getCurrentMediaItem() == null
        || !primary.equals(master.getCurrentMediaItem().mediaId)
        || !a.media.video) {
      stop();
      return;
    }
    if (second.getPlayerError() != null) {
      stop();
      a.toast("대체 음원 재생 실패 · 원본으로 전환합니다");
      return;
    }
    if (second.getVolume() != master.getVolume()) second.setVolume(master.getVolume());
    long desired = master.getCurrentPosition() + delay;
    boolean play = master.isPlaying() && desired >= 0 && (duration <= 0 || desired < duration);
    if (!play) second.pause();
    else {
      if (Math.abs(second.getCurrentPosition() - desired) > 95) second.seekTo(desired);
      if (!second.getPlaybackParameters().equals(master.getPlaybackParameters()))
        second.setPlaybackParameters(master.getPlaybackParameters());
      if (!second.getPlayWhenReady()) second.play();
    }
    a.handler.postDelayed(this, 80);
  }

  static int delay(String value) {
    try {
      return Math.min(600000, Math.max(-600000, Integer.parseInt(value)));
    } catch (Exception e) {
      return 0;
    }
  }

  void show(Track t) {
    if (a.vehicle) {
      a.toast("차량 모드에서는 영상을 사용할 수 없습니다");
      return;
    }
    Track alt = a.library.find(s.get("alt." + t.id));
    Panel panel = new Panel(a, "영상 설정");
    panel.note(t.title);
    panel.choice("화면 크기", Studio.parts("맞춤|채우기|1.5배|2배"), delay(s.get("zoom." + t.id)), n -> frame(t, "zoom.", n));
    panel.choice("화면 회전", Studio.parts("기본|90°|180°|270°"), delay(s.get("rotate." + t.id)), n -> frame(t, "rotate.", n));
    panel.section("보기");
    LinearLayout look = a.pages.card();
    row(panel, look, "album", "장면 모아보기", "원하는 장면으로 바로 갑니다", () -> gallery(t));
    if (a.media.screen != null && a.current() == t)
      row(panel, look, "expand", "작은 화면으로 보기", "다른 앱을 쓰면서 봅니다", this::small);
    row(panel, look, "play", "다른 영상으로 바꾸기", "지금 위치에서 이어 봅니다", () -> pick(t, "다른 영상", true, next -> {
      long pos = a.current() == t && a.player != null ? a.player.getCurrentPosition() : 0;
      a.media.video = true;
      a.now = true;
      s.jump(next, pos);
      a.render();
    }));
    panel.view(look);
    panel.section("소리");
    LinearLayout sound = a.pages.card();
    row(panel, sound, "playlist", "영상에 든 소리 고르기", "언어나 해설이 여러 개인 영상에서 씁니다", () -> tracks(t));
    row(panel, sound, "music", "다른 음원으로 듣기", alt == null ? "음질이 더 좋은 곡을 영상에 맞춰 들려줍니다" : alt.title,
        () -> pick(t, "영상과 함께 들을 곡", false, next -> {
          s.put("alt." + t.id, next.id);
          s.put("delay." + t.id, "");
          changed(t);
          align(t, next);
        }));
    if (alt != null) {
      row(panel, sound, "search", "자동으로 맞추기", "앞부분 45초를 비교해 시작 시간을 맞춥니다", () -> align(t, alt));
      row(panel, sound, "clock", "소리 싱크 조절", shift(a, delay(s.get("delay." + t.id))), () -> timing(t));
      row(panel, sound, "export", "이 소리로 영상 저장", "MP4 파일을 새로 만듭니다", () -> Replacement.start(a, t));
      row(panel, sound, "history", "원래 소리로 되돌리기", "", () -> {
        s.put("alt." + t.id, "");
        s.put("delay." + t.id, "");
        changed(t);
      });
    }
    panel.view(sound);
    panel.show();
  }

  private void row(Panel panel, LinearLayout card, String icon, String title, String detail, Runnable run) {
    a.pages.row(card, icon, title, detail, a.accent, () -> { panel.dismiss(); run.run(); });
  }

  private void frame(Track t, String key, int n) {
    s.put(key + t.id, "" + n);
    if (a.media.screen != null && a.current() == t) a.media.fit(a.media.screen);
  }

  private void pick(Track t, String title, boolean videos, java.util.function.Consumer<Track> chosen) {
    List<Track> songs = new ArrayList<>(a.library.tracks);
    songs.removeIf(c -> c == t || c.missing || videos && !c.video);
    // The same song in another file is what is wanted most of the time.
    songs.sort(Comparator.comparingInt(c -> Studio.compact(c.title).equals(Studio.compact(t.title)) ? 0
        : Math.abs(c.duration - t.duration) < 5000 ? 1 : 2));
    s.menu(title, songs.stream().map(Studio::label).toArray(String[]::new), i -> chosen.accept(songs.get(i)));
  }

  private void small() {
    try {
      if (!a.enterPictureInPictureMode(new android.app.PictureInPictureParams.Builder().build()))
        a.toast("작은 화면을 사용할 수 없습니다");
    } catch (RuntimeException e) {
      a.toast("기기의 작은 화면 권한을 확인하세요");
    }
  }

  /** Compares how both begin and offers the shift that makes them start together. */
  private void align(Track t, Track alt) {
    a.toast("첫 45초를 비교합니다");
    a.io.execute(() -> {
      try {
        int ms = match(envelope(a, t), envelope(a, alt));
        a.organizer.ui(() -> {
          s.put("delay." + t.id, ms == 0 ? "" : "" + ms);
          if (a.current() == t && a.media.screen != null) attach();
          a.toast(String.format(a.tr("소리를 맞췄습니다 · %s"), shift(a, ms)));
        });
      } catch (Exception ex) {
        a.toast("두 소리가 많이 달라 자동으로 맞추지 못했습니다. 소리 싱크 조절에서 맞춰 주세요");
      }
    });
  }

  /** Moves the sound against the picture while the video goes on playing. */
  void timing(Track t) {
    Panel panel = new Panel(a, "소리 싱크 조절");
    panel.note("입 모양보다 소리가 늦으면 빠르게, 먼저 나오면 늦게 옮기세요. 영상을 재생하면서 맞추면 바로 들립니다.");
    TextView now = a.text("", 22, a.accent);
    now.setTypeface(null, Typeface.BOLD);
    now.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
    Runnable words = () -> now.setText(shift(a, delay(s.get("delay." + t.id))));
    java.util.function.IntConsumer set = ms -> {
      s.put("delay." + t.id, ms == 0 ? "" : "" + delay("" + ms));
      if (a.current() == t && a.media.screen != null) attach();
      words.run();
    };
    words.run();
    panel.view(now).space(8);
    int[] steps = {-500, -50, 50, 500};
    String[] names = {"0.5초 늦게", "0.05초 늦게", "0.05초 빠르게", "0.5초 빠르게"};
    Panel.Flow keys = new Panel.Flow(a);
    for (int i = 0; i < steps.length; i++) {
      int step = steps[i];
      keys.addView(a.button(names[i], () -> set.accept(delay(s.get("delay." + t.id)) + step)));
    }
    panel.view(keys);
    panel.action("history", "원래 위치로", () -> set.accept(0));
    panel.action("edit", "직접 입력", () -> a.prompt("앞당길 시간 (1000 = 1초, 늦추려면 −)", "" + delay(s.get("delay." + t.id)), v -> {
      if (!v.matches("-?\\d{1,6}") || delay(v) != Integer.parseInt(v)) a.toast("−600000부터 600000 사이로 입력하세요");
      else set.accept(Integer.parseInt(v));
    }));
    panel.show();
  }

  static String shift(MainActivity a, int ms) {
    if (ms == 0) return a.tr("그대로");
    String seconds = java.math.BigDecimal.valueOf(Math.abs(ms), 3).stripTrailingZeros().toPlainString();
    return String.format(a.tr(ms > 0 ? "%s초 빠르게" : "%s초 늦게"), seconds);
  }

  void changed(Track t) {
    if (a.current() == t && a.media.screen != null) attach();
    a.toast("이 영상에 저장했습니다");
  }

  private static String language(MediaFormat f) {
    String code = f.containsKey(MediaFormat.KEY_LANGUAGE) ? f.getString(MediaFormat.KEY_LANGUAGE) : "";
    return code == null || code.isEmpty() || code.equals("und") ? "" : " · " + Locale.forLanguageTag(code).getDisplayLanguage();
  }

  void tracks(Track t) {
    a.io.execute(
        () -> {
          MediaExtractor x = new MediaExtractor();
          try {
            x.setDataSource(a, Uri.parse(t.uri), null);
            List<String> names = new ArrayList<>();
            for (int j = 0; j < x.getTrackCount(); j++) {
              MediaFormat f = x.getTrackFormat(j);
              String mime = f.getString(MediaFormat.KEY_MIME);
              if (mime != null && mime.startsWith("audio/"))
                names.add(String.format(a.tr("소리 %d"), names.size() + 1) + language(f));
            }
            a.organizer.ui(() -> {
              Panel panel = new Panel(a, "영상에 든 소리 고르기");
              if (names.size() < 2) panel.note("이 영상에는 소리가 하나만 들어 있습니다.");
              panel.choice("", names.toArray(new String[0]), Math.min(names.size() - 1, delay(s.get("audio." + t.id))), n -> {
                s.put("audio." + t.id, "" + n);
                apply(t);
              });
              panel.space(10);
              panel.action("export", "고른 소리를 파일로 저장", () -> { panel.dismiss(); a.media.range(t); });
              panel.show();
            });
          } catch (Exception ex) {
            a.toast("트랙을 읽을 수 없습니다");
          } finally {
            x.release();
          }
        });
  }

  void apply(Track t) {
    PlaybackService p = PlaybackService.active();
    if (p == null || p.player == null || t == null || a.current() != t) return;
    select(p.player, t);
  }

  void select(ExoPlayer selected, Track t) {
    int n = delay(s.get("audio." + t.id));
    if (!s.get("audio." + t.id).isEmpty())
      for (Tracks.Group group : selected.getCurrentTracks().getGroups())
        if (group.getType() == C.TRACK_TYPE_AUDIO)
          for (int k = 0; k < group.length; k++)
            if (n-- == 0) {
              TrackSelectionOverride o = new TrackSelectionOverride(group.getMediaTrackGroup(), k);
              if (!o.equals(
                  selected.getTrackSelectionParameters().overrides.get(group.getMediaTrackGroup())))
                selected.setTrackSelectionParameters(
                    selected
                        .getTrackSelectionParameters()
                        .buildUpon()
                        .setOverrideForType(o)
                        .build());
              return;
            }
  }

  void gallery(Track t) {
    LinearLayout list = a.column();
    SheetDialog d =
        new SheetDialog.Builder(a)
            .setTitle("프레임을 눌러 표지로 저장")
            .setView(list)
            .setNegativeButton("닫기", null)
            .show();
    AtomicBoolean stop = new AtomicBoolean();
    d.setOnDismissListener(x -> stop.set(true));
    a.io.execute(
        () -> {
          MediaMetadataRetriever r = new MediaMetadataRetriever();
          try {
            r.setDataSource(a, Uri.parse(t.uri));
            for (int i = 0; i < 9 && !stop.get(); i++) {
              long at = t.duration * (2 * i + 1) / 18;
              Bitmap frame =
                  r.getScaledFrameAtTime(
                      (t.startMs + at) * 1000,
                      MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                      640,
                      480);
              if (frame == null) continue;
              a.organizer.ui(
                  () -> {
                    if (stop.get()) return;
                    ImageView image = new ImageView(a);
                    image.setImageBitmap(frame);
                    image.setAdjustViewBounds(true);
                    list.addView(image);
                    list.addView(a.text(Chapters.time(at), 13, a.ink));
                    image.setOnClickListener(
                        v -> {
                          d.dismiss();
                          a.io.execute(
                              () -> {
                                try {
                                  java.io.ByteArrayOutputStream out =
                                      new java.io.ByteArrayOutputStream();
                                  frame.compress(Bitmap.CompressFormat.JPEG, 95, out);
                                  a.storeArtwork(t, out.toByteArray());
                                } catch (Exception ex) {
                                  a.toast("표지를 저장할 수 없습니다");
                                }
                              });
                        });
                  });
            }
          } catch (Exception e) {
            a.toast("프레임을 읽을 수 없습니다");
          } finally {
            try {
              r.release();
            } catch (Exception ignored) {
            }
          }
        });
  }

  static class Envelope implements AudioExport.Sink {
    double[] data = new double[2300];
    int block, samples, n;
    double power;

    public void open(int rate, int channels) {
      block = rate / 50 * channels;
    }

    public void samples(ByteBuffer pcm) {
      while (pcm.hasRemaining()) {
        double v = pcm.getShort() / 32768.;
        power += v * v;
        if (++samples >= block) {
          if (n < data.length) data[n++] = Math.log(1 + power * 1000 / block);
          samples = 0;
          power = 0;
        }
      }
    }

    public void finish() {}
  }

  static double[] envelope(Context c, Track t) throws Exception {
    Envelope e = new Envelope();
    AudioExport.decode(
        c,
        Uri.parse(t.uri),
        t.startMs,
        t.startMs + Math.min(t.duration, 45000),
        e,
        new AtomicBoolean(),
        v -> {});
    return Arrays.copyOf(e.data, e.n);
  }

  static int match(double[] x, double[] y) {
    double best = .58;
    int at = Integer.MIN_VALUE;
    for (int lag = -750; lag <= 750; lag++) {
      int start = Math.max(1, 1 - lag), end = Math.min(x.length, y.length - lag);
      if (end - start < Math.max(200, Math.min(x.length, y.length) / 2)) continue;
      double aa = 0, bb = 0, ab = 0;
      for (int i = start; i < end; i++) {
        double a = x[i] - x[i - 1], b = y[i + lag] - y[i + lag - 1];
        aa += a * a;
        bb += b * b;
        ab += a * b;
      }
      double score = ab / Math.sqrt(aa * bb);
      if (score > best) {
        best = score;
        at = lag;
      }
    }
    if (at == Integer.MIN_VALUE) throw new IllegalArgumentException();
    return at * 20;
  }
}
