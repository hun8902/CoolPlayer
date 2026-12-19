package com.coolplayer.android;

import android.media.*;
import android.net.Uri;
import android.widget.TextView;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

@androidx.annotation.RequiresApi(34)
final class UsbOutput implements AudioExport.Sink {
  final MainActivity a;
  final AudioManager manager;
  final AudioDeviceInfo device;
  final AudioAttributes attrs =
      new AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_MEDIA)
          .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
          .build();
  final AtomicBoolean stop = new AtomicBoolean();
  final AudioFocusRequest focus =
      new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
          .setAudioAttributes(attrs)
          .setOnAudioFocusChangeListener(
              x -> {
                if (x < 0) stop.set(true);
              })
          .build();
  AudioTrack track;
  AudioMixerAttributes previous, selected;
  boolean applied;
  SheetDialog d;
  TextView status;
  long written;
  int stride;

  UsbOutput(MainActivity a, AudioDeviceInfo device) {
    this.a = a;
    this.device = device;
    manager = a.getSystemService(AudioManager.class);
  }

  static void show(Studio s, Library.Track song) {
    MainActivity a = s.a;
    List<AudioDeviceInfo> devices = new ArrayList<>();
    for (AudioDeviceInfo device :
        a.getSystemService(AudioManager.class).getDevices(AudioManager.GET_DEVICES_OUTPUTS))
      if (device.getType() == AudioDeviceInfo.TYPE_USB_DEVICE
          || device.getType() == AudioDeviceInfo.TYPE_USB_HEADSET
          || device.getType() == AudioDeviceInfo.TYPE_USB_ACCESSORY) devices.add(device);
    if (devices.isEmpty()) {
      a.toast("연결된 USB DAC가 없습니다");
      return;
    }
    s.menu(
        "USB DAC 선택",
        devices.stream().map(x -> x.getProductName().toString()).toArray(String[]::new),
        i ->
            s.confirm(
                "DAC의 물리 음량을 낮추세요",
                "Android 비트 퍼펙트 경로로 디코딩된 16비트 PCM을 보냅니다. 시스템 음량과 앱 EQ가 적용되지 않을 수 있습니다. 이 곡만 재생합니다.",
                () -> {
                  if (s.usb != null || !a.visibleScreen) return;
                  s.usb = new UsbOutput(a, devices.get(i));
                  s.usb.start(song.copy());
                }));
  }

  void start(Library.Track song) {
    if (a.player != null) a.player.pause();
    status = a.text("지원 형식 확인 중", 16, a.ink);
    d =
        new SheetDialog.Builder(a)
            .setTitle(song.title)
            .setView(status)
            .setNegativeButton("중지", null)
            .show();
    d.setOnDismissListener(x -> stop.set(true));
    a.io.execute(
        () -> {
          try {
            int[] percent = {-1};
            AudioExport.decode(
                a,
                Uri.parse(song.uri),
                song.startMs,
                song.startMs + (song.duration > 0 ? song.duration : 86400000L),
                this,
                stop,
                p -> {
                  if (p != percent[0]) {
                    percent[0] = p;
                    a.organizer.ui(
                        () ->
                            status.setText(
                                String.format(
                                    Locale.getDefault(),
                                    "%s · %d Hz · %d%%",
                                    device.getProductName(),
                                    selected.getFormat().getSampleRate(),
                                    p)));
                  }
                });
          } catch (Exception e) {
            if (!stop.get()) a.toast("DAC 연결과 16비트 비트 퍼펙트 지원 여부를 확인하세요");
          } finally {
            close();
            a.handler.post(
                () -> {
                  d.dismiss();
                  a.studio.usb = null;
                });
          }
        });
  }

  public void open(int hz, int channels) throws Exception {
    AudioExport.check(stop);
    int mask = channels == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
    stride = channels * 2;
    for (AudioMixerAttributes m : manager.getSupportedMixerAttributes(device)) {
      AudioFormat f = m.getFormat();
      if (m.getMixerBehavior() == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
          && f.getSampleRate() == hz
          && f.getEncoding() == AudioFormat.ENCODING_PCM_16BIT
          && f.getChannelMask() == mask) {
        selected = m;
        break;
      }
    }
    if (selected == null
        || manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
      throw new IOException();
    previous = manager.getPreferredMixerAttributes(attrs, device);
    applied = manager.setPreferredMixerAttributes(attrs, device, selected);
    if (!applied) throw new IOException();
    track =
        new AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(selected.getFormat())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build();
    if (!track.setPreferredDevice(device)) throw new IOException();
    track.addOnRoutingChangedListener(
        (AudioRouting.OnRoutingChangedListener)
            r -> {
              AudioDeviceInfo current = r.getRoutedDevice();
              if (current == null || current.getId() != device.getId()) stop.set(true);
            },
        a.handler);
    track.play();
    for (int n = 0; n < 35 && track.getRoutedDevice() == null; n++) Thread.sleep(10);
    checkRoute();
  }

  void checkRoute() throws IOException {
    AudioDeviceInfo current = track.getRoutedDevice();
    if (current == null
        || current.getId() != device.getId()
        || !selected.equals(manager.getPreferredMixerAttributes(attrs, device)))
      throw new IOException();
  }

  public void samples(ByteBuffer bytes) throws Exception {
    checkRoute();
    while (bytes.hasRemaining()) {
      AudioExport.check(stop);
      int n = track.write(bytes, bytes.remaining(), AudioTrack.WRITE_BLOCKING);
      if (n <= 0) throw new IOException();
      written += n;
    }
  }

  public void finish() throws Exception {
    for (int i = 0;
        i < 300 && Integer.toUnsignedLong(track.getPlaybackHeadPosition()) < written / stride;
        i++) {
      AudioExport.check(stop);
      Thread.sleep(10);
    }
  }

  public void close() {
    if (track != null) {
      track.release();
      track = null;
    }
    if (applied)
      try {
        if (selected.equals(manager.getPreferredMixerAttributes(attrs, device))) {
          if (previous == null) manager.clearPreferredMixerAttributes(attrs, device);
          else manager.setPreferredMixerAttributes(attrs, device, previous);
        }
      } catch (Exception ignored) {
      } finally {
        applied = false;
      }
    manager.abandonAudioFocusRequest(focus);
  }
}
