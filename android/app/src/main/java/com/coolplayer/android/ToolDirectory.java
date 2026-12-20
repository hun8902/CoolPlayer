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
    final String group, icon, name, detail, keywords;
    final Runnable action;
    Item(String group, String icon, String name, String detail, String aliases, Runnable action) {
      this.group = group;
      this.icon = icon;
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

  void add(String group, String icon, String name, String detail, String aliases, Runnable action) {
    items.add(new Item(group, icon, a.tr(name), a.tr(detail), aliases + " " + name, action));
  }

  ToolDirectory(Studio s) {
    a = s.a;
    String group = "가사와 검색";
    add(group, "lyrics", "보관함 가사 관리", "없는 가사와 시간 오류를 찾아 한 번에 정리", "전체 가사 일괄 실패 재시도", a.lyricTools::home);
    add(group, "settings", "가사 표시 설정", "재생 시각 표시와 새 곡 자동 검색 설정", "타임 시간 와이파이", a.lyricTools::options);
    if (a.current() != null) {
      add(group, "expand", "전체 가사 보기", "재생 중인 곡의 가사를 크게 보기", "전체화면", a::openFullLyrics);
      add(group, "search", "현재 곡 가사 검색", "곡명이나 가수로 직접 검색", "노래 제목", () -> {
        if (a.current() != null) a.searchLyrics(a.current());
      });
      add(group, "clock", "가사 싱크 조절", "현재 곡의 가사 시간을 앞뒤로 조절", "타이밍 오프셋 동기화", a::showLyricTiming);
    }
    add(group, "search", "보관함 상세 검색", "가수, 형식, 별점 등 조건으로 곡 찾기", "탐색 필터", s::browse);
    add(group, "wave", "허밍 검색", "흥얼거린 멜로디로 보관함에서 찾기", "녹음", s::humMenu);
    group = "바로 실행";
    add(group, "eq", "이퀄라이저", "기본 음색, 10밴드, 좌우 31밴드와 기기별 설정", "eq 이퀄 프리셋 저음 고음", a.audioPanel::equalizer);
    add(group, "repeat", "A–B 구간 반복", "시작과 끝을 지정해 반복 듣기", "ab 연습", a.audioPanel::loop);
    add(group, "speed", "재생 속도", "느리게 또는 빠르게 듣기", "배속", a::chooseSpeed);
    add(group, "clock", "취침 타이머", "시간을 정해 자동으로 재생 멈추기", "슬립 종료", a::sleepTimer);
    group = "음향과 재생";
    add(group, "wave", "음높이와 음향 효과", "음높이, 공간감, 야간 압축, 곡 사이 전환", "사운드 스튜디오 피치 크로스페이드", () -> new SoundLab(s).show());
    add(group, "eq", "음량 평준화", "곡마다 다른 소리 크기 맞추기", "볼륨 노멀라이즈", a.audioPanel::normalize);
    add(group, "shuffle", "스마트 셔플", "곡의 순서를 조건에 맞춰 섞기", "랜덤", () -> new SoundLab(s).mix());
    add(group, "bookmark", "북마크", "저장한 재생 위치로 이동", "책갈피", s::bookmarks);
    add(group, "history", "재생과 기록 설정", "재생 방식과 청취 기록 관리", "이력", s::options);
    group = "보관함과 재생목록";
    add(group, "edit", "여러 곡 편집", "곡을 골라 재생목록, 태그, 가사 편집", "선택 일괄", () ->
        s.select(a.tab.equals("곡") || a.tab.equals("즐겨찾기") || !a.playlistFilter.isEmpty()
            || !a.albumFilter.isEmpty() ? a.visible : a.library.tracks));
    add(group, "playlist", "재생목록 편집", "이름 바꾸기, 복제, 순서 변경과 병합", "플레이리스트 중복", () -> s.pickList(s::manage));
    add(group, "queue", "대기열 저장", "현재 재생 순서를 재생목록으로 저장", "큐", s::queue);
    add(group, "history", "스마트 목록과 통계", "나만의 라디오, 추천 곡, 기간별 청취 기록", "리포트 자동화", () -> new Discovery(s).show());
    add(group, "export", "여러 곡 음원 추출", "재생목록의 곡을 파일로 내보내기", "변환 일괄", () -> Concert.batch(s));
    add(group, "lock", "비공개 보관함", "개인 음악 보관함 잠금 및 관리", "보안", () -> {
      if (android.os.Build.VERSION.SDK_INT >= 28) Vault.show(s);
      else a.toast("Android 9 이상에서 사용할 수 있습니다");
    });
    group = "연결과 백업";
    add(group, "history", "자동 백업", "보관함과 설정 백업 관리", "복구", s::backup);
    add(group, "folder", "Mac 파일 교환", "맥과 보관함 파일 주고받기", "전송", () -> Exchange.menu(s));
    add(group, "link", "Mac 무선 연결", "맥과 재생목록 연결 및 동기화", "원격 리모컨", () -> PlaylistLink.settings(s));
    add(group, "music", "네트워크 음악", "음악 서버에서 듣거나 기기에 저장", "nas smb 오프라인", () -> new RemoteMusic(s).show());
    add(group, "link", "워치와 공유", "워치, 투표, 재생목록 이전", "wear tv", () -> new Social(s).show());
    group = "화면과 알람";
    add(group, "album", "화면 꾸미기", "앨범 표지 모양, 배경과 강조색 변경", "테마 블랙", s::appearance);
    add(group, "clock", "음악 알람", "재생 예약과 Tasker 연결", "자동화", () -> MusicAlarm.list(s));
  }

  private static final String[] GROUPS = {
      "가사와 검색", "음향과 재생", "보관함과 재생목록", "연결과 백업", "화면과 알람"
  };
  private static final String[] ICONS = {"lyrics", "wave", "playlist", "link", "clock"};
  private static final String[] DETAILS = {
      "가사 관리, 싱크 조절, 허밍 검색", "음량, 음높이, 셔플, 북마크", "곡 편집, 대기열 저장, 음원 추출",
      "Mac, 음악 서버, 워치, 자동 백업", "화면 꾸미기, 음악 알람"
  };

  void render(LinearLayout box) {
    LibraryPages pages = a.pages;
    ScrollView scroll = new ScrollView(a);
    LinearLayout body = a.column();
    scroll.addView(body);
    Runnable redraw = new Runnable() {
      public void run() {
        body.removeAllViews();
        a.space(body, 14);
        boolean searching = !pages.term.trim().isEmpty();
        if (!searching && pages.category.isEmpty()) {
          LinearLayout quick = pages.quickRow(body);
          for (Item item : items) if (item.group.equals("바로 실행"))
            pages.quick(quick, item.icon, item.name, item.action);
          a.space(body, 16);
          LinearLayout card = pages.card();
          body.addView(card);
          int[] colors = a.darkTheme
              ? new int[]{0xffa5c4ff,0xffbcaaf7,0xff7ddac2,0xff9bc9f4,0xffffc581}
              : new int[]{0xff4669ad,0xff7653ac,0xff187466,0xff316d9f,0xff98561c};
          for (int i = 0; i < GROUPS.length; i++) {
            String group = GROUPS[i];
            pages.row(card, ICONS[i], group, DETAILS[i], colors[i], () -> {
              pages.category = group;
              run();
            });
          }
        } else {
          if (!searching) {
            TextView label = a.text(pages.category, 16, a.ink);
            label.setTypeface(null, android.graphics.Typeface.BOLD);
            label.setPadding(a.dp(6), 0, 0, a.dp(10));
            body.addView(label);
          }
          LinearLayout card = pages.card();
          for (Item item : items) {
            if (searching ? !item.matches(pages.term) : !item.group.equals(pages.category)) continue;
            if (card.getChildCount() >= 7) {
              body.addView(card);
              a.space(body, 12);
              card = pages.card();
            }
            pages.row(card, item.icon, item.name, item.detail, a.accent, item.action);
          }
          if (card.getChildCount() > 0) body.addView(card);
          else body.addView(a.text("일치하는 도구가 없습니다", 15, a.muted));
        }
        scroll.scrollTo(0, 0);
      }
    };
    pages.search(box, "도구 검색", pages.term, term -> {
      pages.term = term;
      pages.category = "";
      redraw.run();
    });
    box.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    redraw.run();
    int position = pages.toolScroll;
    scroll.post(() -> scroll.scrollTo(0, position));
    scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
      if (a.body == box) pages.toolScroll = y;
    });
  }
}
