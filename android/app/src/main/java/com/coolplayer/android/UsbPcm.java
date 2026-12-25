package com.coolplayer.android;

import android.media.AudioFormat;
import java.nio.*;
import java.util.List;

/** Moves samples between the decoder's format and the DAC's without changing a value that fits. */
final class UsbPcm {
  static int bytes(int encoding) {
    return encoding == AudioFormat.ENCODING_PCM_16BIT ? 2
        : encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED ? 3
        : encoding == AudioFormat.ENCODING_PCM_32BIT || encoding == AudioFormat.ENCODING_PCM_FLOAT ? 4 : 0;
  }

  /** How many bits of a sample survive in this format. A float carries 24. */
  static int bits(int encoding) { return encoding == AudioFormat.ENCODING_PCM_FLOAT ? 24 : bytes(encoding) * 8; }

  /** @param formats each {rate, encoding, channels} the DAC takes unchanged. Returns -1 when none has this rate. */
  static int pick(List<int[]> formats, int rate, int channels, int bits) {
    int best = -1, score = Integer.MAX_VALUE, want = Math.min(2, channels);
    for (int i = 0; i < formats.size(); i++) {
      int[] f = formats.get(i);
      if (f[0] != rate || bytes(f[1]) == 0 || f[1] == AudioFormat.ENCODING_PCM_FLOAT || f[2] < want || f[2] > 2) continue;
      int spare = bits(f[1]) - bits, cost = (spare >= 0 ? spare : 1000 - spare) * 2 + (f[2] == want ? 0 : 1);
      if (cost < score) {
        score = cost;
        best = i;
      }
    }
    return best;
  }

  private static int read(ByteBuffer in, int encoding) {
    if (encoding == AudioFormat.ENCODING_PCM_16BIT) return in.getShort() << 16;
    if (encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED)
      return (in.get() & 255) << 8 | (in.get() & 255) << 16 | in.get() << 24;
    if (encoding == AudioFormat.ENCODING_PCM_32BIT) return in.getInt();
    return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, Math.rint(in.getFloat() * 2147483648.0)));
  }

  private static void write(ByteBuffer out, int encoding, int v) {
    if (encoding == AudioFormat.ENCODING_PCM_32BIT) out.putInt(v);
    else if (encoding == AudioFormat.ENCODING_PCM_16BIT) out.putShort((short) (Math.min(Integer.MAX_VALUE, v + 0x8000L) >> 16));
    else {
      int w = (int) (Math.min(Integer.MAX_VALUE, v + 0x80L) >> 8);
      out.put((byte) w).put((byte) (w >> 8)).put((byte) (w >> 16));
    }
  }

  static ByteBuffer convert(ByteBuffer in, int from, int channels, int to, int outChannels) {
    in.order(ByteOrder.LITTLE_ENDIAN);
    int frames = in.remaining() / (bytes(from) * channels);
    ByteBuffer out = ByteBuffer.allocateDirect(frames * bytes(to) * outChannels).order(ByteOrder.LITTLE_ENDIAN);
    for (int i = 0; i < frames; i++) {
      if (channels <= 2) {
        int l = read(in, from), r = channels == 2 ? read(in, from) : l;
        write(out, to, l);
        if (outChannels == 2) write(out, to, r);
        continue;
      }
      double l = 0, r = 0;
      for (int ch = 0; ch < channels; ch++) {
        double v = read(in, from);
        if (ch == 0) l += v;
        else if (ch == 1) r += v;
        else if (ch == 2) {
          l += .707 * v;
          r += .707 * v;
        } else if (ch != 3) {
          if (ch % 2 == 0) l += .5 * v;
          else r += .5 * v;
        }
      }
      write(out, to, (int) (l * .45));
      write(out, to, (int) (r * .45));
    }
    out.flip();
    return out;
  }
}
