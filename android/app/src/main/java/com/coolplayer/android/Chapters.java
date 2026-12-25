package com.coolplayer.android;

import java.util.*;
import java.util.regex.*;

final class Chapters {
  static final Pattern LINE =
      Pattern.compile(
          "^\\s*\\[?((?:\\d{1,4}:)?\\d{1,4}:\\d{2}(?:[.,]\\d{1,3})?)\\]?\\s*(?:[-–—|]\\s*)?(.+?)\\s*$");

  static long millis(String input) {
    String s = input.trim().replace(',', '.');
    if (!s.matches("(?:\\d{1,4}:)?\\d{1,4}:\\d{2}(?:\\.\\d{1,3})?"))
      throw new IllegalArgumentException("시간은 1:23이나 1:02:03처럼 입력해 주세요.");
    String[] a = s.split(":");
    int n = a.length, minutes = Integer.parseInt(a[n - 2]);
    double seconds = Double.parseDouble(a[n - 1]);
    if (seconds >= 60 || n == 3 && minutes >= 60) throw new IllegalArgumentException("초와 분은 59까지 입력할 수 있습니다.");
    return ((n == 3 ? Integer.parseInt(a[0]) * 3600L : 0) + minutes * 60L) * 1000
        + Math.round(seconds * 1000);
  }

  static String time(long ms) {
    return String.format(Locale.ROOT, "%02d:%02d.%03d", ms / 60000, ms / 1000 % 60, ms % 1000);
  }

  static void name(Library.Track t, String text) {
    String[] parts = text.trim().split("\\s+[-–—]\\s+", 2);
    if (parts.length == 2 && !parts[0].isEmpty() && !parts[1].isEmpty()) {
      t.artist = parts[0].trim();
      t.title = parts[1].trim();
    } else t.title = text.trim();
  }

  /** What is wrong with one line, kept apart from its number so that it can be translated. */
  static final class Wrong extends IllegalArgumentException {
    final String pattern;
    final int line;

    Wrong(String pattern, int line) {
      super(String.format(Locale.ROOT, pattern, line));
      this.pattern = pattern;
      this.line = line;
    }
  }

  static String words(android.content.Context c, IllegalArgumentException e) {
    return e instanceof Wrong ? TagEditor.say(c, ((Wrong) e).pattern, ((Wrong) e).line)
        : AppLanguage.text(c, e.getMessage());
  }

  /** The words a part inherits: a recording without an album name lends its own title. */
  static String album(Library.Track src) {
    return src.album.trim().isEmpty() || src.album.equals("앨범 없음") ? src.title : src.album;
  }

  /** A part of the recording from {@code at} to its end. Artist, album and cover come along. */
  static Library.Track part(Library.Track src, long at, int number) {
    Library.Track t = src.copy();
    t.id = UUID.randomUUID().toString();
    t.merged = t.syncArt = t.syncLyrics = "";
    t.startMs = src.startMs + at;
    t.endMs = src.startMs + src.duration;
    LyricData.copyInfo(new Library.Track(), t);
    t.lyrics = t.lyricUri = t.lyricSearchTitle = "";
    t.favorite = false;
    t.album = album(src);
    t.albumArtist = src.albumArtist.isEmpty() ? src.artist : src.albumArtist;
    t.number = String.valueOf(number);
    t.expectedLength = -1;
    return t;
  }

  /** Each part ends where the next one starts. */
  static void close(Library.Track src, List<Library.Track> parts) {
    for (int i = 0; i < parts.size(); i++) {
      Library.Track t = parts.get(i);
      t.endMs = i + 1 < parts.size() ? parts.get(i + 1).startMs : src.startMs + src.duration;
      t.duration = t.endMs - t.startMs;
      t.number = String.valueOf(i + 1);
      if (t.duration < 250) throw new IllegalArgumentException("곡과 곡 사이는 0.25초 이상이어야 합니다.");
    }
  }

  /** The timetable as text, in the form {@link #parse} reads. */
  static String text(Library.Track src, List<Library.Track> parts) {
    StringBuilder b = new StringBuilder();
    for (Library.Track t : parts)
      b.append(time(t.startMs - src.startMs)).append(' ')
          .append(t.artist.equals(src.artist) || t.artist.isEmpty() ? "" : t.artist + " - ").append(t.title).append('\n');
    return b.toString();
  }

  static ArrayList<Library.Track> parse(Library.Track src, String input) {
    ArrayList<Library.Track> out = new ArrayList<>();
    if (src.duration <= 0) throw new IllegalArgumentException("이 음원의 길이를 알 수 없어 나눌 수 없습니다.");
    int line = 0;
    for (String raw : input.split("\\r?\\n")) {
      line++;
      if (raw.trim().isEmpty()) continue;
      Matcher m = LINE.matcher(raw);
      if (!m.matches() || m.group(2).trim().isEmpty())
        throw new Wrong("%1$d번째 줄에 시작 시간과 곡 이름을 함께 입력해 주세요.", line);
      long at = millis(m.group(1));
      if (at >= src.duration)
        throw new Wrong("%1$d번째 줄의 시간이 음원 길이보다 깁니다.", line);
      if (!out.isEmpty() && at + src.startMs <= out.get(out.size() - 1).startMs)
        throw new Wrong("%1$d번째 줄의 시간이 앞 곡보다 빠릅니다.", line);
      if (out.size() >= 500) throw new IllegalArgumentException("한 번에 500곡까지 나눌 수 있습니다.");
      Library.Track t = part(src, at, out.size() + 1);
      name(t, m.group(2));
      out.add(t);
    }
    if (out.isEmpty()) throw new IllegalArgumentException("시작 시간과 곡 이름을 한 줄에 하나씩 입력해 주세요.");
    close(src, out);
    return out;
  }
}
