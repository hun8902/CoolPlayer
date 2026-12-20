package com.coolplayer.android;

import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;

/** The visible name, help, search aliases and action travel together. */
final class ToolDirectory {
  private final MainActivity a;
  final List<Item> items = new ArrayList<>();

  static final class Item {
    final String group, name, detail, keywords;
    final Runnable action;
    Item(String group, String name, String detail, String aliases, Runnable action) {
      this.group = group;
      this.name = name;
      this.detail = detail;
      keywords = Studio.compact(group + " " + name + " " + detail + " " + aliases);
      this.action = action;
    }
    boolean matches(String query) {
      for (String word : query.trim().split("\\s+"))
        if (!keywords.contains(Studio.compact(word))) return false;
      return true;
    }
  }

  void add(String group, String name, String detail, String aliases, Runnable action) {
    items.add(new Item(a.tr(group), a.tr(name), a.tr(detail), aliases + " " + name, action));
  }

  ToolDirectory(Studio s) {
    a = s.a;
    String group = "가사";
    add(group, "보관함 가사 관리", "없는 가사와 시간 오류를 찾아 한 번에 정리", "전체 가사 일괄 실패 재시도", a.lyricTools::home);
    add(group, "가사 표시 설정", "재생 시각 표시와 새 곡 자동 검색 설정", "타임 시간 와이파이", a.lyricTools::options);
    if (a.current() != null) {
      add(group, "현재 곡 가사 검색", "곡명이나 가수로 직접 검색", "노래 제목", () -> {
        if (a.current() != null) a.searchLyrics(a.current());
      });
      add(group, "가사 싱크 조절", "현재 곡의 가사 시간을 앞뒤로 조절", "타이밍 오프셋 동기화", a::showLyricTiming);
    }
    group = "음악 찾기";
    add(group, "보관함 상세 검색", "가수, 형식, 별점 등 조건으로 곡 찾기", "탐색 필터", s::browse);
    add(group, "허밍 검색", "흥얼거린 멜로디로 보관함에서 찾기", "녹음", s::humMenu);
    group = "재생과 음향";
    add(group, "이퀄라이저", "기본 음색, 10밴드, 좌우 31밴드와 기기별 설정", "eq 이퀄 프리셋 저음 고음", a.audioPanel::equalizer);
    add(group, "A–B 구간 반복", "시작과 끝을 지정해 반복 듣기", "ab 연습", a.audioPanel::loop);
    add(group, "재생 속도", "느리게 또는 빠르게 듣기", "배속", a::chooseSpeed);
    add(group, "취침 타이머", "시간을 정해 자동으로 재생 멈추기", "슬립 종료", a::sleepTimer);
    group = "음향 효과와 셔플";
    add(group, "음높이와 음향 효과", "음높이, 공간감, 야간 압축, 곡 사이 전환", "사운드 스튜디오 피치 크로스페이드", () -> new SoundLab(s).show());
    add(group, "음량 평준화", "곡마다 다른 소리 크기 맞추기", "볼륨 노멀라이즈", a.audioPanel::normalize);
    add(group, "스마트 셔플", "곡의 순서를 조건에 맞춰 섞기", "랜덤", () -> new SoundLab(s).mix());
    group = "북마크와 청취 기록";
    add(group, "북마크", "저장한 재생 위치로 이동", "책갈피", s::bookmarks);
    add(group, "재생과 기록 설정", "재생 방식과 청취 기록 관리", "이력", s::options);
    group = "보관함과 재생목록";
    add(group, "여러 곡 편집", "곡을 골라 재생목록, 태그, 가사 편집", "선택 일괄", () ->
        s.select(a.tab.equals("곡") || a.tab.equals("즐겨찾기") || !a.playlistFilter.isEmpty()
            || !a.albumFilter.isEmpty() ? a.visible : a.library.tracks));
    add(group, "재생목록 편집", "이름 바꾸기, 복제, 순서 변경과 병합", "플레이리스트 중복", () -> s.pickList(s::manage));
    add(group, "대기열 저장", "현재 재생 순서를 재생목록으로 저장", "큐", s::queue);
    add(group, "스마트 목록과 통계", "나만의 라디오, 추천 곡, 기간별 청취 기록", "리포트 자동화", () -> new Discovery(s).show());
    group = "음원 추출과 비공개 보관함";
    add(group, "여러 곡 음원 추출", "재생목록의 곡을 파일로 내보내기", "변환 일괄", () -> Concert.batch(s));
    add(group, "비공개 보관함", "개인 음악 보관함 잠금 및 관리", "보안", () -> {
      if (android.os.Build.VERSION.SDK_INT >= 28) Vault.show(s);
      else a.toast("Android 9 이상에서 사용할 수 있습니다");
    });
    group = "연결과 백업";
    add(group, "자동 백업", "보관함과 설정 백업 관리", "복구", s::backup);
    add(group, "Mac 파일 교환", "맥과 보관함 파일 주고받기", "전송", () -> Exchange.menu(s));
    add(group, "Mac 무선 연결", "맥과 재생목록 연결 및 동기화", "원격 리모컨", () -> PlaylistLink.settings(s));
    group = "서버와 공유";
    add(group, "네트워크 음악", "음악 서버에서 듣거나 기기에 저장", "nas smb 오프라인", () -> new RemoteMusic(s).show());
    add(group, "워치와 공유", "워치, 투표, 재생목록 이전", "wear tv", () -> new Social(s).show());
    group = "화면과 자동화";
    add(group, "화면 꾸미기", "앨범 표지 모양, 배경과 강조색 변경", "테마 블랙", s::appearance);
    add(group, "음악 알람", "재생 예약과 Tasker 연결", "자동화", () -> MusicAlarm.list(s));
  }

