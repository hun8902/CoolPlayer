package com.coolplayer.android;

import android.content.*;
import android.media.*;
import android.net.Uri;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.nio.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Remux a whole local video and AAC audio only. Times are relative to the selected audio clip. */
final class Replacement {
  static void start(MainActivity a, Track video) {
    if (video.clip()) {
      a.toast("원본 영상에서 내보내세요");
      return;
    }
    Track audio = a.library.find(a.studio.get("alt." + video.id));
    if (audio == null) {
      a.toast("대체 음원을 먼저 선택하세요");
      return;
    }
    int delay = VideoLab.delay(a.studio.get("delay." + video.id));
    if (delay >= audio.duration || -delay >= video.duration) {
      a.toast("두 트랙의 재생 구간이 겹치지 않습니다");
      return;
    }
    a.studio.confirm(
        "새 MP4 만들기",
        video.title
            + "\n"
            + audio.title
            + " · "
            + delay
            + " ms\n"
            + a.tr("영상은 복사하고 소리는 AAC로 변환합니다. 화면 확대와 회전은 반영하지 않습니다."),
        () -> {
          SharedPreferences p = ExportService.state(a);
          if (ExportService.busy || p.contains("source")) {
            a.media.exportStatus();
            return;
          }
          p.edit()
              .clear()
              .putString("source", video.id)
              .putString("uri", video.uri)
              .putString("title", video.title + "-mix")
              .putBoolean("full", true)
              .putString("mode", "AAC")
              .putString("alternate", audio.id)
              .putString("altUri", audio.uri)
              .putInt("delay", delay)
              .apply();
          ExportService.start(a, null);
          a.media.watch(true);
        });
  }

  static void render(
      Context c,
      Track video,
      Track audio,
      int delay,
      File file,
      AtomicBoolean stop,
      AudioExport.Progress progress)
      throws Exception {
    if (video.clip() || audio == null || video.duration <= 0)
      throw new IOException("원본과 음원을 확인하세요");
    File temp = File.createTempFile("studio-mix-", ".m4a", c.getCacheDir());
    try {
      long from = audio.startMs + Math.max(0, delay),
          to = audio.startMs + Math.min(audio.duration, video.duration + delay);
      AudioExport.export(
          c,
          Uri.parse(audio.uri),
          from,
          to,
          AudioExport.Mode.AAC,
          temp,
          stop,
          v -> progress.update(v / 2));
      MediaExtractor picture = new MediaExtractor(), sound = new MediaExtractor();
      MediaMuxer mux = null;
      try {
        picture.setDataSource(c, Uri.parse(video.uri), null);
        sound.setDataSource(temp.getAbsolutePath());
        MediaFormat v = select(picture, "video/"), m = select(sound, "audio/");
        mux = new MediaMuxer(file.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        if (v.containsKey(MediaFormat.KEY_ROTATION))
          mux.setOrientationHint(v.getInteger(MediaFormat.KEY_ROTATION));
        int vi = mux.addTrack(v), ai = mux.addTrack(m);
        mux.start();
        ByteBuffer data = ByteBuffer.allocateDirect(8 * 1024 * 1024);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long v0 = picture.getSampleTime(),
            a0 = sound.getSampleTime(),
            offset = Math.max(0, -delay) * 1000L;
        if (v0 < 0 || a0 < 0) throw new IOException("빈 트랙입니다");
        int last = 49;
        while (true) {
          AudioExport.check(stop);
          long vt = picture.getSampleTime(), at = sound.getSampleTime();
          if (vt < 0 && at < 0) break;
          boolean useVideo = at < 0 || vt >= 0 && vt - v0 <= at - a0 + offset;
          MediaExtractor x = useVideo ? picture : sound;
          long time = useVideo ? vt - v0 : at - a0 + offset;
          if ((x.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0)
            throw new IOException("지원하지 않는 트랙입니다");
          if (android.os.Build.VERSION.SDK_INT >= 28 && x.getSampleSize() > data.capacity())
            throw new IOException("영상 프레임이 너무 큽니다");
          data.clear();
          int size = x.readSampleData(data, 0);
          if (size <= 0) throw new IOException("패킷을 읽지 못했습니다");
          if (useVideo || time < video.duration * 1000) {
            info.set(
                0,
                size,
                Math.max(0, time),
                (x.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME
                    : 0);
            mux.writeSampleData(useVideo ? vi : ai, data, info);
          }
          int percent = (int) Math.min(99, 50 + Math.max(0, time) / 20 / video.duration);
          if (percent > last) {
            last = percent;
            progress.update(percent);
          }
          x.advance();
        }
        mux.stop();
      } finally {
        picture.release();
        sound.release();
        if (mux != null) mux.release();
      }
    } finally {
      temp.delete();
    }
  }

  static MediaFormat select(MediaExtractor x, String prefix) throws IOException {
    for (int j = 0; j < x.getTrackCount(); j++) {
      MediaFormat f = x.getTrackFormat(j);
      if (f.getString(MediaFormat.KEY_MIME).startsWith(prefix)) {
        x.selectTrack(j);
        return f;
      }
    }
    throw new IOException("트랙을 찾을 수 없습니다");
  }
}
