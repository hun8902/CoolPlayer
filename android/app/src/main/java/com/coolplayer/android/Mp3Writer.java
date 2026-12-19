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

  Mp3Writer(File file) {
    this.file = file;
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
    state.brate =
        state.out_samplerate < 16000
            ? 48
            : state.out_samplerate < 32000 ? 96 : channels == 1 ? 128 : 192;
    state.quality = 3;
    state.bWriteVbrTag = false;
    state.write_id3tag_automatic = false;
    state.findReplayGain = false;
    id3.id3tag_init(state);
    if (encoder.lame_init_params(state) < 0) throw new IOException("MP3 초기화 실패");
    out = new BufferedOutputStream(new FileOutputStream(file));
  }

  void emit(int count) throws IOException {
    if (count < 0) throw new IOException("MP3 인코딩 오류");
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
