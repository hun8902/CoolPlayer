package com.coolplayer.android;

import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.*;
import org.json.*;

final class Concert implements AudioExport.Sink {
  int rate, channels, window;
  long frames, quiet, last, clips;
  double power, peak, loudest, softest = 1;
  final List<Long> cuts = new ArrayList<>();

  public void open(int hz, int n) {
    rate = hz;
    channels = n;
    window = Math.max(1, hz / 10);
  }

  public void samples(ByteBuffer data) {
    while (data.remaining() >= 2 * channels) {
      for (int j = 0; j < channels; j++) {
        short sample = data.getShort();
        if (sample >= 32766 || sample <= -32766) clips++;
        double v = sample / 32768.;
        power += v * v;
        peak = Math.max(peak, Math.abs(v));
      }
      if (++frames % window == 0) {
        double rms = Math.sqrt(power / window / channels);
        power = 0;
        loudest = Math.max(loudest, rms);
        if (rms > .003) softest = Math.min(softest, rms);
        if (rms < .009) quiet += window;
        else {
          if (quiet >= rate * 1.5 && frames - last >= rate * 12 && cuts.size() < 499) {
            last = frames - window - quiet / 2;
            cuts.add(last * 1000 / rate);
          }
          quiet = 0;
        }
      }
    }
  }

  public void finish() {}

  String result() {
    StringBuilder b = new StringBuilder("00:00 Track 1\n");
    int i = 1;
    for (long at : cuts)
      if (at > 1000 && at + 2000 < frames * 1000 / rate)
        b.append(Chapters.time(at)).append(" Track ").append(++i).append("\n");
    return b.toString();
  }

  static String cue(String source) {
    String title = "", artist = "";
    int files = 0;
    StringBuilder b = new StringBuilder();
    Pattern time = Pattern.compile("INDEX\\s+01\\s+(\\d+):(\\d+):(\\d+)", Pattern.CASE_INSENSITIVE);
    for (String row : source.split("\n")) {
      String line = row.trim(), upper = line.toUpperCase(Locale.ROOT);
      if (upper.startsWith("FILE ") && ++files > 1) throw new IllegalArgumentException();
      if (upper.startsWith("TITLE ")) title = line.substring(6).replace("\"", "").trim();
      if (upper.startsWith("PERFORMER ")) artist = line.substring(10).replace("\"", "").trim();
      Matcher m = time.matcher(line);
      if (m.matches()) {
        long min = Integer.parseInt(m.group(1)),
            sec = Integer.parseInt(m.group(2)),
            part = Integer.parseInt(m.group(3));
        if (sec >= 60 || part >= 75) throw new IllegalArgumentException();
        b.append(Chapters.time(min * 60000 + sec * 1000 + part * 1000 / 75))
            .append(" ")
            .append(artist.isEmpty() ? "" : artist + " - ")
            .append(title.isEmpty() ? "Track" : title)
            .append("\n");
        title = "";
      }
    }
    return b.toString();
  }

  static void show(Studio s, Track t) {
    MainActivity a = s.a;
    s.menu(
        t.title,
        Studio.parts(
            "무음 분할 후보 · 피크 분석|CUE 불러오기 · 단일 원본|저장한 구간을 시간표로 편집|시간표 내보내기|하이라이트 구간 추가|목록 일괄 추출"),
        i -> {
          if (i == 0) {
            Concert scan = new Concert();
            AtomicBoolean cancel = new AtomicBoolean();
            TextView v = a.text("준비 중", 15, a.ink);
            SheetDialog d =
                new SheetDialog.Builder(a)
                    .setTitle("오디오 분석")
                    .setView(v)
                    .setNegativeButton("중지", (x, w) -> cancel.set(true))
                    .show();
            d.setOnCancelListener(x -> cancel.set(true));
            a.io.execute(
                () -> {
                  try {
                    int[] prev = {-1};
                    AudioExport.decode(
                        a,
                        Uri.parse(t.uri),
                        t.startMs,
                        t.startMs + t.duration,
                        scan,
                        cancel,
                        n -> {
                          if (prev[0] != n) {
                            prev[0] = n;
                            a.organizer.ui(
                                () ->
                                    v.setText(
                                        java.text.NumberFormat.getPercentInstance()
                                            .format(n / 100.0)));
                          }
                        });
                    a.organizer.ui(
                        () -> {
                          d.dismiss();
                          if (!cancel.get())
                            s.confirm(
                                "분할 후보 검토",
                                String.format(
                                    Locale.ROOT,
                                    "피크 %.1f dBFS\n포화 후보 %d 샘플\n100 ms 구간 음량 차이 %.1f dB\n무음 경계 %d개",
                                    20 * Math.log10(Math.max(1e-6, scan.peak)),
                                    scan.clips,
                                    20 * Math.log10(Math.max(1, scan.loudest / scan.softest)),
                                    scan.cuts.size()),
                                () -> a.media.split(t, scan.result()));
                        });
                  } catch (Exception e) {
                    a.organizer.ui(
                        () -> {
                          d.dismiss();
                          if (!cancel.get()) a.toast("분석할 수 없는 파일입니다");
                        });
                  }
                });
          }
          if (i == 1)
            s.readText(
                value -> {
                  try {
                    String list = cue(value);
                    if (list.isEmpty()) throw new IllegalArgumentException();
                    a.media.split(t, list);
                  } catch (IllegalArgumentException ex) {
                    a.toast("단일 파일 CUE를 확인하세요");
                  }
                });
          if (i == 2 || i == 3) {
            TreeMap<Long, String> chapter = new TreeMap<>();
            for (Track c : a.library.tracks)
              if (c.uri.equals(t.uri)
                  && c.clip()
                  && c.startMs >= t.startMs
                  && c.endMs <= t.startMs + t.duration) chapter.put(c.startMs - t.startMs, c.title);
            StringBuilder b = new StringBuilder();
            for (Map.Entry<Long, String> e : chapter.entrySet())
              b.append(Chapters.time(e.getKey())).append(" ").append(e.getValue()).append("\n");
            if (i == 2) a.media.split(t, b.toString());
            else if (b.length() > 0) s.writeText(t.title + ".txt", b.toString());
            else a.toast("저장된 구간이 없습니다");
          }
          if (i == 4) {
            long at = a.current() == t && a.player != null ? a.player.getCurrentPosition() : 0;
            s.form(
                "하이라이트",
                Studio.parts("구간명|시작|끝"),
                new String[] {
                  t.title, Chapters.time(at), Chapters.time(Math.min(t.duration, at + 30000))
                },
                vals -> {
                  try {
                    Track clip = Chapters.parse(t, vals[1] + " " + vals[0]).get(0);
                    long end = Chapters.millis(vals[2]);
                    if (end > t.duration || t.startMs + end - clip.startMs < 250)
                      throw new IllegalArgumentException();
                    clip.endMs = t.startMs + end;
                    clip.duration = clip.endMs - clip.startMs;
                    Track song = null;
                    for (Track c : a.library.tracks)
                      if (c.mediaKey().equals(clip.mediaKey())) song = c;
                    if (song == null) {
                      song = clip;
                      a.library.append(song);
                    }
                    a.library
                        .playlists
                        .computeIfAbsent("하이라이트", k -> new ArrayList<>())
                        .add(song.id);
                    s.changed();
                  } catch (Exception ex) {
                    a.toast("구간을 확인하세요");
                  }
                });
          }
          if (i == 5) batch(s);
        });
  }

