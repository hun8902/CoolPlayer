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
      throw new IllegalArgumentException("시간은 분:초 또는 시:분:초로 입력하세요.");
    String[] a = s.split(":");
    int n = a.length, minutes = Integer.parseInt(a[n - 2]);
    double seconds = Double.parseDouble(a[n - 1]);
    if (seconds >= 60 || n == 3 && minutes >= 60) throw new IllegalArgumentException("잘못된 시간입니다.");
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

  static ArrayList<Library.Track> parse(Library.Track src, String input) {
    ArrayList<Library.Track> out = new ArrayList<>();
    if (src.duration <= 0) throw new IllegalArgumentException("길이를 확인할 수 없습니다.");
    int line = 0;
    for (String raw : input.split("\\r?\\n")) {
      line++;
      if (raw.trim().isEmpty()) continue;
      Matcher m = LINE.matcher(raw);
      if (!m.matches() || m.group(2).trim().isEmpty())
        throw new IllegalArgumentException(line + "번째 줄의 시간과 곡명을 확인하세요.");
      long at = millis(m.group(1));
      if (at >= src.duration
          || (!out.isEmpty() && at + src.startMs <= out.get(out.size() - 1).startMs))
        throw new IllegalArgumentException(line + "번째 줄의 시간이 범위 또는 순서를 벗어났습니다.");
      if (out.size() >= 500) throw new IllegalArgumentException("한 번에 최대 500곡까지 가능합니다.");
      Library.Track t = src.copy();
      t.id = UUID.randomUUID().toString();
      t.merged = t.syncArt = t.syncLyrics = "";
      t.startMs = src.startMs + at;
      t.endMs = src.startMs + src.duration;
      LyricData.copyInfo(new Library.Track(),t);
      t.lyrics = t.lyricUri = t.lyricSearchTitle = t.art = "";
      t.favorite = false;
      t.album = src.title;
      t.albumArtist = src.artist;
      t.number = String.valueOf(out.size() + 1);
      t.expectedLength = -1;
      name(t, m.group(2));
      out.add(t);
    }
    if (out.isEmpty()) throw new IllegalArgumentException("시간과 곡명을 한 줄씩 입력하세요.");
    for (int i = 0; i < out.size(); i++) {
      Library.Track t = out.get(i);
      if (i + 1 < out.size()) t.endMs = out.get(i + 1).startMs;
      t.duration = t.endMs - t.startMs;
      if (t.duration < 250) throw new IllegalArgumentException("각 구간은 0.25초 이상이어야 합니다.");
    }
    return out;
  }
}
