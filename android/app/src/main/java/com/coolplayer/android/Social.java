package com.coolplayer.android;

import android.app.*;
import android.content.*;
import android.widget.*;
import androidx.media3.common.Player;
import com.coolplayer.android.Library.Track;
import java.util.*;
import org.json.*;

final class Social {
  final Studio s;
  final MainActivity a;

  Social(Studio studio) {
    s = studio;
    a = s.a;
  }

  static void watch(Context c, Player p) {
    NotificationManager manager = c.getSystemService(NotificationManager.class);
    if (p == null
        || p.getCurrentMediaItem() == null
        || "1".equals(c.getSharedPreferences("settings", 0).getString("studio.private", ""))
        || !"1".equals(c.getSharedPreferences("settings", 0).getString("studio.watch", ""))) {
      manager.cancel(3054);
      return;
    }
    if (android.os.Build.VERSION.SDK_INT >= 33
        && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
    manager.createNotificationChannel(
        new NotificationChannel("studio_controls", "워치 컨트롤", NotificationManager.IMPORTANCE_LOW));
    Notification.Builder n =
        new Notification.Builder(c, "studio_controls")
            .setSmallIcon(R.drawable.brand_mono)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentTitle(p.getMediaMetadata().title)
            .setContentText(p.getMediaMetadata().artist)
            .setOnlyAlertOnce(true)
            .setLocalOnly(false);
    Notification.WearableExtender wear = new Notification.WearableExtender();
    String[] names = {"이전", p.isPlaying() ? "일시정지" : "재생", "다음"};
    int[] icons = {
      R.drawable.widget_previous,
      p.isPlaying() ? R.drawable.widget_pause : R.drawable.widget_play,
      R.drawable.widget_next
    };
    for (int i = 0; i < 3; i++) {
      Intent command =
          PlaybackCommands.command(
              c, c.getPackageName() + ".widget." + new String[] {"previous", "toggle", "next"}[i]);
      Notification.Action action =
          new Notification.Action.Builder(
                  android.graphics.drawable.Icon.createWithResource(c, icons[i]),
                  names[i],
                  PendingIntent.getForegroundService(
                      c,
                      3054 + i,
                      command,
                      PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
              .build();
      wear.addAction(action);
      n.addAction(action);
    }
    try {
      manager.notify(3054, n.extend(wear).build());
    } catch (SecurityException ignored) {
    }
  }

  void show() {
    s.menu(
        "함께 듣기",
        Studio.parts(
            "워치 앱 · 알림 제어 "
                + (s.on("watch") ? "끄기" : "켜기")
                + "|투표 목록 만들기|투표 파일 열기 · 응답 저장|응답 취합|득표순 듣기|재생목록 이전 · 내보내기|어두운 위젯 "
                + (s.on("widgetDark") ? "끄기" : "켜기")
                + "|실시간 QR 파티 · TV 가사"),
        i -> {
          if (i == 0) {
            s.put("watch", s.on("watch") ? "" : "1");
            watch(a, a.player);
            if (s.on("watch")) a.toast("기기 알림과 연결된 워치의 알림 공유를 켜세요");
          }
          if (i == 1)
            s.pickList(
                name ->
                    s.confirm("새 투표 시작", "이전 투표 결과는 지워집니다. 제목과 가수만 파일로 공유합니다.", () -> start(name)));
          if (i == 2) s.readText(this::vote);
          if (i == 3) s.readText(this::count);
          if (i == 4) rank();
          if (i == 5) new Migration(s).show();
          if (i == 7) LiveParty.start(s);
          if (i == 6) {
            s.put("widgetDark", s.on("widgetDark") ? "" : "1");
            PlayerWidget.updateAll(a, a.player);
          }
        });
  }

  SharedPreferences state() {
    return a.getSharedPreferences("local_party", 0);
  }

  void start(String name) {
    try {
      Map<String, Track> songs = new LinkedHashMap<>();
      for (Track t : a.library.playlist(name)) songs.put(t.id, t);
      if (songs.isEmpty() || songs.size() > 500) {
        a.toast("1~500곡을 선택하세요");
        return;
      }
      JSONArray titles = new JSONArray();
      for (Track t : songs.values()) titles.put(Studio.label(t));
      String id = UUID.randomUUID().toString();
      String raw = new JSONObject().put("ballot", id).put("songs", titles).toString();
      state()
          .edit()
          .clear()
          .putString("id", id)
          .putString("tracks", new JSONArray(songs.keySet()).toString())
          .putString("request", raw)
          .apply();
      s.writeText("CoolPlayer-vote.json", raw);
    } catch (Exception e) {
      a.toast("투표 파일 생성 실패");
    }
  }

  void vote(String raw) {
    try {
      JSONObject data = new JSONObject(raw);
      String ballot = UUID.fromString(data.getString("ballot")).toString();
      JSONArray titles = data.getJSONArray("songs");
      if (titles.length() == 0 || titles.length() > 500) throw new JSONException("size");
      String[] labels = new String[titles.length()];
      for (int i = 0; i < labels.length; i++) labels[i] = titles.getString(i);
      ListView list = new ListView(a);
      list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
      list.setAdapter(
          new ArrayAdapter<String>(a, android.R.layout.simple_list_item_multiple_choice, labels));
      new SheetDialog.Builder(a)
          .setTitle("최대 5곡 선택")
          .setFlexibleView(list)
          .validate(() -> {
            int n = list.getCheckedItemCount();
            if (n >= 1 && n <= 5) return true;
            a.toast("1~5곡을 선택하세요");
            return false;
          })
          .setPositiveButton(
              "투표 저장",
              (d, w) -> {
                try {
                  if (list.getCheckedItemCount() < 1 || list.getCheckedItemCount() > 5)
                    throw new JSONException("votes");
                  String key = "vote." + ballot;
                  String token = state().getString(key, UUID.randomUUID().toString());
                  state().edit().putString(key, token).apply();
                  JSONArray votes = new JSONArray();
                  for (int i = 0; i < labels.length; i++) if (list.isItemChecked(i)) votes.put(i);
                  s.writeText(
                      "CoolPlayer-response.json",
                      new JSONObject()
                          .put("ballot", ballot)
                          .put("id", token)
                          .put("votes", votes)
                          .toString());
                } catch (Exception e) {
                  a.toast("1~5곡을 선택하세요");
                }
              })
          .setNegativeButton("취소", null)
          .show();
    } catch (Exception e) {
      a.toast("투표 목록을 확인하세요");
    }
  }

  static Set<Integer> checked(JSONArray votes, int total) throws Exception {
    Set<Integer> unique = new HashSet<>();
    if (votes.length() < 1 || votes.length() > 5) throw new JSONException("votes");
    for (int i = 0; i < votes.length(); i++) {
      int n = votes.getInt(i);
      if (n < 0 || n >= total || !unique.add(n)) throw new JSONException("invalid");
    }
    return unique;
  }

  void count(String raw) {
    try {
      JSONObject data = new JSONObject(raw);
      String id = UUID.fromString(data.getString("id")).toString();
      if (!data.getString("ballot").equals(state().getString("id", null)))
        throw new JSONException("id");
      JSONArray ids = new JSONArray(state().getString("tracks", "[]"));
      JSONArray votes = data.getJSONArray("votes");
      checked(votes, ids.length());
      state().edit().putString("answer." + id, votes.toString()).apply();
      rank();
    } catch (Exception e) {
      a.toast("현재 투표의 응답 파일을 확인하세요");
    }
  }

  void rank() {
    try {
      JSONArray ids = new JSONArray(state().getString("tracks", "[]"));
      int[] counts = new int[ids.length()];
      for (String key : state().getAll().keySet())
        if (key.startsWith("answer."))
          for (int i : checked(new JSONArray(state().getString(key, "[]")), counts.length))
            counts[i]++;
      Map<String, Integer> rank = new HashMap<>();
      List<Track> songs = new ArrayList<>();
      for (int i = 0; i < counts.length; i++) {
        Track t = a.library.find(ids.getString(i));
        if (t != null) {
          rank.put(t.id, counts[i]);
          songs.add(t);
        }
      }
      songs.sort(Comparator.comparingInt((Track t) -> rank.get(t.id)).reversed());
      if (songs.isEmpty()) {
        a.toast("투표를 먼저 만드세요");
        return;
      }
      StringBuilder message = new StringBuilder();
      for (Track t : songs)
        message.append(rank.get(t.id)).append("표   ").append(Studio.label(t)).append("\n");
      new SheetDialog.Builder(a)
          .setTitle("득표순")
          .setMessage(message.toString())
          .setPositiveButton("재생", (d, w) -> a.play(songs, 0))
          .setNeutralButton("목록 저장", (d, w) -> s.saveList(songs))
          .setNegativeButton(
              "투표지 저장",
              (d, w) -> s.writeText("CoolPlayer-vote.json", state().getString("request", "")))
          .show();
    } catch (Exception e) {
      a.toast("투표를 다시 만드세요");
    }
  }
}
