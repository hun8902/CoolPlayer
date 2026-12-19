package com.coolplayer.android;

import android.content.*;
import android.net.Uri;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** K-weighted 400 ms windows, 75% overlap, absolute and relative gating. */
final class Signal implements AudioExport.Sink {
  static final class Filter {
    final double b0, b1, b2, a1, a2;
    double u, v;

    Filter(double b0, double b1, double b2, double a0, double a1, double a2) {
      this.b0 = b0 / a0;
      this.b1 = b1 / a0;
      this.b2 = b2 / a0;
      this.a1 = a1 / a0;
      this.a2 = a2 / a0;
    }

    double tick(double x) {
      double y = b0 * x + u;
      u = b1 * x - a1 * y + v;
      v = b2 * x - a2 * y;
      return y;
    }

    static Filter k(int sr, boolean shelf) {
      double f = shelf ? 1681.974450955533 : 38.13547087602444;
      double k = Math.tan(Math.PI * f / sr),
          k2 = k * k,
          m = k / (shelf ? .7071752369554196 : .5003270373238773);
      double d = 1 + m + k2;
      if (!shelf) return new Filter(d, -2 * d, d, d, 2 * (k2 - 1), 1 - m + k2);
      double h = Math.pow(10, 3.999843853973347 / 20), b = Math.pow(h, .4996667741545416);
      return new Filter(h + b * m + k2, 2 * (k2 - h), h - b * m + k2, d, 2 * (k2 - 1), 1 - m + k2);
    }
  }

  int rate, channels, step, frames, parts, beats;
  Filter[] first, second;
  double peak, energy, beatEnergy, lastLevel;
  final double[] windows = new double[4];
  final ArrayList<Double> blocks = new ArrayList<>();
  // Bound tempo analysis to the first three minutes. Keep only the onset envelope.
  final float[] onsets = new float[18000];
  float loudness, peakDb;
  int bpm;

  public void open(int r, int c) {
    rate = r;
    channels = c;
    step = Math.max(1, r / 10);
    first = new Filter[c];
    second = new Filter[c];
    for (int i = 0; i < c; i++) {
      first[i] = Filter.k(r, true);
      second[i] = Filter.k(r, false);
    }
  }

  public void samples(ByteBuffer b) {
    while (b.hasRemaining()) {
      for (int i = 0; i < channels; i++) {
        double x = b.getShort() / 32768.;
        peak = Math.max(peak, Math.abs(x));
        double y = second[i].tick(first[i].tick(x));
        energy += y * y;
        beatEnergy += x * x;
      }
      frames++;
      if (beats < onsets.length && frames % Math.max(1, rate / 100) == 0) {
        double level = Math.log1p(beatEnergy);
        onsets[beats++] = (float) Math.max(0, level - lastLevel);
        lastLevel = level;
        beatEnergy = 0;
      }
      if (frames % step == 0) {
        windows[parts++ % 4] = energy / step;
        energy = 0;
        if (parts >= 4) blocks.add((windows[0] + windows[1] + windows[2] + windows[3]) * .25);
      }
    }
  }

  static double db(double mean) {
    return mean <= 1e-12 ? -120 : -.691 + 10 * Math.log10(mean);
  }

  double gated(double min) {
    double sum = 0;
    int n = 0;
    for (double v : blocks)
      if (db(v) >= min) {
        sum += v;
        n++;
      }
    return db(n == 0 ? 0 : sum / n);
  }

  public void finish() {
    if (blocks.isEmpty() && frames > 0) {
      double sum = energy;
      for (double v : windows) sum += v * step;
      blocks.add(sum / frames);
    }
    loudness = (float) gated(Math.max(-70, gated(-70) - 10));
    peakDb = (float) (20 * Math.log10(Math.max(1e-6, peak)));
    if (beats < 500) return;
    double max = .14;
    for (int lag = 30; lag <= 100; lag++) {
      double ab = 0, aa = 0, bb = 0;
      for (int i = lag; i < beats; i++) {
        double a = onsets[i], b = onsets[i - lag];
        ab += a * b;
        aa += a * a;
        bb += b * b;
      }
      double corr = ab / Math.sqrt(aa * bb + 1e-8);
      if (corr > max) {
        max = corr;
        bpm = (int) Math.round(60. * rate / Math.max(1, rate / 100) / lag);
      }
    }
  }

  static void analyze(
      Context c, Library.Track t, AtomicBoolean cancelled, AudioExport.Progress progress)
      throws Exception {
    Signal s = new Signal();
    AudioExport.decode(
        c,
        Uri.parse(t.uri),
        t.startMs,
        t.duration > 0 ? t.startMs + t.duration : 86400000L,
        s,
        cancelled,
        progress);
    AudioExport.check(cancelled);
    c.getSharedPreferences("analysis", 0)
        .edit()
        .putFloat("l" + t.id, s.loudness)
        .putFloat("p" + t.id, s.peakDb)
        .putInt("b" + t.id, s.bpm)
        .apply();
  }

  static float gain(Context c, Library.Track t) {
    SharedPreferences settings = c.getSharedPreferences("settings", 0),
        db = c.getSharedPreferences("analysis", 0);
    if (t == null || !settings.getBoolean("normalize", false)) return 0;
    float loud = db.getFloat("l" + t.id, -120), peak = db.getFloat("p" + t.id, 0);
    if (loud < -70) return 0;
    if (settings.getBoolean("albumGain", false) && !t.album.isEmpty() && !t.album.equals("앨범 없음")) {
      double sum = 0, ms = 0;
      Library source = Library.catalog(c);
      for (Library.Track other : source.page(0, source.tracks.size())) {
        if (!other.album.equals(t.album) || !other.artist.equals(t.artist)) continue;
        float l = db.getFloat("l" + other.id, -120);
        if (l < -70) continue;
        long duration = Math.max(1, other.duration);
        sum += duration * Math.pow(10, l / 10);
        ms += duration;
        peak = Math.max(peak, db.getFloat("p" + other.id, 0));
      }
      if (ms > 0) loud = (float) (10 * Math.log10(sum / ms));
    }
    float change = Math.min(12, settings.getInt("targetLufs", -14) - loud);
    if (settings.getBoolean("limitGain", true)) change = Math.min(-1 - peak, change);
    return Math.max(-30, change);
  }
}
