package com.coolplayer.android;

import android.content.*;
import android.net.Uri;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local mono downsample for analysis and rehearsal copies. */
final class Melody implements AudioExport.Sink {
  static final int HZ = 16000;
  final short[] pcm;
  int rate, channels, phase, count, bucket, sum;

  Melody(int seconds) {
    pcm = new short[HZ * seconds];
  }

  public void open(int hz, int ch) {
    rate = hz;
    channels = ch;
  }

  public void samples(ByteBuffer buf) {
    while (buf.remaining() >= channels * 2) {
      int value = buf.getShort();
      if (channels == 2) value = (value + buf.getShort()) / 2;
      sum += value;
      bucket++;
      phase += HZ;
      while (phase >= rate) {
        if (count < pcm.length) pcm[count++] = (short) (bucket > 0 ? sum / bucket : value);
        sum = bucket = 0;
        phase -= rate;
      }
    }
  }

  public void finish() {}

  static Melody decode(Context c, Uri uri, long from, int seconds, AtomicBoolean stop)
      throws Exception {
    Melody m = new Melody(seconds);
    AudioExport.decode(c, uri, from, from + 1000L * seconds, m, stop, n -> {});
    if (m.count < 640) throw new IOException();
    return m;
  }

  // Normalized autocorrelation at 8 kHz. Use the first strong local peak to reduce octave errors.
  static double pitch(short[] samples, int offset) {
    double energy = 0, mean = 0;
    for (int i = 0; i < 320; i++) mean += samples[offset + i * 2];
    mean /= 320;
    for (int i = 0; i < 320; i++) {
      double x = samples[offset + i * 2] - mean;
      energy += x * x;
    }
    if (energy < 320 * 80 * 80) return 0;
    double[] corr = new double[104];
    double best = 0;
    for (int lag = 7; lag <= 102; lag++) {
      double ab = 0, aa = 0, bb = 0;
      for (int i = 0; i < 320 - lag; i++) {
        double a = samples[offset + i * 2] - mean, b = samples[offset + (i + lag) * 2] - mean;
        aa += a * a;
        bb += b * b;
        ab += a * b;
      }
      corr[lag] = ab / Math.sqrt(aa * bb + 1);
      if (lag >= 8 && lag <= 101) best = Math.max(best, corr[lag]);
    }
    if (best < .58) return 0;
    for (int i = 8; i <= 101; i++)
      if (corr[i] > corr[i - 1] && corr[i] >= corr[i + 1] && corr[i] >= best * .9) {
        double d = corr[i - 1] + corr[i + 1] - 2 * corr[i];
        double lag = i + (Math.abs(d) < 1e-8 ? 0 : .5 * (corr[i - 1] - corr[i + 1]) / d);
        return 8000 / lag;
      }
    return 0;
  }

  static double note(double hz) {
    return 69 + 12 * Math.log(hz / 440) / Math.log(2);
  }

  int[] notes(AtomicBoolean stop) throws IOException {
    int[] v = new int[count / 1600];
    for (int i = 0; i < v.length; i++) {
      AudioExport.check(stop);
      double freq = pitch(pcm, i * 1600);
      if (freq > 0) v[i] = (int) Math.round(note(freq));
    }
    return v;
  }

  static int[] contour(int[] notes) {
    int[] out = new int[notes.length];
    int n = 0, prev = 0;
    for (int i = 1; i < notes.length; i++) {
      int k = notes[i];
      if (k <= 0 || Math.abs(k - notes[i - 1]) > 1) continue;
      if (prev != 0 && k != prev) {
        int delta = k - prev;
        if (Math.abs(delta) <= 12) out[n++] = delta;
      }
      prev = k;
    }
    return Arrays.copyOf(out, n);
  }

  // Subsequence edit distance over pitch intervals is independent of key and tolerates skipped
  // notes.
  static double distance(int[] q, int[] song) {
    if (q.length < 3 || song.length < 3) return Double.POSITIVE_INFINITY;
    double[] row = new double[song.length + 1];
    for (int i = 0; i < q.length; i++) {
      double diag = row[0];
      row[0] = i + 1;
      for (int j = 1; j < row.length; j++) {
        double old = row[j];
        row[j] =
            Math.min(
                1 + Math.min(old, row[j - 1]),
                diag + Math.min(1.5, Math.abs(q[i] - song[j - 1]) * .4));
        diag = old;
      }
    }
    double best = q.length;
    for (double x : row) best = Math.min(best, x);
    return best / q.length;
  }

  static void search(Studio s, Uri input) {
    search(s, input, null);
  }

  static void search(Studio s, Uri input, File temporary) {
    MainActivity a = s.a;
    List<Track> tracks = new ArrayList<>(a.library.tracks);
    AtomicBoolean stop = new AtomicBoolean();
    TextView msg = a.text("허밍 음정 추출 중", 16, a.ink);
    SheetDialog d =
        new SheetDialog.Builder(a)
            .setTitle("허밍 검색 · 곡별 첫 90초")
            .setView(msg)
            .setNegativeButton("중지", (x, w) -> stop.set(true))
            .show();
    d.setOnCancelListener(x -> stop.set(true));
    d.setOnDismissListener(x -> stop.set(true));
    a.io.execute(
        () -> {
          Map<String, Double> scores = new HashMap<>();
          try {
            int[] q = contour(decode(a, input, 0, 20, stop).notes(stop));
            if (temporary != null) temporary.delete();
            if (q.length < 3) throw new IOException();
            File cache = new File(a.getCacheDir(), "melody");
            cache.mkdirs();
            for (int i = 0; i < tracks.size() && !stop.get(); i++) {
              Track t = tracks.get(i);
              if (t.missing) continue;
              String text = (i + 1) + " / " + tracks.size() + " · " + t.title;
              a.organizer.ui(() -> msg.setText(text));
              try {
                String signature =
                    t.id
                        + "|"
                        + t.uri
                        + "|"
                        + t.startMs
                        + "|"
                        + t.duration
                        + "|"
                        + t.fileStamp
                        + "|"
                        + t.fingerprint;
                File f =
                    new File(
                        cache,
                        UUID.nameUUIDFromBytes(
                                signature.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                            .toString());
                int[] pattern;
                if (f.isFile() && f.length() <= 900) {
                  byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
                  pattern = new int[data.length];
                  for (int j = 0; j < pattern.length; j++) pattern[j] = data[j];
                } else {
                  int seconds = t.duration > 0 ? (int) Math.min(90, (t.duration + 999) / 1000) : 90;
                  pattern =
                      contour(decode(a, Uri.parse(t.uri), t.startMs, seconds, stop).notes(stop));
                  byte[] data = new byte[pattern.length];
                  for (int j = 0; j < data.length; j++) data[j] = (byte) pattern[j];
                  java.nio.file.Files.write(f.toPath(), data);
                }
                double loss = distance(q, pattern);
                if (loss < .65) scores.put(t.id, loss);
              } catch (Exception ignored) {
              }
            }
            tracks.removeIf(t -> !scores.containsKey(t.id));
            tracks.sort(Comparator.comparingDouble(t -> scores.get(t.id)));
            a.organizer.ui(
                () -> {
                  if (!stop.get())
                    s.preview("허밍과 유사한 곡 · 추정", tracks.subList(0, Math.min(20, tracks.size())));
                });
          } catch (Exception e) {
            if (!stop.get()) a.toast("음 높이가 바뀌는 선율을 5초 이상 녹음하세요");
          } finally {
            if (temporary != null) temporary.delete();
            a.organizer.ui(d::dismiss);
          }
        });
  }
}
