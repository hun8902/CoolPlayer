package com.coolplayer.android;

import android.content.*;
import android.media.AudioDeviceInfo;
import androidx.media3.common.C;
import androidx.media3.common.audio.*;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * DSP lives exclusively on Media3's audio thread. Immutable settings are swapped between buffers.
 * Samples are worked on as doubles in 16-bit units, whatever width comes in or goes out.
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
    final int bass;

    Settings(Profile p, float gain) {
      this(p, gain, 0);
    }

    Settings(Profile p, float gain, int bass) {
      this.profile = p;
      this.gain = gain;
      this.bass = bass;
    }
  }

  static final double FULL = 32768, CEILING = 29202; // -1 dB
  volatile Settings next = new Settings(new Profile(), 0);
  volatile boolean spectrum;
  final float[] bars = new float[10];
  Settings current;
  Signal.Filter[][] filters;
  Signal.Filter[] analyzer, shelf;
  double scale, left, right, attenuation = 1, release;
  double[] frame = new double[0], dither = new double[0];
  boolean bypass, metering;
  volatile SoundLab.Meter meter;
  volatile String config = "";
  String loaded;
  SoundLab.Chain chain;
  /** Set by the sink before it configures: each float sample arrives as two 16-bit halves. */
  boolean packed;
  /** Cleared when the device cannot open a float output. */
  boolean floatOutput = true;
  volatile boolean fine;
  volatile int rate;
  private long noise = 0x2545F4914F6CDD1DL;

  static boolean wide(AudioFormat f) {
    return f.encoding == C.ENCODING_PCM_FLOAT;
  }

  @Override
  protected AudioFormat onConfigure(AudioFormat f) {
    if (packed && f.encoding == C.ENCODING_PCM_16BIT && f.channelCount % 2 == 0)
      return new AudioFormat(f.sampleRate, f.channelCount / 2,
          floatOutput ? C.ENCODING_PCM_FLOAT : C.ENCODING_PCM_16BIT);
    if (wide(f)) return floatOutput ? f
        : new AudioFormat(f.sampleRate, f.channelCount, C.ENCODING_PCM_16BIT);
    return f.encoding == C.ENCODING_PCM_16BIT ? f : AudioFormat.NOT_SET;
  }

  @Override
  protected void onFlush() {
    current = null;
    loaded = null;
    chain = null;
    attenuation = 1;
    fine = wide(outputAudioFormat);
    rate = outputAudioFormat.sampleRate;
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

  /** Lifts everything below about 110 Hz. */
  static Signal.Filter lows(int rate, int gain) {
    double a = Math.pow(10, gain / 40.), w = 2 * Math.PI * 110 / rate, cos = Math.cos(w),
        slope = 2 * Math.sqrt(a) * Math.sin(w) / Math.sqrt(2);
    return new Signal.Filter(
        a * (a + 1 - (a - 1) * cos + slope), 2 * a * (a - 1 - (a + 1) * cos),
        a * (a + 1 - (a - 1) * cos - slope), a + 1 + (a - 1) * cos + slope,
        -2 * (a - 1 + (a + 1) * cos), a + 1 + (a - 1) * cos - slope);
  }

  /** A slider that is being dragged replaces its filter many times a second; keep what it holds. */
  static Signal.Filter carry(Signal.Filter fresh, Signal.Filter old) {
    if (fresh != null && old != null) {
      fresh.u = old.u;
      fresh.v = old.v;
    }
    return fresh;
  }

  void setup(Settings s, int rate, int channels) {
    if (current != null
        && current.gain == s.gain
        && current.bass == s.bass
        && current.profile.save().equals(s.profile.save())) {
      current = s;
      return;
    }
    boolean running = current != null && filters != null && filters.length == channels;
    current = s;
    if (frame.length != channels) {
      frame = new double[channels];
      dither = new double[channels];
    }
    release = 1 - Math.exp(-1.0 / (rate * .12));
    Profile p = s.profile;
    Signal.Filter[][] before = filters;
    Signal.Filter[] beforeShelf = shelf;
    filters = new Signal.Filter[channels][10];
    shelf = new Signal.Filter[channels];
    if (!running || analyzer == null) {
      analyzer = new Signal.Filter[10];
      for (int k = 0; k < 10; k++) analyzer[k] = band(rate, HZ[k], 1.4, 0, true);
    }
    for (int i = 0; i < channels; i++) {
      for (int k = 0; k < 10; k++)
        if (p.db[k] != 0)
          filters[i][k] = carry(band(rate, p.hz[k], p.q[k] * .1, p.db[k], false),
              running ? before[i][k] : null);
      if (s.bass != 0) shelf[i] = carry(lows(rate, s.bass), running ? beforeShelf[i] : null);
    }
    // Half of the lift is taken off the whole so that loud songs do not lean on the limiter.
    scale = Math.pow(10, (s.gain + p.preamp - s.bass * .5) / 20.);
    left = 1 - Math.max(0, p.balance) / 100.;
    right = 1 + Math.min(0, p.balance) / 100.;
    bypass = p.flat() && s.gain == 0 && s.bass == 0;
  }

  /** Rounds to 16 bits. Whole values pass untouched; the rest get shaped triangular dither. */
  short narrow(double v, int channel) {
    double whole = Math.rint(v);
    if (whole != v) {
      noise ^= noise << 13;
      noise ^= noise >>> 7;
      noise ^= noise << 17;
      double r = (noise >>> 40) / 16777216.0;
      whole = Math.rint(v + r - dither[channel]);
      dither[channel] = r;
    }
    return (short) Math.max(-32768, Math.min(32767, whole));
  }

  @Override
  public void queueInput(ByteBuffer in) {
    if (!in.hasRemaining()) return;
    int channels = outputAudioFormat.channelCount, rate = inputAudioFormat.sampleRate;
    boolean wideIn = inputAudioFormat.bytesPerFrame == channels * 4, wideOut = wide(outputAudioFormat);
    if (current != next) setup(next, rate, channels);
    int frames = in.remaining() / inputAudioFormat.bytesPerFrame;
    ByteBuffer out = replaceOutputBuffer(frames * outputAudioFormat.bytesPerFrame);
    metering = spectrum;
    String cfg = config;
    if (!cfg.equals(loaded)) {
      SoundLab.Chain old = chain;
      chain = new SoundLab.Chain(cfg, rate);
      chain.follow(old);
      loaded = cfg;
    }
    boolean flat = bypass && !chain.active;
    SoundLab.Meter m = meter;
    if (flat && !metering && m == null && wideIn == wideOut) {
      out.put(in);
      out.flip();
      return;
    }
    for (int i = 0; i < 10; i++) bars[i] *= .80f;
    for (int n = 0; n < frames; n++) {
      double center = 0, peak = 0;
      for (int ch = 0; ch < channels; ch++) {
        double v = wideIn ? in.getFloat() * FULL : in.getShort();
        if (v != v) v = 0;
        if (!bypass) {
          for (Signal.Filter f : filters[ch]) if (f != null) v = f.tick(v);
          if (shelf[ch] != null) v = shelf[ch].tick(v);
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
              : Math.min(attenuation + (1 - attenuation) * release, CEILING / Math.max(1, peak));
      for (int ch = 0; ch < channels; ch++) {
        double v = frame[ch] * attenuation;
        center += v;
        if (wideOut) out.putFloat((float) (v / FULL));
        else out.putShort(narrow(v, ch));
      }
      if (m != null)
        m.tick(
            frame[0] * attenuation,
            frame[channels == 1 ? 0 : 1] * attenuation,
            rate);
      if (metering)
        for (int k = 0; k < 10; k++)
          if (analyzer[k] != null)
            bars[k] =
                Math.max(bars[k], (float) Math.abs(analyzer[k].tick(center / (FULL * channels))));
    }
    in.position(in.limit());
    out.flip();
  }
}
