package com.coolplayer.android;

import android.content.*;
import android.media.AudioDeviceInfo;
import androidx.media3.common.C;
import androidx.media3.common.audio.*;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * DSP lives exclusively on Media3's audio thread. Immutable settings are swapped between buffers.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class ToneProcessor extends BaseAudioProcessor {
  static final int[] HZ = {31, 63, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
  static final String GLOBAL = "default";

  static final class Profile {
    int[] db = new int[10], hz = HZ.clone(), q = new int[10];
    int balance, preamp;

    Profile() {
      Arrays.fill(q, 14);
    }

    Profile(String value) {
      this();
      String[] a = value.split(",");
      if (a.length != 32) return;
      try {
        for (int i = 0; i < 10; i++) {
          db[i] = bound(a[i], -12, 12);
          hz[i] = bound(a[i + 10], 20, 20000);
          q[i] = bound(a[i + 20], 3, 60);
        }
        balance = bound(a[30], -100, 100);
        preamp = bound(a[31], -15, 6);
      } catch (NumberFormatException ignored) {
      }
    }

    static int bound(String v, int low, int high) {
      return Math.max(low, Math.min(high, Integer.parseInt(v)));
    }

    String save() {
      StringBuilder b = new StringBuilder();
      for (int[] values : new int[][] {db, hz, q}) for (int v : values) b.append(v).append(',');
      return b.append(balance).append(',').append(preamp).toString();
    }

    boolean flat() {
      if (balance != 0 || preamp != 0) return false;
      for (int v : db) if (v != 0) return false;
      return true;
    }
  }

  static String route(AudioDeviceInfo d) {
    if (d == null) return GLOBAL;
    String address = android.os.Build.VERSION.SDK_INT >= 28 ? d.getAddress() : "";
    return d.getType()
        + ":"
        + (address == null || address.isEmpty() ? d.getProductName() : address);
  }

  static Profile profile(SharedPreferences prefs, String key) {
    return new Profile(prefs.getString("tone." + key, prefs.getString("tone." + GLOBAL, "")));
  }

  static final class Settings {
    final Profile profile;
    final float gain;

    Settings(Profile p, float gain) {
      this.profile = p;
      this.gain = gain;
    }
  }

  volatile Settings next = new Settings(new Profile(), 0);
  volatile boolean spectrum;
  final float[] bars = new float[10];
  Settings current;
  Signal.Filter[][] filters;
  Signal.Filter[] analyzer;
  double scale, left, right, attenuation = 1, release;
  double[] frame = new double[0];
  boolean bypass, metering;
  volatile SoundLab.Meter meter;
  volatile String config = "";
  String loaded;
  SoundLab.Chain chain;

  @Override
  protected AudioFormat onConfigure(AudioFormat f) {
    return f.encoding == C.ENCODING_PCM_16BIT ? f : AudioFormat.NOT_SET;
  }

  @Override
  protected void onFlush() {
    current = null;
    loaded = null;
    attenuation = 1;
  }

  static Signal.Filter band(int rate, int hz, double q, int gain, boolean meter) {
    if (hz >= rate * .49) return null;
    double w = 2 * Math.PI * hz / rate,
        alpha = Math.sin(w) / (2 * q),
        cos = -2 * Math.cos(w),
        a = Math.pow(10, gain / 40.);
    if (meter) return new Signal.Filter(alpha, 0, -alpha, 1 + alpha, cos, 1 - alpha);
    return new Signal.Filter(1 + alpha * a, cos, 1 - alpha * a, 1 + alpha / a, cos, 1 - alpha / a);
  }

  void setup(Settings s, int rate, int channels) {
    if (current != null
        && current.gain == s.gain
        && current.profile.save().equals(s.profile.save())) {
      current = s;
      return;
    }
    current = s;
    if (frame.length != channels) frame = new double[channels];
    release = 1 - Math.exp(-1.0 / (rate * .12));
    Profile p = s.profile;
    filters = new Signal.Filter[channels][10];
    analyzer = new Signal.Filter[10];
    for (int k = 0; k < 10; k++) {
      analyzer[k] = band(rate, HZ[k], 1.4, 0, true);
      if (p.db[k] != 0)
        for (int i = 0; i < channels; i++)
          filters[i][k] = band(rate, p.hz[k], p.q[k] * .1, p.db[k], false);
    }
    scale = Math.pow(10, (s.gain + p.preamp) / 20.);
    left = 1 - Math.max(0, p.balance) / 100.;
    right = 1 + Math.min(0, p.balance) / 100.;
    bypass = p.flat() && s.gain == 0;
  }

  @Override
  public void queueInput(ByteBuffer in) {
    if (!in.hasRemaining()) return;
    int channels = inputAudioFormat.channelCount;
    if (current != next) setup(next, inputAudioFormat.sampleRate, channels);
    ByteBuffer out = replaceOutputBuffer(in.remaining());
    metering = spectrum;
    String cfg = config;
    if (!cfg.equals(loaded)) {
      chain = new SoundLab.Chain(cfg, inputAudioFormat.sampleRate);
      loaded = cfg;
    }
    boolean flat = bypass && !chain.active;
    SoundLab.Meter m = meter;
    if (flat && !metering && m == null) {
      out.put(in);
      out.flip();
      return;
    }
    for (int i = 0; i < 10; i++) bars[i] *= .80f;
    while (in.remaining() >= channels * 2) {
      double center = 0, peak = 0;
      for (int ch = 0; ch < channels; ch++) {
        double v = in.getShort();
        if (!bypass) {
          for (Signal.Filter f : filters[ch]) if (f != null) v = f.tick(v);
          v *= scale * (channels == 1 ? 1 : ch == 0 ? left : ch == 1 ? right : 1);
        }
        frame[ch] = v;
        peak = Math.max(peak, Math.abs(v));
      }
      if (chain.active) {
        chain.apply(frame);
        peak = 0;
        for (double sample : frame) peak = Math.max(peak, Math.abs(sample));
      }
      // Linked channels. Instant attack, 120 ms recovery. Bypass is bit exact.
      attenuation =
          flat
              ? 1
              : Math.min(attenuation + (1 - attenuation) * release, 29204.0 / Math.max(1, peak));
      for (double sample : frame) {
        double v = sample * attenuation;
        center += v;
        out.putShort(AudioExport.clamp(v));
      }
      if (m != null)
        m.tick(
            frame[0] * attenuation,
            frame[channels == 1 ? 0 : 1] * attenuation,
            inputAudioFormat.sampleRate);
      if (metering)
        for (int k = 0; k < 10; k++)
          if (analyzer[k] != null)
            bars[k] =
                Math.max(bars[k], (float) Math.abs(analyzer[k].tick(center / (32768 * channels))));
    }
    out.flip();
  }
}
