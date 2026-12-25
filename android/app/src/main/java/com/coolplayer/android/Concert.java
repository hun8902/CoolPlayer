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

  /** Where each song starts, the first one at zero. */
  List<Long> starts() {
    List<Long> out = new ArrayList<>(Collections.singletonList(0L));
    for (long at : cuts) if (at > 1000 && at + 2000 < frames * 1000 / rate) out.add(at);
    return out;
  }

  static final class CueSheet {
    String album = "", artist = "", text = "";
  }

  static String cue(String source) { return cue(source, "").text; }

  private static String quoted(String line) {
    int from = line.indexOf('"'), to = line.lastIndexOf('"');
    return (from >= 0 && to > from ? line.substring(from + 1, to) : line.replaceFirst("^\\S+\\s+", "")).trim();
  }

  private static String stem(String path) {
    return java.text.Normalizer.normalize(path.replaceFirst("^.*[/\\\\]", "").replaceFirst("\\.[^.]+$", ""),
        java.text.Normalizer.Form.NFC).toLowerCase(Locale.ROOT).trim();
  }

  /**
   * @param file the name of the recording. A sheet for several files is read only for the one with
   *     this name, because each of them counts its time from zero.
   */
  static CueSheet cue(String source, String file) {
    return cue(source, file, "곡 %1$d");
  }

  static CueSheet cue(String source, String file, String numbered) {
    if (source.indexOf('\uFFFD') >= 0)
      throw new IllegalArgumentException("글자가 깨진 CUE 파일입니다. UTF-8로 저장한 파일을 골라 주세요.");
    CueSheet sheet = new CueSheet();
    List<String> files = new ArrayList<>();
    List<StringBuilder> lists = new ArrayList<>();
    String title = "", artist = "";
    boolean track = false;
    int number = 0;
    Pattern time = Pattern.compile("INDEX\\s+0*1\\s+(\\d{1,4}):(\\d{1,2}):(\\d{1,2})", Pattern.CASE_INSENSITIVE);
    for (String row : source.split("\\r\\n|\\r|\\n")) {
      String line = row.replace("\uFEFF", "").trim(), upper = line.toUpperCase(Locale.ROOT);
      if (upper.startsWith("FILE ")) {
        files.add(quoted(line.replaceFirst("(?i)\\s+(WAVE|MP3|AIFF|FLAC|BINARY|MOTOROLA)$", "")));
        lists.add(new StringBuilder());
      } else if (upper.startsWith("TRACK ")) {
        track = true;
        title = artist = "";
      } else if (upper.startsWith("TITLE ")) {
        title = quoted(line);
        if (!track) sheet.album = title;
      } else if (upper.startsWith("PERFORMER ")) {
        artist = quoted(line);
        if (!track) sheet.artist = artist;
      }
      Matcher m = time.matcher(line);
      if (!m.matches()) continue;
      long min = Integer.parseInt(m.group(1)), sec = Integer.parseInt(m.group(2)), part = Integer.parseInt(m.group(3));
      if (sec >= 60 || part >= 75) throw new IllegalArgumentException("CUE 파일의 시간을 읽을 수 없습니다. 다른 CUE 파일을 골라 주세요.");
      if (lists.isEmpty()) lists.add(new StringBuilder());
      number++;
      String who = artist.isEmpty() ? sheet.artist : artist;
      lists.get(lists.size() - 1).append(Chapters.time(min * 60000 + sec * 1000 + part * 1000 / 75)).append(" ")
          .append(who.isEmpty() ? "" : who + " - ").append(title.isEmpty() ? String.format(numbered, number) : title).append("\n");
      title = artist = "";
      track = true;
    }
    int chosen = lists.size() == 1 ? 0 : -1;
    for (int i = 0; i < files.size() && chosen < 0; i++) if (stem(files.get(i)).equals(stem(file))) chosen = i;
    if (lists.isEmpty()) throw new IllegalArgumentException("곡 시간이 들어 있지 않은 파일입니다. CUE 파일이 맞는지 확인해 주세요.");
    if (chosen < 0)
      throw new IllegalArgumentException("음원 파일 여러 개를 가리키는 CUE 파일인데, 그중에 이 음원과 이름이 같은 파일이 없습니다. 음원 하나로 된 앨범의 CUE 파일을 골라 주세요.");
    sheet.text = lists.get(chosen).toString();
    if (sheet.text.isEmpty()) throw new IllegalArgumentException("곡 시간이 들어 있지 않은 파일입니다. CUE 파일이 맞는지 확인해 주세요.");
    return sheet;
  }

  /** Songs already cut from this recording, in order. Loose highlights are not part of a split. */
  static ArrayList<Track> cut(MainActivity a, Track t) {
    ArrayList<Track> best = new ArrayList<>();
    for (Map.Entry<String, ArrayList<String>> list : a.library.playlists.entrySet()) {
      ArrayList<Track> parts = new ArrayList<>();
      for (String id : list.getValue()) {
        Track c = a.library.find(id);
        boolean next = c != null && c != t && c.clip() && c.uri.equals(t.uri) && c.startMs >= t.startMs
            && c.endMs <= t.startMs + t.duration
            && (parts.isEmpty() || parts.get(parts.size() - 1).endMs == c.startMs);
        if (!next) {
          parts.clear();
          break;
        }
        parts.add(c);
      }
      if (!list.getKey().equals(highlights(a)) && parts.size() > best.size()) best = parts;
    }
    return best;
  }

  static void show(Studio s, Track t) {
    MainActivity a = s.a;
    if (t.duration <= 0) {
      a.toast("이 음원의 길이를 알 수 없어 나눌 수 없습니다.");
      return;
    }
    ArrayList<Track> parts = cut(a, t);
    Panel panel = new Panel(a, "긴 음원을 곡별로 나누기");
    panel.note(t.title);
    java.util.function.BiFunction<LinearLayout, String[], java.util.function.Consumer<Runnable>> add = (card, words) -> run ->
        a.pages.row(card, words[0], words[1], words[2], a.accent, () -> { panel.dismiss(); run.run(); });
    if (!parts.isEmpty()) {
      panel.section(String.format(a.tr("이미 나눈 곡 %d개"), parts.size()));
      LinearLayout made = a.pages.card();
      add.apply(made, new String[] {"edit", "이름과 시간 고치기", ""}).accept(() -> a.media.split(t, Chapters.text(t, parts), parts));
      add.apply(made, new String[] {"export", "각각 파일로 저장", ""}).accept(() -> a.media.export(parts));
      add.apply(made, new String[] {"lyrics", "시간표를 텍스트 파일로 저장", ""}).accept(() ->
          s.writeText(AudioExport.safeName(t.title) + ".txt", Chapters.text(t, parts)));
      panel.view(made);
    }
    panel.section(parts.isEmpty() ? "나누는 방법" : "다시 나누기");
    LinearLayout ways = a.pages.card();
    add.apply(ways, new String[] {"search", "자동으로 나누기", "조용한 곳을 찾아 나눌 곳을 제안합니다"}).accept(() -> scan(s, t));
    add.apply(ways, new String[] {"edit", "시간표로 나누기", "곡이 시작하는 시간과 이름을 적습니다"}).accept(() -> a.media.split(t, ""));
    add.apply(ways, new String[] {"folder", "CUE 파일로 나누기", "음반과 함께 받은 .cue 파일을 씁니다"}).accept(() -> readCue(s, t));
    panel.view(ways);
    panel.section("한 부분만");
    LinearLayout some = a.pages.card();
    add.apply(some, new String[] {"heart", "하이라이트로 추가", "좋아하는 부분만 따로 듣습니다"}).accept(() -> highlight(s, t));
    panel.view(some);
    panel.show();
  }

  private static void scan(Studio s, Track t) {
    MainActivity a = s.a;
    Concert scan = new Concert();
    AtomicBoolean cancel = new AtomicBoolean();
    LinearLayout box = a.column();
    TextView v = a.text("곡 사이의 조용한 곳을 찾고 있습니다. 긴 음원은 몇 분 걸릴 수 있습니다.", 15, a.ink);
    v.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(10));
    ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    box.addView(v);
    box.addView(bar, new LinearLayout.LayoutParams(-1, a.dp(24)));
    SheetDialog d = new SheetDialog.Builder(a).setTitle("나눌 곳 찾는 중").setView(box)
        .setNegativeButton("멈추기", (x, w) -> cancel.set(true)).show();
    d.setOnCancelListener(x -> cancel.set(true));
    a.io.execute(() -> {
      try {
        AudioExport.decode(a, Uri.parse(t.uri), t.startMs, t.startMs + t.duration, scan, cancel,
            n -> a.organizer.ui(() -> bar.setProgress(n)));
        List<Long> starts = scan.starts();
        ArrayList<Track> parts = new ArrayList<>();
        for (long at : starts) {
          Track part = Chapters.part(t, at, parts.size() + 1);
          part.title = "";
          parts.add(part);
        }
        Chapters.close(t, parts);
        a.organizer.ui(() -> {
          d.dismiss();
          if (cancel.get()) return;
          if (parts.size() > 1) {
            names(s, t, parts, "", Collections.emptyList());
            return;
          }
          new SheetDialog.Builder(a).setTitle("나눌 곳을 찾지 못했습니다")
              .setMessage("곡 사이에 조용한 부분이 없는 음원입니다. 곡이 시작하는 시간을 직접 입력하면 나눌 수 있습니다.")
              .setPositiveButton("시간표 직접 입력", (x, w) -> a.media.split(t, "")).setNegativeButton("닫기", null).show();
        });
      } catch (Exception e) {
        a.organizer.ui(() -> {
          d.dismiss();
          if (!cancel.get()) a.toast("이 음원을 읽지 못했습니다. 재생되는 파일인지 확인해 주세요.");
        });
      }
    });
  }

  private static void readCue(Studio s, Track t) {
    MainActivity a = s.a;
    s.readText(value -> {
      try {
        CueSheet sheet = cue(value, MusicFiles.name(a, Uri.parse(t.uri)), a.tr("곡 %1$d"));
        names(s, t, Chapters.parse(t, sheet.text), sheet.album, Collections.emptyList());
      } catch (IllegalArgumentException e) {
        new SheetDialog.Builder(a).setTitle("이 CUE 파일로는 나눌 수 없습니다").setMessage(Chapters.words(a, e))
            .setPositiveButton("다른 파일 선택", (d, w) -> readCue(s, t)).setNegativeButton("닫기", null).show();
      }
    });
  }

  private static final class Row {
    Track part;
    LinearLayout view;
    TextView time;
    EditText name;
  }

  /** Lets the user name every part before anything is saved. */
  static void names(Studio s, Track src, ArrayList<Track> parts, String album, List<Track> before) {
    MainActivity a = s.a;
    // Splitting the same recording again starts with the names given last time.
    for (Track known : cut(a, src))
      for (Track part : parts)
        if (part.startMs == known.startMs && part.title.isEmpty()) {
          part.title = known.title;
          part.artist = known.artist;
        }
    String who = src.artist.equals("알 수 없는 아티스트") ? "" : src.artist;
    Panel p = new Panel(a, "곡 이름 정하기");
    p.note("이름을 비워 두면 번호로 저장합니다. 가수가 다른 곡은 ‘가수 - 곡 이름’으로 입력해 주세요.");
    Panel.Field artist = p.text("가수", who), record = p.text("앨범", album.isEmpty() ? Chapters.album(src) : album);
    p.section("곡 목록");
    LinearLayout list = a.column();
    List<Row> rows = new ArrayList<>();
    ArrayDeque<Runnable> joined = new ArrayDeque<>();
    TextView apart = a.pages.link("back", "합친 곡 다시 나누기", () -> {
      if (!joined.isEmpty()) joined.pop().run();
    });
    apart.setVisibility(android.view.View.GONE);
    Runnable label = () -> {
      for (int i = 0; i < rows.size(); i++) {
        Row row = rows.get(i);
        long end = i + 1 < rows.size() ? rows.get(i + 1).part.startMs : src.startMs + src.duration;
        row.time.setText((i + 1) + "  ·  " + Library.time(row.part.startMs - src.startMs) + " – " + Library.time(end - src.startMs));
        row.name.setHint(TagEditor.say(a, "곡 %1$d", i + 1));
        row.name.setContentDescription(TagEditor.say(a, "%1$d번째 곡 이름", i + 1));
        row.view.getChildAt(row.view.getChildCount() - 1).setVisibility(i == 0 ? android.view.View.INVISIBLE : android.view.View.VISIBLE);
      }
    };
    for (Track part : parts) {
      Row row = new Row();
      row.part = part;
      row.time = a.text("", 13, a.muted);
      row.time.setPadding(a.dp(4), a.dp(12), 0, a.dp(4));
      row.name = new EditText(a);
      row.name.setSingleLine();
      row.name.setText(part.title.isEmpty() || part.artist.isEmpty() || part.artist.equals(src.artist)
          ? part.title : part.artist + " - " + part.title);
      LinearLayout line = row.view = a.row();
      line.addView(row.name, new LinearLayout.LayoutParams(0, -2, 1));
      line.addView(a.icon("play", a.tr("여기부터 듣기"), () -> s.jump(src, part.startMs - src.startMs)));
      line.addView(a.icon("up", a.tr("앞 곡과 합치기"), () -> {
        int at = rows.indexOf(row);
        if (at < 1) return;
        rows.remove(at);
        list.removeView(row.time);
        list.removeView(row.view);
        joined.push(() -> {
          rows.add(at, row);
          list.addView(row.time, at * 2);
          list.addView(row.view, at * 2 + 1);
          label.run();
          if (joined.isEmpty()) apart.setVisibility(android.view.View.GONE);
        });
        apart.setVisibility(android.view.View.VISIBLE);
        label.run();
      }));
      rows.add(row);
      list.addView(row.time);
      list.addView(line);
    }
    label.run();
    p.view(list);
    p.view(apart);
    boolean[] lyrics = {false};
    p.space(16);
    p.toggle("나눈 뒤 가사도 찾기", false, on -> lyrics[0] = on);
    p.note("이름을 입력한 곡만 찾습니다. 검색할 때 곡명, 가수, 앨범명을 온라인 가사 서비스에 보냅니다.");
    java.util.function.Supplier<ArrayList<Track>> collect = () -> {
      ArrayList<Track> out = new ArrayList<>();
      for (Row row : rows) {
        Track t = row.part.copy();
        t.artist = artist.text().isEmpty() ? src.artist : artist.text();
        t.album = record.text().isEmpty() ? Chapters.album(src) : record.text();
        String name = row.name.getText().toString().trim();
        if (name.isEmpty()) t.title = TagEditor.say(a, "곡 %1$d", out.size() + 1);
        else Chapters.name(t, name);
        t.invalidate();
        out.add(t);
      }
      Chapters.close(src, out);
      return out;
    };
    p.also("시간 고치기", () -> {
      StringBuilder table = new StringBuilder();
      for (Track t : collect.get())
        table.append(Chapters.time(t.startMs - src.startMs)).append(' ')
            .append(t.artist.equals(src.artist) ? "" : t.artist + " - ").append(t.title).append('\n');
      a.media.split(src, table.toString(), before);
    });
    p.show(before.isEmpty() ? "곡별로 나누기" : "저장", () -> {
      ArrayList<Track> named = collect.get();
      ArrayList<Track> search = new ArrayList<>();
      for (int i = 0; i < named.size(); i++) if (rows.get(i).name.length() > 0) search.add(named.get(i));
      a.media.commit(src, named, lyrics[0] ? search : Collections.emptyList(), before);
      return null;
    });
  }

  /** The list for highlights; one made before the language was changed stays in use. */
  static String highlights(MainActivity a) {
    return a.library.playlists.containsKey("하이라이트") ? "하이라이트" : a.tr("하이라이트");
  }

  private static void highlight(Studio s, Track t) {
    MainActivity a = s.a;
    long at = a.current() == t && a.player != null ? Math.min(a.player.getCurrentPosition(), t.duration) : 0;
    Panel p = new Panel(a, "하이라이트 추가");
    p.note(String.format(a.tr("고른 부분만 따로 들을 수 있게 ‘%s’ 재생목록에 넣습니다."), highlights(a)));
    Panel.Field name = p.text("이름", t.title).rule(v -> v.isEmpty() ? "이름을 입력해 주세요." : null);
    java.util.function.Function<String, String> time = v -> {
      try {
        return Chapters.millis(v) > t.duration ? "곡 길이보다 긴 시간입니다." : null;
      } catch (IllegalArgumentException e) {
        return Chapters.words(a, e);
      }
    };
    Panel.Field start = p.text("시작", Chapters.time(at)).rule(time);
    Panel.Field end = p.text("끝", Chapters.time(Math.min(t.duration, at + 30000))).rule(time);
    p.show("하이라이트 추가", () -> {
      long from = Chapters.millis(start.text()), to = Chapters.millis(end.text());
      if (to - from < 250) return "끝은 시작보다 0.25초 이상 뒤여야 합니다.";
      Track clip = Chapters.part(t, from, 1);
      clip.number = "";
      clip.title = name.text();
      clip.endMs = t.startMs + to;
      clip.duration = to - from;
      Track song = clip;
      for (Track c : a.library.tracks) if (c.mediaKey().equals(clip.mediaKey())) song = c;
      if (song == clip) a.library.append(song);
      a.library.playlists.computeIfAbsent(highlights(a), k -> new ArrayList<>()).add(song.id);
      s.changed();
      return null;
    });
  }

  static void batch(Studio s) {
    s.pickList(name -> s.a.media.export(s.a.library.playlist(name)));
  }

  static void begin(Studio s, Uri uri, int flags) {
    MainActivity a = s.a;
    SharedPreferences p = ExportService.state(a), draft = a.getSharedPreferences("export_draft", 0);
    if (!draft.contains("ids") || p.contains("source") || ExportService.busy) {
      a.media.exportStatus();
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
          .putString("title", a.tr("여러 곡을 파일로 저장"))
          .putString("batch", draft.getString("ids", "[]"))
          .putString("tree", uri.toString())
          .putString("mode", draft.getString("mode", "MP3"))
          .putInt("kbps", draft.getInt("kbps", 0))
          .apply();
      draft.edit().clear().apply();
      ExportService.start(a, null);
      a.media.watch(true);
    } catch (RuntimeException e) {
      a.toast("이 폴더에는 저장할 수 없습니다. 다른 폴더를 골라 주세요.");
    }
  }

  /** One song that cannot be converted does not stop the others. A folder that cannot be written does. */
  static void process(ExportService svc, SharedPreferences p, AtomicBoolean cancel)
      throws Exception {
    Uri tree = Uri.parse(p.getString("tree", ""));
    Uri parent =
        DocumentsContract.buildDocumentUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree));
    JSONArray ids = new JSONArray(p.getString("batch", "[]"));
    JSONArray failed = new JSONArray(p.getString("failed", "[]"));
    AudioExport.Mode mode = AudioExport.Mode.valueOf(p.getString("mode", ""));
    for (int i = p.getInt("index", 0); i < ids.length(); i++) {
      AudioExport.check(cancel);
      Track song = Library.catalog(svc).find(ids.getString(i));
      ExportService.progress = 100 * i / ids.length();
      ExportService.now = TagEditor.say(svc, "%1$d곡 중 %2$d번째", ids.length(), i + 1) + (song == null ? "" : " · " + song.title);
      svc.show();
      File made = null;
      int plain = p.getInt("untagged", 0);
      try {
        if (song == null) failed.put(TagEditor.say(svc, "보관함에서 지운 곡"));
        else {
          try {
            made = make(svc, song, mode, p.getInt("kbps", 0), i, ids.length(), cancel);
          } catch (Exception e) {
            AudioExport.check(cancel);
            if (svc.getNoBackupFilesDir().getUsableSpace() < 50 << 20)
              throw new IOException("저장공간이 부족합니다. 공간을 비운 뒤 이어서 만들어 주세요.");
            android.util.Log.w("CoolPlayer", "Export skipped", e);
            failed.put(song.title);
          }
          if (made != null) {
            File bare = made;
            made = AudioExport.tagged(svc, bare, song, 0, song.duration);
            if (made == bare) plain++;
            String ext = made.getName().substring(made.getName().lastIndexOf('.') + 1);
            store(svc, parent, made, AudioExport.fileName(i + 1, ids.length(), song.artist, song.title) + "." + ext, ext);
          }
        }
        if (!p.edit().putInt("index", i + 1).putInt("untagged", plain).putString("failed", failed.toString()).commit())
          throw new IOException("저장공간이 부족합니다. 공간을 비운 뒤 이어서 만들어 주세요.");
      } finally {
        if (made != null) made.delete();
      }
    }
    p.edit().clear().putInt("batchDone", ids.length() - failed.length()).putInt("untagged", p.getInt("untagged", 0))
        .putString("failed", failed.toString()).commit();
  }

  private static File make(ExportService svc, Track song, AudioExport.Mode mode, int kbps, int index, int count,
      AtomicBoolean cancel) throws Exception {
    Uri uri = Uri.parse(song.uri);
    File tmp = File.createTempFile("audio-", "." + AudioExport.extension(svc, uri, mode), svc.getNoBackupFilesDir());
    try {
      AudioExport.export(svc, uri, song.startMs, song.startMs + song.duration, mode, kbps, tmp, cancel, percent -> {
        int value = (100 * index + percent) / count;
        if (value <= ExportService.progress) return;
        ExportService.progress = value;
        svc.show();
      });
      AudioExport.check(cancel);
      return tmp;
    } catch (Exception e) {
      tmp.delete();
      throw e;
    }
  }

  private static void store(ExportService svc, Uri parent, File made, String name, String ext) throws Exception {
    ContentResolver cr = svc.getContentResolver();
    Uri dest;
    try {
      dest = DocumentsContract.createDocument(cr, parent, AudioExport.mime(ext), name);
    } catch (Exception e) {
      dest = null;
    }
    if (dest == null || Library.catalog(svc).byDocument(dest.toString()) != null)
      throw new IOException("선택한 폴더에 파일을 만들 수 없습니다. 저장장치가 연결되어 있는지 확인해 주세요.");
    try {
      MediaPanel.transfer(svc, made, dest);
    } catch (Exception e) {
      DocumentsContract.deleteDocument(cr, dest);
      throw new IOException("선택한 폴더에 저장하지 못했습니다. 남은 공간을 확인해 주세요.", e);
    }
  }
}