  static void batch(Studio s) {
    MainActivity a = s.a;
    SharedPreferences p = ExportService.state(a);
    if (ExportService.busy || p.contains("source")) {
      a.media.exportStatus();
      return;
    }
    s.pickList(
        name -> {
          List<Track> songs = a.library.playlist(name);
          if (songs.isEmpty()) return;
          s.menu(
              name + " · " + songs.size() + "곡",
              Studio.parts("AAC|MP3|WAV|FLAC"),
              i -> {
                s.batchIds = new JSONArray(Studio.ids(songs)).toString();
                s.batchMode = AudioExport.Mode.values()[i + 1].name();
                a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 304);
              });
        });
  }

  static void begin(Studio s, Uri uri, int flags) {
    MainActivity a = s.a;
    SharedPreferences p = ExportService.state(a);
    if (s.batchIds == null || p.contains("source") || ExportService.busy) {
      a.toast("목록을 다시 선택하세요");
      return;
    }
    try {
      a.getContentResolver()
          .takePersistableUriPermission(
              uri,
              flags
                  & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                      | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
      p.edit()
          .clear()
          .putString("source", "batch")
          .putString("title", "목록 일괄 추출")
          .putString("batch", s.batchIds)
          .putString("tree", uri.toString())
          .putString("mode", s.batchMode)
          .apply();
      ExportService.start(a, null);
      a.media.watch(true);
    } catch (RuntimeException e) {
      a.toast("저장 권한을 확인하세요");
    }
  }

  static void process(ExportService svc, SharedPreferences p, AtomicBoolean cancel)
      throws Exception {
    Uri tree = Uri.parse(p.getString("tree", ""));
    Uri parent =
        DocumentsContract.buildDocumentUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree));
    JSONArray ids = new JSONArray(p.getString("batch", "[]"));
    ContentResolver cr = svc.getContentResolver();
    AudioExport.Mode mode = AudioExport.Mode.valueOf(p.getString("mode", ""));
    for (int i = p.getInt("index", 0); i < ids.length(); i++) {
      AudioExport.check(cancel);
      Track song = Library.catalog(svc).find(ids.getString(i));
      if (song == null) throw new IOException((i + 1) + "번째 곡 없음");
      Uri uri = Uri.parse(song.uri);
      String ext = AudioExport.extension(svc, uri, mode);
      File tmp = File.createTempFile("audio-", "." + ext, svc.getNoBackupFilesDir());
      int index = i;
      try {
        AudioExport.export(
            svc,
            uri,
            song.startMs,
            song.startMs + song.duration,
            mode,
            tmp,
            cancel,
            progress -> {
              int value = (100 * index + progress) / ids.length();
              if (value > ExportService.progress) {
                ExportService.progress = value;
                try {
                  svc.getSystemService(android.app.NotificationManager.class)
                      .notify(1711, svc.notice((index + 1) + " / " + ids.length()));
                } catch (SecurityException ignored) {
                }
              }
            });
        AudioExport.check(cancel);
        String name =
            String.format(Locale.ROOT, "%03d ", i + 1)
                + song.title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_")
                + "."
                + ext;
        Uri dest =
            DocumentsContract.createDocument(
                cr,
                parent,
                ext.equals("mp3") ? "audio/mpeg" : ext.equals("m4a") ? "audio/mp4" : "audio/" + ext,
                name);
        if (dest == null
            || Library.catalog(svc).byDocument(dest.toString()) != null
            || MusicFiles.key(song.uri).equals(MusicFiles.key(dest.toString())))
          throw new IOException("새 파일을 만들 수 없습니다");
        try {
          MediaPanel.transfer(svc, tmp, dest);
        } catch (Exception e) {
          DocumentsContract.deleteDocument(cr, dest);
          throw e;
        }
        if (!p.edit().putInt("index", i + 1).commit()) throw new IOException("진행 상태 저장 실패");
      } finally {
        tmp.delete();
      }
    }
    p.edit().clear().putInt("batchDone", ids.length()).commit();
  }
}