  void show() {
    LinearLayout box = a.column();
    EditText input = new EditText(a);
    input.setSingleLine();
    input.setHint(a.tr("기능 검색 · 싱크, EQ, 백업"));
    KeyboardDismiss.done(input);
    box.addView(input);
    ScrollView scroll = new ScrollView(a);
    LinearLayout body = a.column();
    scroll.addView(body);
    box.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    SheetDialog dialog = new SheetDialog.Builder(a).setTitle("도구 모음").setFlexibleView(box).create();
    Runnable redraw = () -> {
      body.removeAllViews();
      String last = "";
      LinearLayout section = body;
      boolean filtering = input.getText().toString().trim().length() > 0;
      for (Item item : items) {
        if (!item.matches(input.getText().toString())) continue;
        if (!last.equals(item.group)) {
          last = item.group;
          if (!filtering) section = a.fold(body, last, false);
          else {
            TextView h = a.text(last, 13, a.accent);
            h.setPadding(a.dp(8), a.dp(16), 0, a.dp(4));
            body.addView(h);
          }
        }
        LinearLayout row = a.column();
        row.setPadding(a.dp(8), a.dp(10), a.dp(8), a.dp(10));
        row.addView(a.text(item.name, 16, a.ink));
        row.addView(a.text(item.detail, 13, a.muted));
        row.setMinimumHeight(a.dp(52));
        row.setFocusable(true);
        row.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x227788aa), null, a.shape(a.card, 12)));
        row.setOnClickListener(v -> { dialog.dismiss(); item.action.run(); });
        section.addView(row);
      }
      if (body.getChildCount() == 0) body.addView(a.text(a.tr("일치하는 도구가 없습니다"), 15, a.muted));
      scroll.scrollTo(0, 0);
    };
    input.addTextChangedListener(new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      public void onTextChanged(CharSequence s, int start, int before, int count) { redraw.run(); }
      public void afterTextChanged(Editable s) {}
    });
    box.setFocusableInTouchMode(true);
    box.requestFocus();
    redraw.run();
    dialog.show();
  }
}
