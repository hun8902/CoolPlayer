package com.coolplayer.android;

import android.media.*;
import java.io.*;
import java.nio.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** 16-bit PCM output, following the decoder's sample rate and channel count. */
final class LosslessWriter implements AudioExport.Sink {
  final RandomAccessFile file;
  final boolean flac;
  final AtomicBoolean cancel;
  MediaCodec codec;
  int channels, rate;
  long samples;
  boolean header;
  final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

  LosslessWriter(File dest, boolean flac, AtomicBoolean token) throws IOException {
    file = new RandomAccessFile(dest, "rw");
    file.setLength(0);
    this.flac = flac;
    cancel = token;
  }

  public void open(int hz, int ch) throws Exception {
    channels = ch;
    rate = hz;
    if (!flac) {
      file.seek(44);
      return;
    }
    MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_FLAC, hz, ch);
    f.setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5);
    codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_FLAC);
    codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
    codec.start();
  }

  void write(ByteBuffer b) throws IOException {
    byte[] bytes = new byte[b.remaining()];
    b.get(bytes);
    file.write(bytes);
  }

  public void samples(ByteBuffer b) throws Exception {
    if (!flac) {
      samples += b.remaining() / (2 * channels);
      if (samples * 2 * channels > 4294967259L) throw new IOException("WAV 파일은 4GB를 넘을 수 없습니다. FLAC을 선택해 주세요.");
      write(b);
      return;
    }
    while (b.hasRemaining()) feed(b);
  }

  void feed(ByteBuffer b) throws Exception {
    while (true) {
      AudioExport.check(cancel);
      int n = codec.dequeueInputBuffer(10000);
      if (n < 0) {
        drain(false);
        continue;
      }
      ByteBuffer in = codec.getInputBuffer(n);
      int size = b == null ? 0 : Math.min(in.remaining(), b.remaining());
      size -= size % (2 * channels);
      if (b != null) {
        if (size == 0) throw new IOException();
        int limit = b.limit();
        b.limit(b.position() + size);
        in.put(b);
        b.limit(limit);
      }
      codec.queueInputBuffer(
          n,
          0,
          size,
          samples * 1000000 / rate,
          b == null ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
      samples += size / (2 * channels);
      drain(b == null);
      return;
    }
  }

  void config(ByteBuffer buf) throws IOException {
    if (header || buf == null) return;
    ByteBuffer b = buf.duplicate().order(ByteOrder.BIG_ENDIAN);
    if (b.remaining() == 34) {
      file.writeBytes("fLaC");
      file.writeInt(0x80000022);
    } else if (b.remaining() < 42 || b.getInt(b.position()) != 0x664c6143)
      throw new IOException("FLAC으로 변환하지 못했습니다. 다른 형식을 선택해 주세요.");
    write(b);
    header = true;
  }

  void drain(boolean eos) throws Exception {
    long until = android.os.SystemClock.elapsedRealtime() + 10000;
    while (true) {
      AudioExport.check(cancel);
      int n = codec.dequeueOutputBuffer(info, eos ? 10000 : 0);
      if (n == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
        config(codec.getOutputFormat().getByteBuffer("csd-0"));
        continue;
      }
      if (n < 0) {
        if (!eos) return;
        if (android.os.SystemClock.elapsedRealtime() > until)
          throw new IOException("FLAC으로 변환하지 못했습니다. 다른 형식을 선택해 주세요.");
        continue;
      }
      try {
        if (info.size > 0) {
          ByteBuffer b = codec.getOutputBuffer(n);
          b.position(info.offset);
          b.limit(info.offset + info.size);
          if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) config(b);
          else {
            if (!header) throw new IOException("FLAC으로 변환하지 못했습니다. 다른 형식을 선택해 주세요.");
            write(b);
          }
        }
      } finally {
        codec.releaseOutputBuffer(n, false);
      }
      if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
    }
  }

  public void finish() throws Exception {
    if (flac) {
      feed(null);
      if (!header || file.length() <= 42) throw new IOException("FLAC으로 변환하지 못했습니다. 다른 형식을 선택해 주세요.");
      file.seek(18);
      long format = file.readLong();
      file.seek(18);
      file.writeLong((format & ~0xfffffffffL) | (samples & 0xfffffffffL));
      return;
    }
    int size = (int) (samples * channels * 2);
    file.seek(0);
    ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
    h.putInt(0x46464952)
        .putInt(size + 36)
        .putInt(0x45564157)
        .putInt(0x20746d66)
        .putInt(16)
        .putShort((short) 1)
        .putShort((short) channels)
        .putInt(rate)
        .putInt(rate * channels * 2)
        .putShort((short) (channels * 2))
        .putShort((short) 16)
        .putInt(0x61746164)
        .putInt(size);
    file.write(h.array());
  }

  public void close() {
    try {
      if (codec != null) codec.release();
    } finally {
      try {
        file.close();
      } catch (IOException ignored) {
      }
    }
  }
}
