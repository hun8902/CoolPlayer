package com.coolplayer.android;

import android.content.SharedPreferences;

/** Debug-only store simulation. No connection to a store or playback authorization. */
final class TestPurchases {
  static void add(Studio s, android.widget.LinearLayout box) {
    box.addView(s.a.button("테스트 결제 · 청구 없음", () -> show(s)));
  }

  static String simulate(SharedPreferences p, int option) {
    String[] states = {"구매 완료", "승인 대기", "구매 취소", "연결 실패", "환불", "복원", "초기화"};
    SharedPreferences.Editor e = p.edit();
    String state = states[option];
    if (option == 0) e.putBoolean("owned", true);
    if (option == 4) e.putBoolean("owned", false);
    if (option == 5) state = p.getBoolean("owned", false) ? "구매 복원됨" : "복원할 구매 없음";
    if (option == 6) e.clear();
    e.putString("state", state).apply();
    return state;
  }

  static void show(Studio s) {
    SharedPreferences p = s.a.getSharedPreferences("test_store", 0);
    s.menu(
        "모의 결제 · " + p.getString("state", "미구매"),
        Studio.parts("성공|대기|취소|오류|환불|구매 복원|초기화"),
        i -> s.a.toast("테스트 · " + simulate(p, i)));
  }
}
