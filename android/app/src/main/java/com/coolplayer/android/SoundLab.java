package com.coolplayer.android;

import android.content.*;
import android.widget.*;
import androidx.media3.common.PlaybackParameters;
import com.coolplayer.android.Library.Track;
import java.util.*;

final class SoundLab {
  static final int[] HZ = {
    20, 25, 31, 40, 50, 63, 80, 100, 125, 160, 200, 250, 315, 400, 500, 630, 800, 1000, 1250, 1600,
    2000, 2500, 3150, 4000, 5000, 6300, 8000, 10000, 12500, 16000, 20000
  };

  static int[] parse(String value) {
    int[] v = new int[66];
    v[1] = 100;
    String[] parts = value.split(",");
    if (parts.length == v.length)
      try {
        for (int i = 0; i < v.length; i++)
          v[i] =
              ToneProcessor.Profile.bound(
                  parts[i].trim(),
                  i == 0 ? 0 : i == 1 ? 0 : i >= 4 ? -12 : 0,
                  i == 0 ? 5 : i == 1 ? 200 : i == 2 ? 100 : i == 3 ? 60 : 12);
      } catch (NumberFormatException e) {
        return parse("");
      }
    return v;
  }

  static String encode(int[] v) {
    StringJoiner j = new StringJoiner(",");
    for (int n : v) j.add("" + n);
    return j.toString();
  }

  static String profile(SharedPreferences p, Track t) {
    String key = "studio.sound.";
    String base = p.getString(key + "base", "");
    if (t != null)
      base = p.getString(key + "track" + t.id, p.getString(key + "genre" + t.genre, base));
    return p.getString(key + "off", "").equals("1") ? "" : base;
  }

  static final class Chain {
    final Signal.Filter[][] bands = new Signal.Filter[2][31];
    final int mode;
    final double width, compression, feed, release;
    final boolean active;
    double level = 1, lowL, lowR;

    Chain(String config, int rate) {
      int[] v = parse(config);
      mode = v[0];
      width = v[1] / 100.;
      compression = v[2] / 100.;
      feed = v[3] / 100.;
      release = 1 - Math.exp(-1. / (rate * .16));
      boolean eq = false;
      for (int c = 0; c < 2; c++)
        for (int k = 0; k < 31; k++) {
          int gain = v[4 + 31 * c + k];
          if (gain != 0) {
            eq = true;
            bands[c][k] = ToneProcessor.band(rate, HZ[k], 4.3, gain, false);
          }
        }
      active = eq || mode != 0 || width != 1 || compression != 0 || feed != 0;
    }

    void apply(double[] frame) {
      double l = frame[0], r = frame.length == 1 ? l : frame[1];
      for (Signal.Filter f : bands[0]) if (f != null) l = f.tick(l);
      for (Signal.Filter f : bands[1]) if (f != null) r = f.tick(r);
      lowL += .09 * (l - lowL);
      lowR += .09 * (r - lowR);
      double mid = (l + r) * .5, side = (l - r) * .5 * width;
      l = (mid + side + feed * lowR) / (1 + feed);
      r = (mid - side + feed * lowL) / (1 + feed);
      switch (mode) {
        case 1:
          l = r = (l + r) * .5;
          break;
        case 2:
          double tmp = l;
          l = r;
          r = tmp;
          break;
        case 3:
          r = l;
          break;
        case 4:
          l = r;
          break;
        case 5:
          r = -r;
          break;
      }
      if (compression > 0) {
        double peak = Math.max(Math.abs(l), Math.abs(r));
        double target = peak < 5800 ? 1 : Math.pow(5800 / peak, .8 * compression);
        level = Math.min(target, level + (1 - level) * release);
        l *= level;
        r *= level;
      }
      frame[0] = l;
      if (frame.length > 1) frame[1] = r;
    }
  }

  static final class Meter {
    volatile double l, r, phase, lufs;
    volatile int rate;
    int n;
    double ll, rr, lr, k;
    Signal.Filter[] f;

    void tick(double x, double y, int sr) {
      if (rate != sr) {
        rate = sr;
        f =
            new Signal.Filter[] {
              Signal.Filter.k(sr, true),
              Signal.Filter.k(sr, false),
              Signal.Filter.k(sr, true),
              Signal.Filter.k(sr, false)
            };
        n = 0;
        ll = rr = lr = k = 0;
      }
      x /= 32768;
      y /= 32768;
      ll += x * x;
      rr += y * y;
      lr += x * y;
      double a = f[1].tick(f[0].tick(x)), b = f[3].tick(f[2].tick(y));
      k += a * a + b * b;
      if (++n >= sr * .4) {
        l = 10 * Math.log10(Math.max(1e-10, ll / n));
        r = 10 * Math.log10(Math.max(1e-10, rr / n));
        phase = lr / Math.sqrt(Math.max(1e-12, ll * rr));
        lufs = -.691 + 10 * Math.log10(Math.max(1e-10, k / n));
        n = 0;
        ll = rr = lr = k = 0;
      }
    }
  }

