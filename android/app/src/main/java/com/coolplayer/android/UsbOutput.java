package com.coolplayer.android;

import android.content.*;
import android.media.*;
import android.net.Uri;
import android.os.PowerManager;
import android.widget.*;
import androidx.media3.common.*;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.atomic.*;

/** Plays the queue on a USB DAC without the system mixer. A player of its own: the main one always mixes. */
@androidx.annotation.RequiresApi(34)
final class UsbOutput implements SidePlayback.Owner, TransportBar.Control {
  final AtomicBoolean stop = new AtomicBoolean();
  private final MainActivity a;
  private final AudioManager manager;
  private final AudioDeviceInfo device;
  private final android.media.AudioAttributes attrs = new android.media.AudioAttributes.Builder()
      .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
      .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build();
  private final AudioFocusRequest focus;
  private final List<Track> queue;
  private final int[] places;
  private final int repeat;

  // Requests from the screen to the playing thread
  private final AtomicInteger wanted = new AtomicInteger(-1);
  private final AtomicLong seek = new AtomicLong(-1);
  private volatile boolean paused, lost, interrupted;

  // What the screen shows
  private volatile int index, at, length;
  private volatile String format = "";
  private SheetDialog sheet;
  private TextView status;
  private TransportBar bar;
  private boolean ended;

  static final class Refused extends IOException {
    final String words;
    final boolean last;

    Refused(String words, boolean last) {
      super(words);
      this.words = words;
      this.last = last;
    }
  }

