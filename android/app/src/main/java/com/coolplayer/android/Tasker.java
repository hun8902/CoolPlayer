package com.coolplayer.android;

import android.content.*;
import android.widget.*;
import java.util.*;

public final class Tasker extends BroadcastReceiver {
  static final String ACTION = BuildConfig.APPLICATION_ID + ".AUTOMATE";

  static SharedPreferences config(Context c) {
    return c.getSharedPreferences("automation_token", 0);
  }

  static void setup(Studio s) {
    MainActivity a = s.a;
    String token = config(a).getString("token", "");
    if (token.isEmpty()) {
      s.confirm(
          "다른 앱에서 조작",
          "Tasker 같은 자동화 앱에서 쓸 비밀 키를 만듭니다. 이 키를 아는 앱은 재생하거나 멈출 수 있습니다.",
          () -> {
            config(a).edit().putString("token", UUID.randomUUID().toString()).apply();
            setup(s);
          });
      return;
    }
    TextView text =
        a.text(
            "Tasker → Send Intent\nTarget  Broadcast Receiver\nAction  "
                + ACTION
                + "\nPackage  "
                + a.getPackageName()
                + "\nExtra  token:"
                + token
                + "\n"
                + "Extra  command:toggle\n\n"
                + a.tr("명령  play, pause, toggle, next, previous, playlist\n"
                    + "목록 명령은 Extra  name:목록명 추가"),
            15,
            a.ink);
    text.setTextIsSelectable(true);
    SheetDialog d =
        new SheetDialog.Builder(a)
            .setTitle("다른 앱에서 조작")
            .setView(text)
            .setNegativeButton("닫기", null)
            .setNeutralButton("키를 지우고 끄기", (x, w) -> config(a).edit().clear().apply())
            .show();
    d.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
  }

  static boolean accept(String token, String supplied, String cmd) {
    return !token.isEmpty()
        && token.equals(supplied)
        && Arrays.asList("play", "pause", "toggle", "previous", "next", "playlist").contains(cmd);
  }

  public void onReceive(Context context, Intent in) {
    if (!ACTION.equals(in.getAction())) return;
    try {
      String cmd = in.getStringExtra("command");
      if (!accept(config(context).getString("token", ""), in.getStringExtra("token"), cmd)) return;
      Intent task = PlaybackCommands.command(context, context.getPackageName() + ".widget." + cmd);
      if ("playlist".equals(cmd)) {
        String name = in.getStringExtra("name");
        if (name == null || name.isEmpty() || name.length() > 500) return;
        task.putExtra("playlist", name);
      }
      context.startForegroundService(task);
    } catch (Exception e) {
      Toast.makeText(context, AppLanguage.text(context, "백그라운드 재생 제한을 확인하세요"), Toast.LENGTH_SHORT)
          .show();
    }
  }
}