  final Studio s;
  final MainActivity a;

  SoundLab(Studio s) {
    this.s = s;
    a = s.a;
  }

  void show() {
    Track t = a.current();
    s.menu(
        "음향 효과",
        Studio.parts(
            "재생 속도와 음높이|채널 설정|이퀄라이저|실시간 음량 분석|이 곡에 적용|이 장르에 적용|곡"
                + " · 장르 설정 해제|"
                + (s.on("sound.off") ? "효과 다시 켜기" : "추가 효과 끄기")
                + "|추가 음향 초기화|크로스페이드"),
        i -> {
          int[] v = parse(s.get("sound.base"));
          if (i == 0) {
            if (a.player == null) { a.toast("재생 서비스를 준비하고 있습니다"); return; }
            PlaybackParameters p = a.player.getPlaybackParameters();
            s.form(
                "재생 조절",
                Studio.parts("속도 0.5~2.0|음높이 반음 단위 -12~12"),
                new String[] {p.speed + "", "" + Math.round(12 * Math.log(p.pitch) / Math.log(2))},
                vals -> {
                  try {
                    float speed = Float.parseFloat(vals[0]);
                    int pitch = Integer.parseInt(vals[1]);
                    if (!(speed >= .5 && speed <= 2) || Math.abs((long) pitch) > 12)
                      throw new IllegalArgumentException();
                    return true;
                  } catch (IllegalArgumentException ex) {
                    a.toast("속도는 0.5~2배, 음높이는 -12~12 사이로 입력하세요.");
                    return false;
                  }
                },
                vals -> {
                  if (a.player == null) { a.toast("재생 서비스를 준비하고 있습니다"); return; }
                  a.player.setPlaybackParameters(new PlaybackParameters(
                      Float.parseFloat(vals[0]), (float) Math.pow(2, Integer.parseInt(vals[1]) / 12.)));
                  a.toast("재생 설정을 적용했습니다");
                });
          }
          if (i == 1)
            s.menu(
                "채널",
                Studio.parts("스테레오|모노|좌우 교환|왼쪽만|오른쪽만|오른쪽 위상 반전"),
                m -> {
                  v[0] = m;
                  s.form(
                      "공간감 · 다이내믹",
                      Studio.parts("스테레오 폭 0~200%|야간 압축 0~100%|헤드폰 크로스피드 0~60%"),
                      new String[] {"" + v[1], "" + v[2], "" + v[3]},
                      vals -> {
                        try {
                          for (int j = 1; j <= 3; j++) v[j] = Integer.parseInt(vals[j - 1]);
                          if (!Arrays.equals(v, parse(encode(v))))
                            throw new IllegalArgumentException();
                          save(v);
                        } catch (IllegalArgumentException e) {
                          a.toast("각 항목에 표시된 범위 안에서 숫자를 입력하세요.");
                        }
                      });
                });
          if (i == 2) a.audioPanel.equalizer();
          if (i == 3) meter();
          if (i >= 4 && i <= 6) {
            if (t == null) {
              a.toast("먼저 곡을 재생하세요");
              return;
            }
            if (i == 5 && t.genre.isEmpty()) {
              a.toast("장르가 없습니다");
              return;
            }
            if (i == 4 || i == 6) s.put("sound.track" + t.id, i == 6 ? "" : encode(v));
            if ((i == 5 || i == 6) && !t.genre.isEmpty())
              s.put("sound.genre" + t.genre, i == 6 ? "" : encode(v));
            a.toast("적용했습니다");
          }
          if (i == 7) s.put("sound.off", s.on("sound.off") ? "" : "1");
          if (i == 9)
            s.menu(
                "다른 로컬 음원 사이 · 차량과 타이머 제외",
                Studio.parts("끄기|2초|3초|5초|8초"),
                n -> s.put("overlap", new String[] {"", "2", "3", "5", "8"}[n]));
          if (i == 8)
            s.confirm(
                "추가 음향 초기화",
                "곡 · 장르별 추가 효과도 지웁니다",
                () -> {
                  for (String k : s.prefs().getAll().keySet())
                    if (k.startsWith("studio.sound.")) s.put(k.substring(7), "");
                });
        });
  }

