package com.coolplayer.android;

import android.content.*;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.common.Player;
import com.google.android.gms.wearable.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Google Play Services delivers messages from the same signed app on a paired node. */
public final class WatchCommands extends WearableListenerService {
  static final String COMMAND = "/coolplayer/v1/command", STATE = "/coolplayer/v1/state";
  static final Set<String> allowed =
      new HashSet<>(
          Arrays.asList(
              "status", "toggle", "next", "previous", "back", "forward", "bookmark", "favorite"));

  @Override
  public void onMessageReceived(MessageEvent message) {
    if (!COMMAND.equals(message.getPath())
        || message.getData() == null
        || message.getData().length > 16) return;
    String action = new String(message.getData(), StandardCharsets.UTF_8);
    if (!allowed.contains(action)) return;
    String node = message.getSourceNodeId();
    Context c = getApplicationContext();
    new Handler(Looper.getMainLooper())
        .post(
            () -> {
              try {
                JSONObject state = run(c, PlaybackService.active(), action);
                Wearable.getMessageClient(c)
                    .sendMessage(node, STATE, state.toString().getBytes(StandardCharsets.UTF_8));
              } catch (Exception ignored) {
              }
            });
  }

  static JSONObject run(Context c, PlaybackService service, String action) throws JSONException {
    SharedPreferences prefs = c.getSharedPreferences("settings", 0);
    JSONObject state = new JSONObject();
    if (!allowed.contains(action) || !"1".equals(prefs.getString("studio.watch", "")))
      return state.put("status", AppLanguage.text(c, "휴대폰에서 워치 제어를 켜세요"));
    if (service == null || service.player == null || service.player.getCurrentMediaItem() == null)
      return state.put("status", AppLanguage.text(c, "휴대폰에서 음악을 선택하세요"));
    Player p = service.player;
    String id = p.getCurrentMediaItem().mediaId;
    if (action.equals("next")) p.seekToNextMediaItem();
    if (action.equals("previous")) p.seekToPreviousMediaItem();
    if (action.equals("toggle")) PlaybackCommands.toggle(p, () -> {});
    if (action.equals("back")) p.seekTo(Math.max(0, p.getCurrentPosition() - 10000));
    if (action.equals("forward"))
      p.seekTo(
          Math.min(
              p.getDuration() > 0 ? p.getDuration() : Long.MAX_VALUE,
              p.getCurrentPosition() + 10000));
    if (action.equals("bookmark")) {
      if ("1".equals(prefs.getString("studio.private", ""))) return state.put("status", AppLanguage.text(c, "비공개 청취 중"));
      prefs
          .edit()
          .putString(
              "studio.mark." + id + "." + p.getCurrentPosition(),
              String.valueOf(p.getMediaMetadata().title))
          .apply();
      state.put("notice", AppLanguage.text(c, "북마크 저장"));
    }
    if (action.equals("favorite")) {
      Library lib = LibraryStore.get(c).editing();
      Library.Track t = lib.find(id);
      if (t != null && LibraryStore.get(c).failure == null) {
        t.favorite = !t.favorite;
        lib.save(t);
        state.put("notice", AppLanguage.text(c, t.favorite ? "즐겨찾기 추가" : "즐겨찾기 해제"));
      }
    }
    boolean hidden = "1".equals(prefs.getString("studio.private", ""));
    return state
        .put("title", hidden ? "Cool Player" : limited(p.getMediaMetadata().title))
        .put("artist", hidden ? "" : limited(p.getMediaMetadata().artist))
        .put("time", Library.time(p.getCurrentPosition()))
        .put("playing", PlaybackCommands.playing(p));
  }

  static String limited(CharSequence value) {
    if (value == null) return "";
    return value.subSequence(0, Math.min(180, value.length())).toString();
  }
}
