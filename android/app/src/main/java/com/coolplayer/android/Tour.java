package com.coolplayer.android;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.view.View;
import java.io.IOException;

/** The first look around. It points at real controls and never touches what is playing. */
final class Tour {
  static final int NOTIFICATIONS = 90;
  private static final int STEPS = 4;

  static void start(MainActivity a) {
    a.now = a.fullLyrics = a.pages.inTools = a.pages.inLyrics = false;
    a.tab = "곡";
    a.playlistFilter = a.albumFilter = a.query = "";
    a.browser.restore("0:");
    a.selection.active = false;
    a.render();
    step(a, 1);
  }

  private static void step(MainActivity a, int n) {
    if (a.destroyed || a.root == null) return;
    a.root.post(() -> {
      String count = n + " / " + STEPS + " · ";
      if (n == 1) show(a, "guide-add", count + a.tr("음악 추가\n여기를 눌러 휴대폰에 있는 음악을 가져옵니다. 기기 전체를 한 번에 찾거나 폴더를 고를 수 있습니다."), "다음", () -> step(a, 2));
      else if (n == 2) show(a, "guide-tab-목록", count + a.tr("재생목록\n직접 만든 목록과 자동으로 채워지는 목록이 모여 있습니다. 체험곡도 여기서 들을 수 있습니다."), "다음", () -> step(a, 3));
      else if (n == 3) show(a, "guide-mini", count + a.tr("플레이어\n누르면 가사와 재생 기능이 있는 화면이 열립니다. 아래로 끌어내리면 닫힙니다."), "다음", () -> step(a, 4));
      else show(a, "guide-tab-설정", count + a.tr("알림\n음악 알람이 울리거나 파일 저장이 끝나면 알려 드립니다. 광고 알림은 보내지 않습니다."),
          allowed(a) ? "시작하기" : "알림 켜기", () -> { if (!allowed(a)) ask(a); });
    });
  }

  private static void show(MainActivity a, String tag, String text, String action, Runnable next) {
    View target = a.screenHost.findViewWithTag(tag);
    if (target == null) next.run();
    else SpotlightGuide.show(a, target, text, action, next);
  }

  static boolean allowed(MainActivity a) {
    return Build.VERSION.SDK_INT < 33
        || a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
  }

  static void ask(MainActivity a) {
    if (!allowed(a)) a.requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
  }

  /** Puts back the two songs that come with the app. */
  static void songs(MainActivity a) {
    if (a.library.find("cool-player-welcome") != null && a.library.find("cool-player-experience-morning-blue") != null) {
      a.toast("체험곡이 이미 보관함에 있습니다");
      return;
    }
    a.getSharedPreferences("settings", 0).edit().putBoolean("experienceSongsV4", false).commit();
    try {
      a.library.initializeDemos();
      a.library.save();
      a.render();
      a.toast("체험곡을 다시 넣었습니다");
    } catch (IOException e) {
      a.toast("체험곡을 넣지 못했습니다. 저장 공간을 확인해 주세요.");
    } finally {
      a.getSharedPreferences("settings", 0).edit().putBoolean("experienceSongsV4", true).apply();
    }
  }
}
