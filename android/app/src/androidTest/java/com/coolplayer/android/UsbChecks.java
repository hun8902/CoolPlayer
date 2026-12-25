package com.coolplayer.android;

import java.nio.*;
import java.util.*;

/** Sample conversion for the USB DAC. No Android types. */
final class UsbChecks {
  private static final int S16 = 2, FLOAT = 4, S24 = 21, S32 = 22;

  private static ByteBuffer pack(int encoding, int... samples) {
    ByteBuffer b = ByteBuffer.allocate(samples.length * 4).order(ByteOrder.LITTLE_ENDIAN);
    for (int v : samples)
      if (encoding == S16) b.putShort((short) v);
      else if (encoding == S24) b.put((byte) v).put((byte) (v >> 8)).put((byte) (v >> 16));
      else if (encoding == S32) b.putInt(v);
      else b.putFloat(v / 8388608f);
    b.flip();
    return b;
  }

  private static boolean same(ByteBuffer x, ByteBuffer y) { return x.equals(y); }

  static void run(NetworkChecks.Check check) {
    int[] deep = {0, 1, -1, 255, 256, -257, 1234567, -7654321, 8388607, -8388608};
    int[] shorts = {0, 1, -1, 1000, -20000, 32767, -32768, 4};
    int[] up24 = Arrays.stream(shorts).map(v -> v << 8).toArray(), up32 = Arrays.stream(shorts).map(v -> v << 16).toArray();
    int[] deep32 = Arrays.stream(deep).map(v -> v << 8).toArray();
    check.that(same(UsbPcm.convert(pack(FLOAT, deep), FLOAT, 2, S24, 2), pack(S24, deep)), "24-bit through float is exact");
    check.that(same(UsbPcm.convert(pack(FLOAT, deep), FLOAT, 2, S32, 2), pack(S32, deep32)), "24-bit in 32 bits is exact");
    check.that(same(UsbPcm.convert(pack(S24, deep), S24, 2, S32, 2), pack(S32, deep32)), "packed 24-bit in 32 bits is exact");
    check.that(same(UsbPcm.convert(pack(S32, deep32), S32, 2, S24, 2), pack(S24, deep)), "32 bits back to 24 is exact");
    check.that(same(UsbPcm.convert(pack(S16, shorts), S16, 2, S24, 2), pack(S24, up24)), "16-bit in 24 bits is exact");
    check.that(same(UsbPcm.convert(pack(S16, shorts), S16, 2, S32, 2), pack(S32, up32)), "16-bit in 32 bits is exact");
    check.that(same(UsbPcm.convert(pack(S24, up24), S24, 2, S16, 2), pack(S16, shorts)), "24 bits back to 16 is exact");
    check.that(same(UsbPcm.convert(pack(S24, 8388607, -8388608), S24, 2, S16, 2), pack(S16, 32767, -32768)), "loudest samples do not wrap");
    check.that(same(UsbPcm.convert(pack(S16, 7, -9), S16, 1, S16, 2), pack(S16, 7, 7, -9, -9)), "mono on both sides");
    check.that(UsbPcm.convert(pack(S16, new int[12]), S16, 6, S24, 2).remaining() == 12, "six channels become two");
    List<int[]> dac = Arrays.asList(new int[] {44100, S16, 2}, new int[] {44100, S24, 2}, new int[] {44100, S32, 2},
        new int[] {96000, S32, 2}, new int[] {96000, S16, 2}, new int[] {192000, S16, 2}, new int[] {48000, S16, 8});
    check.that(UsbPcm.pick(dac, 44100, 2, 16) == 0 && UsbPcm.pick(dac, 44100, 2, 24) == 1 && UsbPcm.pick(dac, 44100, 1, 32) == 2, "smallest format that holds the song");
    check.that(UsbPcm.pick(dac, 96000, 2, 24) == 3 && UsbPcm.pick(dac, 192000, 2, 24) == 5, "nearest format the DAC has");
    check.that(UsbPcm.pick(dac, 88200, 2, 24) == -1 && UsbPcm.pick(dac, 48000, 2, 16) == -1, "no format, no guess");
  }
}