  void editBands() {
    int[] v = parse(s.get("sound.base"));
    s.menu(
        "편집 채널",
        Studio.parts("왼쪽|오른쪽|양쪽 동일"),
        c -> {
          String[] names = new String[31], gains = new String[31];
          for (int j = 0; j < 31; j++) {
            names[j] = HZ[j] + " Hz · ±12 dB";
            gains[j] = "" + v[4 + j + (c == 1 ? 31 : 0)];
          }
          s.form(
              "31밴드",
              names,
              gains,
              vals -> {
                try {
                  for (int j = 0; j < 31; j++) {
                    int db = Integer.parseInt(vals[j]);
                    if (db < -12 || db > 12) throw new IllegalArgumentException();
                    if (c != 1) v[4 + j] = db;
                    if (c != 0) v[35 + j] = db;
                  }
                  save(v);
                } catch (IllegalArgumentException ex) {
                  a.toast("각 밴드는 -12~12 dB입니다");
                }
              });
        });
  }

  void save(int[] v) {
    s.put("sound.base", encode(v));
    s.put("sound.off", "");
    a.toast("기본 효과를 저장했습니다. 곡 · 장르 설정이 우선합니다.");
  }

  void meter() {
    PlaybackService p = PlaybackService.active();
    if (p == null || p.tools == null) {
      a.toast("먼저 곡을 재생하세요");
      return;
    }
    ToneProcessor tone = p.tools.tone;
    Meter m = new Meter();
    tone.meter = m;
    TextView txt = a.text("재생 대기 중", 17, a.ink);
    SheetDialog dialog =
        new SheetDialog.Builder(a)
            .setTitle("DSP 출력 · 스테레오 추정")
            .setView(txt)
            .setPositiveButton("닫기", null)
            .show();
    dialog.setOnDismissListener(
        d -> {
          if (tone.meter == m) tone.meter = null;
        });
    txt.post(
        new Runnable() {
          public void run() {
            if (!dialog.isShowing()) return;
            if (m.rate > 0)
              txt.setText(
                  String.format(
                      Locale.ROOT,
                      "PCM 16 · %d Hz\nL %.1f   R %.1f dBFS\n위상 상관 %.2f\n400 ms  %.1f LUFS",
                      m.rate,
                      m.l,
                      m.r,
                      m.phase,
                      m.lufs));
            txt.postDelayed(this, 250);
          }
        });
  }

  static List<Track> shuffle(
      List<Track> songs,
      Listening.Report r,
      long now,
      boolean recent,
      boolean favorites,
      Random rng) {
    List<Track> rest = new ArrayList<>(), result = new ArrayList<>();
    for (Track t : songs)
      if (!t.missing && (!recent || now - r.get(t.id).last >= 86400000L)) rest.add(t);
    Collections.shuffle(rest, rng);
    Track prev = null;
    while (!rest.isEmpty()) {
      int pick = 0;
      double high = Double.NEGATIVE_INFINITY;
      for (int i = 0; i < Math.min(40, rest.size()); i++) {
        Track t = rest.get(i);
        Listening.Row row = r.get(t.id);
        double score =
            rng.nextDouble() * 2 + (favorites && t.favorite ? 2 : 0) - Math.log1p(row.plays);
        if (prev != null) {
          if (!t.artist.isEmpty() && prev.artist.equalsIgnoreCase(t.artist)) score -= 20;
          if (!t.album.isEmpty() && prev.album.equalsIgnoreCase(t.album)) score -= 12;
          int bpm = r.get(prev.id).bpm;
          if (bpm > 0 && row.bpm > 0) score -= Math.min(4, Math.abs(row.bpm - bpm) / 15.);
        }
        if (score > high) {
          pick = i;
          high = score;
        }
      }
      Collections.swap(rest, pick, rest.size() - 1);
      prev = rest.remove(rest.size() - 1);
      result.add(prev);
    }
    return result;
  }

  void mix() {
    LinearLayout box = a.column();
    s.toggle(box, "24시간 내 재생곡 제외", "avoid24");
    s.toggle(box, "즐겨찾기 우선", "weight");
    new SheetDialog.Builder(a)
        .setTitle("스마트 셔플")
        .setView(box)
        .setPositiveButton(
            "순서 미리보기",
            (d, w) -> {
              List<Track> all = new ArrayList<>(a.library.tracks);
              s.report(
                  all,
                  r -> {
                    boolean recent = s.on("avoid24"), fav = s.on("weight");
                    a.searchIo.execute(
                        () -> {
                          List<Track> mix =
                              shuffle(
                                  all, r, System.currentTimeMillis(), recent, fav, new Random());
                          a.organizer.ui(() -> s.preview("스마트 셔플", mix));
                        });
                  });
            })
        .setNegativeButton("취소", null)
        .show();
  }
}