  private UsbOutput(MainActivity a, AudioDeviceInfo device, Track song) {
    this.a = a;
    this.device = device;
    manager = a.getSystemService(AudioManager.class);
    focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attrs)
        .setOnAudioFocusChangeListener(this::focused, a.handler).build();
    queue = new ArrayList<>();
    List<Integer> at = new ArrayList<>();
    Player p = a.player;
    int mode = Player.REPEAT_MODE_OFF;
    if (p != null && !p.getCurrentTimeline().isEmpty()) {
      Timeline line = p.getCurrentTimeline();
      boolean shuffle = p.getShuffleModeEnabled();
      Library catalog = Library.catalog(a);
      for (int i = line.getFirstWindowIndex(shuffle); i != C.INDEX_UNSET && at.size() < line.getWindowCount();
          i = line.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffle)) {
        Track t = catalog.find(p.getMediaItemAt(i).mediaId);
        if (t == null) continue;
        if (t.id.equals(song.id) && (index == 0 || i == p.getCurrentMediaItemIndex())) index = queue.size();
        queue.add(t);
        at.add(i);
      }
      mode = p.getRepeatMode();
    }
    if (queue.isEmpty() || !queue.get(index).id.equals(song.id)) {
      queue.clear();
      at.clear();
      index = 0;
      queue.add(song);
      at.add(-1);
    }
    places = at.stream().mapToInt(i -> i).toArray();
    repeat = mode;
  }

  // Before playing

  private static boolean usb(AudioDeviceInfo d) {
    return d.getType() == AudioDeviceInfo.TYPE_USB_DEVICE || d.getType() == AudioDeviceInfo.TYPE_USB_HEADSET
        || d.getType() == AudioDeviceInfo.TYPE_USB_ACCESSORY;
  }

  private static List<AudioMixerAttributes> exact(AudioManager m, AudioDeviceInfo d) {
    List<AudioMixerAttributes> out = new ArrayList<>();
    for (AudioMixerAttributes x : m.getSupportedMixerAttributes(d))
      if (x.getMixerBehavior() == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT) out.add(x);
    return out;
  }

  static String khz(int rate) {
    return rate % 1000 == 0 ? rate / 1000 + "" : String.format(Locale.ROOT, "%.3f", rate / 1000.0).replaceAll("0+$", "");
  }

  private static String abilities(MainActivity a, List<AudioMixerAttributes> list) {
    TreeSet<Integer> bits = new TreeSet<>();
    int top = 0;
    for (AudioMixerAttributes x : list) {
      AudioFormat f = x.getFormat();
      if (UsbPcm.bytes(f.getEncoding()) == 0 || f.getEncoding() == AudioFormat.ENCODING_PCM_FLOAT) continue;
      bits.add(UsbPcm.bits(f.getEncoding()));
      top = Math.max(top, f.getSampleRate());
    }
    if (bits.isEmpty()) return a.tr("이 기기는 원음 그대로 보내기를 지원하지 않습니다");
    return String.format(a.tr("%s비트, 최대 %skHz"), bits.toString().replaceAll("[\\[\\] ]", "").replace(",", "·"), khz(top));
  }

  static void show(Studio s, Track song) {
    MainActivity a = s.a;
    AudioManager m = a.getSystemService(AudioManager.class);
    if (s.usb != null) return;
    List<AudioDeviceInfo> ready = new ArrayList<>();
    StringBuilder found = new StringBuilder();
    for (AudioDeviceInfo d : m.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
      if (usb(d)) {
        List<AudioMixerAttributes> list = exact(m, d);
        if (!list.isEmpty()) ready.add(d);
        found.append("\n").append(d.getProductName()).append(" · ").append(abilities(a, list));
      }
    String words = a.tr("휴대전화의 소리 섞기를 거치지 않고, 곡의 비트와 주파수를 그대로 DAC에 보냅니다.") + "\n\n"
        + a.tr("필요한 것: Android 14 이상, 이 방식을 지원하는 USB DAC") + "\n"
        + a.tr("적용되지 않는 것: 앱 이퀄라이저와 음량 맞추기, 휴대전화 음량") + "\n\n"
        + a.tr("소리가 갑자기 클 수 있습니다. 재생하기 전에 DAC나 앰프의 음량을 낮춰 주세요.") + "\n\n"
        + (found.length() == 0 ? a.tr("연결된 USB DAC가 없습니다. 연결한 뒤 다시 열어 주세요.") : a.tr("연결된 기기") + found);
    SheetDialog.Builder b = new SheetDialog.Builder(a).setTitle("USB DAC 직접 재생 (실험 기능)").setMessage(words)
        .setNegativeButton("닫기", null);
    if (!ready.isEmpty())
      b.setPositiveButton("음량을 낮췄습니다. 재생", (x, w) -> {
        if (ready.size() == 1) start(s, ready.get(0), song);
        else s.menu("USB DAC 선택", ready.stream().map(d -> d.getProductName().toString()).toArray(String[]::new),
            i -> start(s, ready.get(i), song));
      });
    b.show();
  }

  private static void start(Studio s, AudioDeviceInfo device, Track song) {
    if (s.usb != null || !s.a.visibleScreen) return;
    UsbOutput u = new UsbOutput(s.a, device, song);
    if (u.manager.requestAudioFocus(u.focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
      s.a.toast("다른 앱이 소리를 사용하고 있어 재생할 수 없습니다");
      return;
    }
    if (s.a.player != null) s.a.player.pause();
    s.usb = u;
    u.present();
    new Thread(u::run, "usb-dac").start();
    SidePlayback.sync(s.a, u);
  }

  // The screen

  private void present() {
    LinearLayout box = a.column();
    TextView name = a.text(device.getProductName().toString(), 13, a.muted);
    box.addView(name);
    status = a.text("지원 형식 확인 중", 20, a.ink);
    status.setPadding(0, a.dp(6), 0, a.dp(14));
    status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
    box.addView(status);
    bar = new TransportBar(a, this);
    box.addView(bar.view);
    TextView note = a.text("음량은 DAC나 앰프에서 조절해 주세요. 앱 이퀄라이저와 휴대전화 음량은 적용되지 않습니다.", 12, a.muted);
    note.setPadding(0, a.dp(14), 0, 0);
    box.addView(note);
    sheet = new SheetDialog.Builder(a).setTitle("USB DAC 직접 재생 (실험 기능)").setView(box)
        .setNegativeButton("재생 끝내기", null).show();
    sheet.setOnDismissListener(x -> stop.set(true));
    draw();
  }

  private final Runnable tick = this::draw;

  private void draw() {
    a.handler.removeCallbacks(tick);
    if (ended || a.destroyed) return;
    if (a.visibleScreen) {
      Track t = queue.get(index);
      bar.title.setText(t.title + " · " + t.artist);
      if (!format.isEmpty() && !format.contentEquals(status.getText())) status.setText(format);
      bar.show(!paused, at, length);
    }
    a.handler.postDelayed(tick, a.visibleScreen ? 300 : 2000);
  }

  private void focused(int change) {
    if (change == AudioManager.AUDIOFOCUS_GAIN) {
      if (interrupted && paused) toggle();
      interrupted = false;
    } else if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
      interrupted = change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT && (interrupted || !paused);
      paused = true;
      draw();
      SidePlayback.sync(a, this);
    }
  }

  @Override public void toggle() {
    if (ended) return;
    if (paused) {
      if (a.player != null) a.player.pause();
      if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
        a.toast("다른 앱이 소리를 사용하고 있어 재생할 수 없습니다");
        return;
      }
    }
    interrupted = false;
    paused = !paused;
    draw();
    SidePlayback.sync(a, this);
  }

  @Override public void step(int by) {
    if (by < 0 && at > 3000) {
      seek(0);
      return;
    }
    int next = index + by;
    if (repeat == Player.REPEAT_MODE_ALL) next = Math.floorMod(next, queue.size());
    if (next < 0) seek(0);
    else if (next >= queue.size()) a.toast("마지막 곡입니다");
    else wanted.set(next);
  }

  @Override public void seek(int ms) { seek.set(Math.max(0, ms)); }

  @Override public boolean over() { return ended; }

  @Override public boolean playing() { return !ended && !paused; }

  @Override public void end() { stop.set(true); }

  @Override public String notice() { return "USB DAC로 재생하는 중"; }

  @Override public String ending() { return "재생 끝내기"; }

  // The playing thread. Everything below belongs to it.

  private AudioTrack track;
  private AudioMixerAttributes previous, selected;
  private boolean applied;
  private int rate, encoding, channels, lastHead;
  private long written, heard, mark, checked, unrouted;
  private long markMs;

  private void run() {
    PowerManager.WakeLock awake = a.getSystemService(PowerManager.class)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "coolplayer:usb-dac");
    BroadcastReceiver noisy = new BroadcastReceiver() {
      @Override public void onReceive(Context c, Intent i) {
        if (!stop.get() && Arrays.stream(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
            .noneMatch(d -> d.getId() == device.getId())) lost = true;
      }
    };
    a.registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), Context.RECEIVER_NOT_EXPORTED);
    awake.acquire(6 * 60 * 60_000L);
    String problem = null;
    int refused = 0;
    try {
      while (!stop.get()) {
        int song = index;
        String wrong = null;
        try {
          play(queue.get(song));
          refused = 0;
        } catch (InterruptedIOException e) {
          break;
        } catch (Refused e) {
          wrong = e.words;
          if (e.last) {
            problem = wrong;
            break;
          }
        } catch (Exception e) {
          android.util.Log.w("CoolPlayer", "USB playback failed: " + e.getClass().getSimpleName());
          wrong = lost ? null : a.tr("이 곡은 열 수 없습니다");
        }
        if (lost) {
          problem = a.tr("DAC 연결이 끊겨 재생을 멈췄습니다");
          break;
        }
        int next = wanted.getAndSet(-1);
        if (next >= 0) empty();
        else {
          next = wrong == null && repeat == Player.REPEAT_MODE_ONE ? song : song + 1;
          if (next >= queue.size() && repeat == Player.REPEAT_MODE_ALL) next = 0;
        }
        if (wrong != null && (++refused >= queue.size() || next >= queue.size())) {
          problem = wrong;
          break;
        }
        if (wrong != null) a.toast(queue.get(song).title + "\n" + wrong);
        if (next >= queue.size()) {
          drain();
          break;
        }
        seek.set(-1);
        index = next;
        at = 0;
      }
    } catch (Exception stopped) {
      // Stopped while the last sounds were playing.
    } finally {
      close();
      a.unregisterReceiver(noisy);
      if (awake.isHeld()) awake.release();
      manager.abandonAudioFocusRequest(focus);
    }
    String words = problem;
    a.runOnUiThread(() -> finished(words));
  }

  private void finished(String problem) {
    ended = true;
    a.studio.usb = null;
    SidePlayback.sync(a, this);
    if (a.destroyed) return;
    if (sheet.isShowing()) sheet.dismiss();
    if (problem != null) a.toast(problem);
    // The main player goes on where the DAC stopped.
    int place = places[index];
    if (a.player != null && place >= 0 && place < a.player.getMediaItemCount() && !a.player.isPlaying()
        && a.player.getMediaItemAt(place).mediaId.equals(queue.get(index).id)) a.player.seekTo(place, at);
  }

  private static int number(MediaFormat f, String key, int other) { return f.containsKey(key) ? f.getInteger(key) : other; }

  private void play(Track t) throws Exception {
    MediaExtractor x = new MediaExtractor();
    MediaCodec codec = null;
    try {
      MediaFormat in = AudioExport.select(a, Uri.parse(t.uri), x), out = in;
      String mime = in.getString(MediaFormat.KEY_MIME);
      boolean raw = MediaFormat.MIMETYPE_AUDIO_RAW.equals(mime);
      int bits = Math.max(16, Math.max(t.bitDepth, number(in, "bits-per-sample", 0)));
      long base = t.startMs * 1000, end = t.clip() ? base + t.duration * 1000 : Long.MAX_VALUE;
      length = (int) (t.duration > 0 ? t.duration : in.containsKey(MediaFormat.KEY_DURATION) ? in.getLong(MediaFormat.KEY_DURATION) / 1000 : 0);
      if (!raw) {
        // Without this a decoder cuts 24-bit music down to 16 bits.
        if (bits > 16) in.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT);
        codec = MediaCodec.createDecoderByType(mime);
        codec.configure(in, null, null, 0);
        codec.start();
      }
      ByteBuffer block = raw ? ByteBuffer.allocateDirect(Math.max(1 << 18, number(in, MediaFormat.KEY_MAX_INPUT_SIZE, 0))) : null;
      MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
      long target = base;
      if (target > 0) x.seekTo(target, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      boolean sent = false, fresh = true;
      int stalls = 0;
      while (true) {
        AudioExport.check(stop);
        if (lost || wanted.get() >= 0) return;
        long to = seek.getAndSet(-1);
        if (to >= 0) {
          target = base + to * 1000;
          x.seekTo(target, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
          if (codec != null) codec.flush();
          sent = false;
          empty();
          begin(to);
          continue;
        }
        if (paused) {
          idle();
          continue;
        }
        if (raw) {
          block.clear();
          int size = x.readSampleData(block, 0);
          long time = x.getSampleTime();
          if (size < 0 || time >= end) return;
          block.position(0).limit(size);
          if (fresh) {
            open(in, bits);
            begin((target - base) / 1000);
            fresh = false;
          }
          send(in, block, time, target, end);
          x.advance();
          continue;
        }
        if (!sent) {
          int i = codec.dequeueInputBuffer(2000);
          if (i >= 0) {
            if (x.getSampleTrackIndex() >= 0 && (x.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0)
              throw new Refused(a.tr("보호된 곡이라 재생할 수 없습니다"), false);
            int size = x.getSampleTime() >= end ? -1 : x.readSampleData(codec.getInputBuffer(i), 0);
            sent = size < 0;
            codec.queueInputBuffer(i, 0, Math.max(0, size), sent ? 0 : x.getSampleTime(),
                sent ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
            if (!sent) x.advance();
          }
        }
        int n = codec.dequeueOutputBuffer(info, 2000);
        if (n == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) out = codec.getOutputFormat();
        if (n < 0) {
          if (++stalls > 4000) throw new IOException("Decoder stopped answering");
          continue;
        }
        stalls = 0;
        try {
          if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
            if (fresh) {
              out = codec.getOutputFormat(n);
              open(out, bits);
              begin((target - base) / 1000);
              fresh = false;
            }
            ByteBuffer b = codec.getOutputBuffer(n);
            b.position(info.offset).limit(info.offset + info.size);
            send(out, b, info.presentationTimeUs, target, end);
          }
        } finally {
          codec.releaseOutputBuffer(n, false);
        }
        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
          if (fresh) throw new IOException("No sound in this file");
          return;
        }
      }
    } finally {
      x.release();
      if (codec != null) codec.release();
    }
  }

  private void open(MediaFormat f, int bits) throws Exception {
    int hz = f.getInteger(MediaFormat.KEY_SAMPLE_RATE), ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
    int from = number(f, MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
    if (UsbPcm.bytes(from) == 0 || ch < 1 || ch > 8) throw new Refused(a.tr("이 곡의 형식은 DAC로 보낼 수 없습니다"), false);
    List<AudioMixerAttributes> able = exact(manager, device);
    List<int[]> formats = new ArrayList<>();
    for (AudioMixerAttributes m : able)
      formats.add(new int[] {m.getFormat().getSampleRate(), m.getFormat().getEncoding(), m.getFormat().getChannelCount()});
    int pick = UsbPcm.pick(formats, hz, ch, Math.min(bits, UsbPcm.bits(from)));
    if (pick < 0) throw new Refused(String.format(a.tr("이 DAC는 %skHz를 지원하지 않아 건너뜁니다"), khz(hz)), false);
    AudioMixerAttributes next = able.get(pick);
    int[] to = formats.get(pick);
    int kept = Math.min(bits, Math.min(UsbPcm.bits(from), UsbPcm.bits(to[1])));
    format = String.format(a.tr("%d비트 / %skHz"), UsbPcm.bits(to[1]), khz(hz))
        + (kept < bits ? "\n" + String.format(a.tr("원본 %d비트를 %d비트로 줄여 보냅니다"), bits, kept) : "")
        + (ch > 2 ? "\n" + a.tr("여러 채널을 스테레오로 합쳐 보냅니다") : "");
    if (track != null && next.equals(selected)) return;
    if (track != null) drain();
    release();
    if (previous == null && !applied) previous = manager.getPreferredMixerAttributes(attrs, device);
    if (!manager.setPreferredMixerAttributes(attrs, device, next))
      throw new Refused(a.tr("DAC를 사용할 수 없습니다. 다른 앱을 닫고 DAC를 다시 연결해 주세요"), true);
    applied = true;
    selected = next;
    rate = hz;
    encoding = to[1];
    channels = to[2];
    AudioFormat sending = next.getFormat();
    int half = rate / 2 * channels * UsbPcm.bytes(encoding);
    try {
      track = new AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(sending)
          .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(half).build();
    } catch (UnsupportedOperationException | IllegalArgumentException e) {
      throw new Refused(a.tr("DAC를 사용할 수 없습니다. 다른 앱을 닫고 DAC를 다시 연결해 주세요"), true);
    }
    if (!track.setPreferredDevice(device))
      throw new Refused(a.tr("DAC를 사용할 수 없습니다. 다른 앱을 닫고 DAC를 다시 연결해 주세요"), true);
    track.addOnRoutingChangedListener((AudioRouting.OnRoutingChangedListener) r -> {
      AudioDeviceInfo now = r.getRoutedDevice();
      if (now != null && now.getId() != device.getId()) lost = true;
    }, a.handler);
    track.play();
    unrouted = 0;
    checked = 0;
  }

  /** The next sample written belongs to this position of the song. */
  private void begin(long ms) {
    mark = track == null ? 0 : written;
    markMs = ms;
    at = (int) ms;
  }

  private void measure() {
    if (track == null) return;
    int head = track.getPlaybackHeadPosition(), moved = head - lastHead;
    if (moved > 0) {
      heard += moved;
      lastHead = head;
    }
    long ms = markMs + Math.max(0, heard - mark) * 1000 / rate;
    at = (int) (length > 0 ? Math.min(length, ms) : ms);
  }

  private void verify() throws IOException {
    long now = android.os.SystemClock.elapsedRealtime();
    if (now - checked < 1000) return;
    checked = now;
    AudioDeviceInfo to = track.getRoutedDevice();
    if (to == null) {
      if (unrouted == 0) unrouted = now;
      else if (now - unrouted > 2500) lost = true;
      return;
    }
    unrouted = 0;
    if (to.getId() != device.getId()) lost = true;
    else if (!selected.equals(manager.getPreferredMixerAttributes(attrs, device)))
      throw new Refused(a.tr("다른 앱이 DAC 설정을 바꿔 재생을 멈췄습니다"), true);
  }

  private void send(MediaFormat f, ByteBuffer b, long time, long target, long end) throws Exception {
    int from = number(f, MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
    int ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), hz = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
    if (hz != rate) throw new IOException("The format changed inside the file");
    int stride = ch * UsbPcm.bytes(from), frames = b.remaining() / stride, start = b.position();
    long skip = Math.max(0, (target - time) * hz / 1_000_000), most = end == Long.MAX_VALUE ? frames : Math.max(0, (end - time) * hz / 1_000_000);
    int first = (int) Math.min(frames, skip), last = (int) Math.min(frames, most);
    if (last <= first) return;
    b.limit(start + last * stride).position(start + first * stride);
    ByteBuffer pcm = from == encoding && ch == channels ? b : UsbPcm.convert(b, from, ch, encoding, channels);
    int size = channels * UsbPcm.bytes(encoding);
    while (pcm.hasRemaining()) {
      AudioExport.check(stop);
      if (lost || wanted.get() >= 0 || seek.get() >= 0) return;
      if (paused) {
        idle();
        continue;
      }
      int n = track.write(pcm, pcm.remaining(), AudioTrack.WRITE_NON_BLOCKING);
      if (n < 0) {
        lost = true;
        return;
      }
      written += n / size;
      measure();
      verify();
      if (n == 0) Thread.sleep(8);
    }
  }

  private void idle() throws Exception {
    if (track != null) track.pause();
    while (paused && !lost && wanted.get() < 0 && seek.get() < 0) {
      AudioExport.check(stop);
      Thread.sleep(20);
    }
    if (!paused && track != null) {
      unrouted = 0;
      track.play();
    }
  }

  /** Throws away what has not been heard yet. */
  private void empty() {
    if (track == null) return;
    track.pause();
    track.flush();
    written = heard = 0;
    lastHead = 0;
    if (!paused) track.play();
  }

  /** Lets the end of a song be heard before the DAC changes its format. */
  private void drain() throws Exception {
    long since = android.os.SystemClock.elapsedRealtime(), before = heard;
    while (track != null && heard < written && !lost && wanted.get() < 0 && seek.get() < 0) {
      AudioExport.check(stop);
      if (paused) idle();
      measure();
      long now = android.os.SystemClock.elapsedRealtime();
      if (heard != before || paused) {
        before = heard;
        since = now;
      } else if (now - since > 1500) return;
      Thread.sleep(10);
    }
  }

  private void release() {
    if (track != null) track.release();
    track = null;
    written = heard = mark = 0;
    lastHead = 0;
  }

  private void close() {
    release();
    if (!applied) return;
    applied = false;
    try {
      if (!selected.equals(manager.getPreferredMixerAttributes(attrs, device))) return;
      if (previous == null) manager.clearPreferredMixerAttributes(attrs, device);
      else manager.setPreferredMixerAttributes(attrs, device, previous);
    } catch (RuntimeException unplugged) {
      // The setting goes away with the device.
    }
  }
}
