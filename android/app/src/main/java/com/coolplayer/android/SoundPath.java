package com.coolplayer.android;

import android.content.*;
import android.media.*;
import androidx.media3.common.*;
import androidx.media3.common.audio.*;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.audio.*;
import java.nio.*;
import java.util.*;
import java.util.function.*;

/**
 * Carries 24-bit and 32-bit music to the output without cutting it down to 16 bits.
 *
 * <p>Media3 1.9.3 drops every audio processor, speed, pitch and silence skipping as soon as its own
 * float output is on, and converts to 16 bits when it is off. So the sink below stays in the mode
 * that keeps the processors, and each float sample is handed over as two 16-bit halves, which that
 * mode passes on untouched. {@link ToneProcessor} is first in the chain and puts them together again.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class SoundPath {
  /** Set when the listener prefers the older 16-bit output, for a device that misbehaves. */
  static final String PLAIN = "studio.plain16";

  static DefaultRenderersFactory renderers(
      Context app, ToneProcessor tone, Consumer<AudioTrack> opened) {
    SharedPreferences settings = app.getSharedPreferences("settings", 0);
    return new DefaultRenderersFactory(app) {
      @Override
      protected AudioSink buildAudioSink(Context c, boolean wide, boolean playbackParams) {
        DefaultAudioSink inner = new DefaultAudioSink.Builder(c)
            .setAudioProcessorChain(new Chain(tone))
            .setAudioTrackProvider((config, attributes, session, ctx) -> {
              AudioTrack at = DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(
                  config, attributes, session, ctx);
              opened.accept(at);
              return at;
            })
            .build();
        return new Sink(inner, tone, () -> !settings.contains(PLAIN));
      }
    };
  }

  static final class Chain implements AudioProcessorChain {
    final QuietTrim quiet = new QuietTrim();
    final SonicAudioProcessor sonic = new SonicAudioProcessor();
    final AudioProcessor[] all;

    Chain(ToneProcessor tone) {
      all = new AudioProcessor[] {tone, quiet, sonic};
    }

    @Override public AudioProcessor[] getAudioProcessors() { return all; }

    @Override public PlaybackParameters applyPlaybackParameters(PlaybackParameters p) {
      sonic.setSpeed(p.speed);
      sonic.setPitch(p.pitch);
      return p;
    }

    @Override public boolean applySkipSilenceEnabled(boolean on) {
      quiet.setEnabled(on);
      return on;
    }

    @Override public long getMediaDuration(long played) {
      return sonic.isActive() ? sonic.getMediaDuration(played) : played;
    }

    @Override public long getSkippedOutputFrameCount() { return quiet.skipped(); }
  }

  static final class Sink extends ForwardingAudioSink {
    private final ToneProcessor tone;
    private final BooleanSupplier allowed;
    private Format source;
    private int[] map;
    private int wanted;
    private boolean packed;
    private ByteBuffer given, store = ByteBuffer.allocateDirect(0);

    Sink(AudioSink inner, ToneProcessor tone, BooleanSupplier allowed) {
      super(inner);
      this.tone = tone;
      this.allowed = allowed;
    }

    private boolean fits(Format f) {
      return MimeTypes.AUDIO_RAW.equals(f.sampleMimeType)
          && Util.isEncodingHighResolutionPcm(f.pcmEncoding)
          && f.channelCount > 0 && f.channelCount <= 8
          && allowed.getAsBoolean();
    }

    private static Format halves(Format f) {
      return f.buildUpon().setPcmEncoding(C.ENCODING_PCM_16BIT)
          .setChannelCount(f.channelCount * 2).build();
    }

    @Override public boolean supportsFormat(Format f) {
      return getFormatSupport(f) != SINK_FORMAT_UNSUPPORTED;
    }

    @Override public int getFormatSupport(Format f) {
      if (!fits(f)) return super.getFormatSupport(f);
      int base = super.getFormatSupport(f.buildUpon().setPcmEncoding(C.ENCODING_PCM_16BIT).build());
      return base == SINK_FORMAT_UNSUPPORTED ? base
          : f.pcmEncoding == C.ENCODING_PCM_FLOAT ? SINK_FORMAT_SUPPORTED_DIRECTLY
          : SINK_FORMAT_SUPPORTED_WITH_TRANSCODING;
    }

    @Override public void configure(Format f, int size, int[] outputChannels)
        throws ConfigurationException {
      source = f;
      wanted = size;
      map = outputChannels;
      packed = fits(f);
      given = null;
      tone.packed = packed;
      tone.floatOutput = packed && opens(f.sampleRate, map == null ? f.channelCount : map.length);
      if (!packed) {
        super.configure(f, size, map);
        return;
      }
      int[] pairs = null;
      if (map != null) {
        pairs = new int[map.length * 2];
        for (int i = 0; i < pairs.length; i++) pairs[i] = map[i / 2] * 2 + i % 2;
      }
      super.configure(halves(f), size, pairs);
    }

    private final Set<String> refused = new HashSet<>();

    /** Whether the device takes float sound at this rate and channel count. */
    private boolean opens(int rate, int channels) {
      return !refused.contains(rate + "/" + channels) && floatOutput(rate, channels);
    }

    @Override public boolean handleBuffer(ByteBuffer b, long time, int units)
        throws InitializationException, WriteException {
      ByteBuffer pass = b;
      if (packed && source.pcmEncoding != C.ENCODING_PCM_FLOAT) {
        if (given == null) given = widen(b);
        pass = given;
      }
      boolean done;
      try {
        done = super.handleBuffer(pass, time, units);
      } catch (InitializationException e) {
        if (!packed || !tone.floatOutput) throw e;
        android.util.Log.w("CoolPlayer", "Float output refused, using 16-bit", e);
        refused.add(source.sampleRate + "/" + (map == null ? source.channelCount : map.length));
        try {
          super.flush();
          configure(source, wanted, map);
        } catch (ConfigurationException again) {
          throw e;
        }
        return false;
      }
      if (done && pass != b) {
        b.position(b.limit());
        given = null;
      }
      return done;
    }

    private ByteBuffer widen(ByteBuffer in) {
      int bytes = Util.getByteDepth(source.pcmEncoding), count = in.remaining() / bytes;
      if (store.capacity() < count * 4)
        store = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.LITTLE_ENDIAN);
      store.clear();
      SoundPath.widen(in.duplicate().order(ByteOrder.LITTLE_ENDIAN), source.pcmEncoding, count, store);
      store.flip();
      return store;
    }

    @Override public void flush() {
      given = null;
      super.flush();
    }

    @Override public void reset() {
      given = null;
      super.reset();
    }
  }

  static boolean floatOutput(int rate, int channels) {
    try {
      return AudioTrack.getMinBufferSize(rate, Util.getAudioTrackChannelConfig(channels),
          AudioFormat.ENCODING_PCM_FLOAT) > 0;
    } catch (RuntimeException e) {
      return false;
    }
  }

  /** 24-bit samples fit a float exactly. */
  static void widen(ByteBuffer in, int encoding, int count, ByteBuffer out) {
    for (int i = 0; i < count; i++)
      switch (encoding) {
        case C.ENCODING_PCM_24BIT:
          out.putFloat(((in.get() & 255) << 8 | (in.get() & 255) << 16 | in.get() << 24) / 2147483648f);
          break;
        case C.ENCODING_PCM_24BIT_BIG_ENDIAN:
          out.putFloat((in.get() << 24 | (in.get() & 255) << 16 | (in.get() & 255) << 8) / 2147483648f);
          break;
        case C.ENCODING_PCM_32BIT:
          out.putFloat(in.getInt() / 2147483648f);
          break;
        case C.ENCODING_PCM_32BIT_BIG_ENDIAN:
          out.putFloat(Integer.reverseBytes(in.getInt()) / 2147483648f);
          break;
        default:
          throw new IllegalArgumentException();
      }
  }

  /** What this song should sound like on this output at this hour. */
  static void tune(ToneProcessor tone, Context c, Library.Track t, String device) {
    SharedPreferences s = c.getSharedPreferences("settings", 0);
    boolean bands = s.getBoolean("advancedEq", false);
    tone.config = SoundLab.active(s, t, device, Calendar.getInstance().get(Calendar.HOUR_OF_DAY));
    tone.next = new ToneProcessor.Settings(
        bands ? ToneProcessor.profile(s, device) : new ToneProcessor.Profile(),
        Signal.gain(c, t), SoundLab.bass(s));
  }
}
