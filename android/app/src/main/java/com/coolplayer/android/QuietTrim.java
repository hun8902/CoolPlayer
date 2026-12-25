package com.coolplayer.android;

import androidx.media3.common.C;
import androidx.media3.common.audio.*;
import java.nio.ByteBuffer;

/**
 * Shortens silence in 16-bit and float sound alike; Media3's own version only takes 16-bit.
 * Silence under a tenth of a second is left alone. A longer one fades down, keeps a fifth of its
 * length (two seconds at most) and fades back in before the music returns.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class QuietTrim extends BaseAudioProcessor {
  private static final float THRESHOLD = 1024 / 32768f, LOW = .1f;
  private boolean enabled, wide, cutting;
  private int channels, half, held;
  private long kept, most;
  private float[] store = new float[0], frame = new float[0];
  private volatile long skipped;

  void setEnabled(boolean on) {
    enabled = on;
  }

  long skipped() {
    return skipped;
  }

  @Override
  protected AudioFormat onConfigure(AudioFormat f) {
    return f.encoding == C.ENCODING_PCM_16BIT || f.encoding == C.ENCODING_PCM_FLOAT
        ? f : AudioFormat.NOT_SET;
  }

  @Override
  public boolean isActive() {
    return super.isActive() && enabled;
  }

  @Override
  protected void onFlush() {
    skipped = kept = 0;
    held = 0;
    cutting = false;
    if (!isActive()) return;
    wide = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT;
    channels = inputAudioFormat.channelCount;
    half = Math.max(1, inputAudioFormat.sampleRate / 20);
    most = 2L * inputAudioFormat.sampleRate;
    if (store.length != 2 * half * channels) store = new float[2 * half * channels];
    if (frame.length != channels) frame = new float[channels];
  }

  @Override
  protected void onReset() {
    enabled = false;
    store = frame = new float[0];
  }

  private void put(ByteBuffer out, float v) {
    if (wide) out.putFloat(v);
    else out.putShort((short) Math.max(-32768, Math.min(32767, Math.rint(v * 32768.0))));
  }

  /** Writes held frames [from, to) with the volume moving from one level to the other. */
  private void write(ByteBuffer out, int from, int to, float begin, float end) {
    for (int i = from; i < to; i++) {
      float level = begin == end ? begin : begin + (end - begin) * (i - from) / Math.max(1, to - from);
      for (int c = 0; c < channels; c++) put(out, store[i * channels + c] * level);
    }
  }

  private void drop(int frames) {
    held -= frames;
    System.arraycopy(store, frames * channels, store, 0, held * channels);
  }

  /** How much of a stretch of silence stays. */
  private int part(int frames) {
    return (int) Math.min(frames / 5, Math.max(0, most - kept));
  }

  private void quiet(ByteBuffer out) {
    if (held < 2 * half) return;
    if (!cutting) {
      write(out, 0, half, 1, LOW);
      kept = half;
      cutting = true;
    } else {
      int stay = part(half);
      write(out, 0, stay, LOW, LOW);
      kept += stay;
      skipped += half - stay;
    }
    drop(half);
  }

  private void loud(ByteBuffer out) {
    if (held > 0) {
      if (cutting) {
        int extra = held - half, stay = extra > 0 ? part(extra) : 0, cut = Math.max(0, extra - stay);
        write(out, cut, held, LOW, 1);
        skipped += cut;
      } else write(out, 0, held, 1, 1);
    }
    held = 0;
    kept = 0;
    cutting = false;
  }

  @Override
  public void queueInput(ByteBuffer in) {
    int frames = in.remaining() / inputAudioFormat.bytesPerFrame;
    if (frames == 0) return;
    ByteBuffer out = replaceOutputBuffer((frames + held) * inputAudioFormat.bytesPerFrame);
    for (int n = 0; n < frames; n++) {
      float peak = 0;
      for (int c = 0; c < channels; c++) {
        frame[c] = wide ? in.getFloat() : in.getShort() / 32768f;
        peak = Math.max(peak, Math.abs(frame[c]));
      }
      if (peak > THRESHOLD) {
        loud(out);
        for (float v : frame) put(out, v);
      } else {
        System.arraycopy(frame, 0, store, held++ * channels, channels);
        quiet(out);
      }
    }
    in.position(in.limit());
    out.flip();
  }

  // Drained like this, a last stretch of silence never overwrites sound still being read.
  @Override
  public ByteBuffer getOutput() {
    if (super.isEnded() && held > 0) {
      ByteBuffer out = replaceOutputBuffer(held * inputAudioFormat.bytesPerFrame);
      loud(out);
      out.flip();
    }
    return super.getOutput();
  }

  @Override
  public boolean isEnded() {
    return super.isEnded() && held == 0;
  }
}
