package com.coolplayer.android;

import android.net.Uri;
import android.util.Xml;
import com.coolplayer.android.Library.Track;
import java.io.StringReader;
import java.util.*;
import org.xmlpull.v1.XmlPullParser;

final class Migration {
  final Studio s;
  final MainActivity a;

  Migration(Studio s) {
    this.s = s;
    a = s.a;
  }

  /** Lists written as a table, XSPF or PLS. M3U names files and is read by {@link PlaylistIO}. */
  static boolean reads(byte[] raw) {
    String head = new String(raw, 0, Math.min(raw.length, 2000), java.nio.charset.StandardCharsets.UTF_8)
        .replace("\ufeff", "").trim().toLowerCase(Locale.ROOT);
    if (head.startsWith("<") || head.startsWith("[playlist]")) return true;
    String first = head.split("\n", 2)[0];
    return !first.startsWith("#") && first.contains(",")
        && first.matches(".*(title|track|song|곡명|제목).*") && !first.matches(".*\\.(mp3|m4a|flac|wav|ogg|opus|aac)\\s*");
  }

  void receive(String raw) {
    List<Track> all = new ArrayList<>(a.library.tracks);
    a.io.execute(() -> {
      try {
        List<String> labels = parse(raw.replace("\ufeff", ""));
        Map<String, List<Track>> index = new HashMap<>();
        for (Track t : all) {
          index.computeIfAbsent(Exchange.key(t.title, t.artist), k -> new ArrayList<>()).add(t);
          index.computeIfAbsent(Exchange.key(t.title, ""), k -> new ArrayList<>()).add(t);
        }
        ArrayList<Track> picks = new ArrayList<>();
        for (String key : labels) {
          List<Track> hits = index.get(key);
          if (hits != null && hits.size() == 1) picks.add(hits.get(0));
        }
        a.organizer.ui(() -> {
          if (picks.isEmpty()) a.toast("보관함에 일치하는 곡이 없습니다.");
          else s.preview(String.format(a.tr("일치 %1$d · 제외 %2$d"), picks.size(), labels.size() - picks.size()), picks);
        });
      } catch (Exception ex) {
        a.toast("재생목록 형식을 확인하세요");
      }
    });
  }

  void export(String name, String kind) {
    int i = kind.equals("csv") ? 1 : kind.equals("pls") ? 2 : 3;
                  List<Track> songs = a.library.playlist(name);
                  a.io.execute(
                      () -> {
                        StringBuilder b =
                            new StringBuilder(
                                i == 1
                                    ? "\ufefftitle,artist,album\n"
                                    : i == 2
                                        ? "[playlist]\n"
                                        : "<?xml version=\"1.0\" encoding=\"UTF-8\"?><playlist"
                                              + " version=\"1\""
                                              + " xmlns=\"http://xspf.org/ns/0/\"><trackList>");
                        int n = 0;
                        for (Track t : songs) {
                          n++;
                          if (i == 1)
                            b.append(Discovery.cell(t.title))
                                .append(",")
                                .append(Discovery.cell(t.artist))
                                .append(",")
                                .append(Discovery.cell(t.album))
                                .append('\n');
                          if (i == 2)
                            b.append("File")
                                .append(n)
                                .append("=")
                                .append(PlaylistIO.file(a, t))
                                .append("\nTitle")
                                .append(n)
                                .append("=")
                                .append(PlaylistIO.clean(t.artist + " - " + t.title))
                                .append("\nLength")
                                .append(n)
                                .append("=")
                                .append(t.duration / 1000)
                                .append("\n");
                          if (i == 3)
                            b.append("<track><location>")
                                .append(Uri.encode(PlaylistIO.file(a, t)))
                                .append("</location><title>")
                                .append(android.text.TextUtils.htmlEncode(t.title))
                                .append("</title><creator>")
                                .append(android.text.TextUtils.htmlEncode(t.artist))
                                .append("</creator><duration>")
                                .append(t.duration)
                                .append("</duration></track>");
                        }
                        if (i == 2) b.append("NumberOfEntries=" + n + "\nVersion=2\n");
                        if (i == 3) b.append("</trackList></playlist>");
                        a.organizer.ui(
                            () ->
                                s.writeText(
                                    name + new String[] {"", ".csv", ".pls", ".xspf"}[i],
                                    b.toString()));
                      });
  }

  static List<String> row(String raw) {
    List<String> result = new ArrayList<>();
    boolean quote = false;
    StringBuilder value = new StringBuilder();
    for (int i = 0; i < raw.length(); i++) {
      char c = raw.charAt(i);
      if (c == '"') {
        if (quote && i + 1 < raw.length() && raw.charAt(i + 1) == '"') {
          value.append('"');
          i++;
        } else quote = !quote;
      } else if (c == ',' && !quote) {
        result.add(value.toString().trim());
        value.setLength(0);
      } else value.append(c);
    }
    if (quote) throw new IllegalArgumentException();
    result.add(value.toString().trim());
    return result;
  }

  static List<String> parse(String raw) throws Exception {
    List<String> out = new ArrayList<>();
    String text = raw.trim();
    if (text.startsWith("<")) {
      if (text.contains("<!DOCTYPE") || text.contains("<!ENTITY"))
        throw new IllegalArgumentException();
      XmlPullParser p = Xml.newPullParser();
      p.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
      p.setInput(new StringReader(text));
      String title = "", who = "";
      for (int event = p.next(); event != XmlPullParser.END_DOCUMENT; event = p.next()) {
        if (event == XmlPullParser.START_TAG) {
          if (p.getName().equals("track")) {
            title = who = "";
          } else if (p.getName().equals("title")) title = p.nextText();
          else if (p.getName().equals("creator")) who = p.nextText();
        }
        if (event == XmlPullParser.END_TAG && p.getName().equals("track") && !title.isEmpty())
          out.add(Exchange.key(title, who));
      }
    } else if (text.toLowerCase(Locale.ROOT).startsWith("[playlist]")) {
      for (String line : text.split("\n"))
        if (line.matches("(?i)Title\\d+=.*\\r?")) {
          String[] v = line.substring(line.indexOf('=') + 1).split(" - ", 2);
          out.add(Exchange.key(v[v.length - 1], v.length == 2 ? v[0] : ""));
        }
    } else {
      String[] lines = text.split("\n");
      int title = -1, artist = -1;
      List<String> fields = row(lines[0].toLowerCase(Locale.ROOT));
      for (int i = 0; i < fields.size(); i++) {
        String col = fields.get(i);
        if (col.matches("title|track name|track|song|곡명|제목")) title = i;
        if (col.matches("artist|artist name\\(s\\)|artist name|artists|아티스트|가수")) artist = i;
      }
      if (title < 0) throw new IllegalArgumentException();
      for (int i = 1; i < lines.length; i++) {
        List<String> cols = row(lines[i]);
        if (cols.size() > Math.max(title, artist))
          out.add(Exchange.key(cols.get(title), artist >= 0 ? cols.get(artist) : ""));
      }
    }
    return out;
  }
}
