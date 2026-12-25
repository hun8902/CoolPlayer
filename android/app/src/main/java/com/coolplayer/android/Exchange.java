package com.coolplayer.android;

import com.coolplayer.android.Library.Track;
import java.util.*;
import org.json.*;

/** Portable playlist. Paths, identifiers and permissions never cross the device boundary. */
final class Exchange {
  static void menu(Studio s) {
    s.menu(
        "Mac과 곡 정보 주고받기",
        Studio.parts("재생목록 보내기|지금 듣는 곡과 위치 보내기|받은 파일 열기"),
        i -> {
          MainActivity a = s.a;
          if (i == 0) s.pickList(name -> send(s, name, a.library.playlist(name)));
          else if (i == 1) {
            Track t = a.current();
            if (t != null) send(s, t.title, Collections.singletonList(t));
            else a.toast("먼저 곡을 재생하세요");
          } else s.readText(raw -> receive(s, raw));
        });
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
    s.menu(
        "포함할 정보",
        Studio.parts("곡 정보와 재생 위치|가사와 즐겨찾기도 포함"),
        i -> {
          try {
            MainActivity a = s.a;
            String raw =
                encode(
                    name,
                    songs,
                    a.current(),
                    a.player == null ? 0 : a.player.getCurrentPosition(),
                    i == 1);
            s.writeText("CoolPlayer.json", raw);
          } catch (Exception e) {
            s.a.toast("최대 5천 곡 · 2MB 이내의 목록을 선택하세요");
          }
        });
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
          Studio.parts("목록 미리보기 · 저장|즐겨찾기 추가 · 빈 가사만 채우기" + (at < 0 ? "" : "|재생 위치 이어받기")),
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
