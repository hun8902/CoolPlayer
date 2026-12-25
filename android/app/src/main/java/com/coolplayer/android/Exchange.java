package com.coolplayer.android;

import com.coolplayer.android.Library.Track;
import java.util.*;
import org.json.*;

/** Portable playlist. Paths, identifiers and permissions never cross the device boundary. */
final class Exchange {
  static void menu(Studio s) {
    MainActivity a = s.a;
    Panel panel = new Panel(a, "파일로 주고받기");
    panel.note("무선 연결이 어려울 때 재생목록과 곡 정보를 파일로 옮깁니다. 음악 파일은 옮기지 않습니다.");
    Bridge.row(panel, "playlist", "재생목록 보내기", "보낼 재생목록을 고릅니다", () -> s.pickList(name -> send(s, name, a.library.playlist(name))));
    Track now = a.current();
    if (now != null) Bridge.row(panel, "clock", "지금 듣는 곡과 위치 보내기", now.title, () -> send(s, now.title, Collections.singletonList(now)));
    lyrics(s, panel);
    panel.section("받기");
    Bridge.row(panel, "download", "받은 파일 열기", "", () -> s.readText(raw -> receive(s, raw)));
    panel.show();
  }

  /** What is sent besides titles, asked in the same place as the sending itself. */
  static void lyrics(Studio s, Panel panel) {
    panel.toggle("가사와 즐겨찾기도 함께 보내기", s.on("sendLyrics"), on -> s.put("sendLyrics", on ? "1" : ""));
  }

  static String key(String title, String artist) {
    return Studio.compact(title) + "\n" + Studio.compact(artist);
  }

  static String encode(String name, List<Track> songs, Track current, long pos, boolean extra)
      throws Exception {
    JSONArray items = new JSONArray();
    int play = -1;
    int size = 0;
    for (Track t : songs) {
      if (items.length() >= 5000) throw new IllegalArgumentException();
      if (current == t && play < 0) play = items.length();
      JSONObject entry =
          new JSONObject().put("title", t.title).put("artist", t.artist).put("ms", t.duration);
      if (extra) {
        size += t.lyrics.length();
        if (size > 1900000) throw new IllegalArgumentException();
        entry.put("lyrics", t.lyrics).put("favorite", t.favorite);
      }
      items.put(entry);
    }
    String data =
        new JSONObject()
            .put("schema", "coolplayer.exchange.1")
            .put("name", name)
            .put("items", items)
            .put("play", play)
            .put("position", play < 0 ? 0 : pos)
            .toString();
    if (data.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 2000000)
      throw new IllegalArgumentException();
    return data;
  }

  static void send(Studio s, String name, List<Track> songs) {
    try {
      MainActivity a = s.a;
      s.writeText("CoolPlayer.json", encode(name, songs, a.current(),
          a.player == null ? 0 : a.player.getCurrentPosition(), s.on("sendLyrics")));
    } catch (Exception e) {
      s.a.toast("최대 5천 곡 · 2MB 이내의 목록을 선택하세요");
    }
  }

  static Track match(List<Track> choices, long ms) {
    Track pick = null;
    if (choices != null)
      for (Track t : choices)
        if (ms > 0 && t.duration > 0 && Math.abs(ms - t.duration) <= 2000) {
          if (pick != null) return null;
          pick = t;
        }
    return pick;
  }

  static void receive(Studio s, String raw) {
    MainActivity a = s.a;
    try {
      JSONObject data = new JSONObject(raw);
      if (!"coolplayer.exchange.1".equals(data.getString("schema")))
        throw new JSONException("format");
      JSONArray items = data.getJSONArray("items");
      if (items.length() > 5000) throw new JSONException("size");
      Map<String, List<Track>> index = new HashMap<>();
      for (Track t : a.library.tracks)
        index.computeIfAbsent(key(t.title, t.artist), k -> new ArrayList<>()).add(t);
      List<Track> hits = new ArrayList<>();
      List<JSONObject> metadata = new ArrayList<>();
      int resume = -1;
      for (int i = 0; i < items.length(); i++) {
        JSONObject e = items.getJSONObject(i);
        Track t =
            match(index.get(key(e.getString("title"), e.getString("artist"))), e.getLong("ms"));
        if (t == null) continue;
        if (i == data.optInt("play", -1)) resume = hits.size();
        hits.add(t);
        metadata.add(e);
      }
      if (hits.isEmpty()) {
        a.toast("한 곡으로 확정되는 항목이 없습니다");
        return;
      }
      int at = resume;
      long pos = data.optLong("position", 0);
      s.menu(
          String.format(a.tr("%1$d곡 일치 · %2$d곡 제외"), hits.size(), items.length() - hits.size()),
          Studio.parts("재생목록으로 저장|즐겨찾기와 빠진 가사만 받기" + (at < 0 ? "" : "|보낸 위치부터 이어 듣기")),
          Studio.parts("playlist|heart" + (at < 0 ? "" : "|play")),
          op -> {
            if (op == 0) s.preview(data.optString("name", "Mac"), hits);
            else if (op == 1) {
              for (int i = 0; i < hits.size(); i++) {
                Track song = hits.get(i);
                JSONObject e = metadata.get(i);
                if (e.optBoolean("favorite")) song.favorite = true;
                if (song.lyrics.isEmpty()
                    && song.lyricUri.isEmpty()
                    && e.optString("lyrics").length() <= 250000)
                  song.lyrics = e.optString("lyrics");
              }
              s.changed();
            } else if (at >= 0) {
              a.play(hits, at);
              if (a.player != null)
                a.player.seekTo(Math.max(0, Math.min(pos, hits.get(at).duration)));
            }
          });
    } catch (Exception e) {
      a.toast("교환 파일 형식을 확인하세요");
    }
  }
}
