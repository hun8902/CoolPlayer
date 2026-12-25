package com.coolplayer.android;

import de.sciss.jump3r.mp3.*;
import de.sciss.jump3r.mpg.*;
import java.io.*;
import java.nio.ByteBuffer;

final class Mp3Writer implements AudioExport.Sink {
  final File file;
  final Lame encoder = new Lame();
  LameGlobalFlags state;
  OutputStream out;
  final byte[] packet = new byte[16384];
  final int[] left = new int[1152], right = new int[1152];

  final int kbps;

  Mp3Writer(File file, int kbps) {
    this.file = file;
    this.kbps = kbps > 0 ? kbps : AudioExport.DEFAULT_KBPS;
  }

  /** The chosen rate is for stereo. Lower sample rates and mono have smaller limits. */
  static int bitrate(int kbps, int rate, int channels) {
    int n = rate < 16000 ? 64 : rate < 32000 ? kbps / 2 : kbps;
    return channels == 1 ? n / 2 : n;
  }

  public void open(int rate, int channels) throws Exception {
    GainAnalysis gain = new GainAnalysis();
    BitStream bits = new BitStream();
    Presets presets = new Presets();
    QuantizePVT pvt = new QuantizePVT();
    Quantize quant = new Quantize();
    VBRTag tags = new VBRTag();
    Version version = new Version();
    ID3Tag id3 = new ID3Tag();
    MPGLib decoder = new MPGLib();
    Reservoir reservoir = new Reservoir();
    Takehiro huff = new Takehiro();
    encoder.setModules(gain, bits, presets, pvt, quant, tags, version, id3, decoder);
    bits.setModules(gain, decoder, version, tags);
    id3.setModules(bits, version);
    presets.setModules(encoder);
    quant.setModules(bits, reservoir, pvt, huff);
    pvt.setModules(huff, reservoir, encoder.enc.psy);
    reservoir.setModules(bits);
    huff.setModules(pvt);
    tags.setModules(encoder, bits, version);
    state = encoder.lame_init();
    state.num_channels = channels;
    state.in_samplerate = rate;
    state.out_samplerate =
        rate >= 48000
            ? 48000
            : rate >= 44100
                ? 44100
                : rate >= 32000
                    ? 32000
                    : rate >= 24000
                        ? 24000
                        : rate >= 22050
                            ? 22050
                            : rate >= 16000
                                ? 16000
                                : rate >= 12000 ? 12000 : rate >= 11025 ? 11025 : 8000;
    state.brate = bitrate(kbps, state.out_samplerate, channels);
    state.quality = 3;
    state.bWriteVbrTag = false;
    state.write_id3tag_automatic = false;
    state.findReplayGain = false;
    id3.id3tag_init(state);
    if (encoder.lame_init_params(state) < 0) throw new IOException("MP3 변환을 시작하지 못했습니다. 다른 형식을 선택해 주세요.");
    out = new BufferedOutputStream(new FileOutputStream(file));
  }

  void emit(int count) throws IOException {
    if (count < 0) throw new IOException("MP3로 변환하지 못했습니다. 다른 형식을 선택해 주세요.");
    out.write(packet, 0, count);
  }

  public void samples(ByteBuffer b) throws Exception {
    while (b.hasRemaining()) {
      int count = Math.min(left.length, b.remaining() / (2 * state.num_channels));
      for (int i = 0; i < count; i++) {
        left[i] = b.getShort() << 16;
        right[i] = state.num_channels == 2 ? b.getShort() << 16 : left[i];
      }
      emit(encoder.lame_encode_buffer_int(state, left, right, count, packet, 0, packet.length));
    }
  }

  public void finish() throws Exception {
    emit(encoder.lame_encode_flush(state, packet, 0, packet.length));
    out.flush();
  }

  public void close() {
    if (state != null) encoder.lame_close(state);
    if (out != null)
      try {
        out.close();
      } catch (IOException ignored) {
      }
  }
}
