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
    items.add(new Item(group, icon, a.tr(name), a.tr(detail), aliases + " " + name + " " + detail + " " + a.tr(group), action));
  }

  ToolDirectory(Studio s) {
    a = s.a;
    String group = "가사";
    add(group, "lyrics", "가사 관리", "가사가 없거나 싱크가 맞지 않는 곡을 찾습니다.", "보관함 전체 가사 일괄 실패 재시도 빠진 가사", a.lyricTools::home);
    add(group, "settings", "가사 설정", "가사에 시간을 표시하거나 새 곡의 가사를 자동으로 찾습니다.", "타임 시간 와이파이", a.lyricTools::options);
    if (a.current() != null) {
      add(group, "expand", "전체 가사 보기", "현재 곡의 가사를 화면 가득 보여 줍니다.", "전체화면", a::openFullLyrics);
      add(group, "search", "가사 찾기", "지금 듣는 곡의 가사를 찾아 줍니다.", "노래 제목 현재 곡 검색", () -> {
        if (a.current() != null) a.findLyrics(a.current());
      });
      add(group, "clock", "가사 싱크 조절", "가사가 나오기 시작하는 시간을 앞당기거나 늦춥니다.", "타이밍 오프셋 동기화", a::showLyricTiming);
    }
    group = "곡 찾기";
    add(group, "search", "곡 찾기", "제목이나 가사 한 줄, ‘90년대 신나는 노래’처럼 찾습니다.", "상세 검색 탐색 필터 형식 별점 문장 가사", s::browse);
    add(group, "wave", "허밍 검색", "멜로디를 흥얼거리면 보관함에서 비슷한 곡을 찾습니다.", "녹음", s::humMenu);
    group = "바로 실행";
    add(group, "eq", "이퀄라이저", "기본 음색을 고르거나 주파수별로 소리를 조절합니다.", "eq 이퀄 프리셋 저음 고음 10밴드 31밴드 좌우 기기", a.audioPanel::equalizer);
    add(group, "repeat", "A–B 구간 반복", "선택한 구간을 반복해서 듣습니다.", "ab 연습", a.audioPanel::loop);
    add(group, "speed", "재생 속도", "음악을 느리게 또는 빠르게 재생합니다.", "배속", a::chooseSpeed);
    add(group, "clock", "취침 타이머", "설정한 시간이 지나면 재생을 멈춥니다.", "슬립 종료", a::sleepTimer);
    group = "재생";
    add(group, "wave", "음향 효과", "음높이와 공간감을 조절하고 곡 사이를 부드럽게 연결합니다.", "소리 사운드 스튜디오 피치 크로스페이드", () -> new SoundLab(s).show());
    add(group, "eq", "음량 평준화", "곡이 바뀔 때 소리 크기가 비슷하도록 맞춥니다.", "볼륨 노멀라이즈", a.audioPanel::normalize);
    add(group, "shuffle", "스마트 셔플", "원하는 조건에 맞춰 재생 순서를 섞습니다.", "랜덤", () -> new SoundLab(s).mix());
    add(group, "bookmark", "북마크", "저장한 위치부터 다시 듣습니다.", "책갈피", s::bookmarks);
    group = "음악 관리";
    add(group, "edit", "여러 곡 편집", "여러 곡을 골라 태그를 바꾸거나 재생목록에 넣습니다.", "선택 일괄", () ->
        s.select(a.tab.equals("곡") || a.tab.equals("즐겨찾기") || !a.playlistFilter.isEmpty()
            || !a.albumFilter.isEmpty() ? a.visible : a.library.tracks));
    add(group, "music", "빠진 장르 채우기", "소리를 듣고 장르가 비어 있는 곡의 장르를 짐작합니다.", "ai 장르 악기 분석 자동", () -> SoundTags.missing(s));
    add(group, "playlist", "재생목록 편집", "이름이나 곡 순서를 바꾸고 목록을 합칩니다.", "플레이리스트 중복", () -> s.pickList(s::manage));
    add(group, "download", "재생목록 가져오기", "다른 음악 앱에서 저장한 재생목록 파일을 엽니다.", "m3u m3u8 csv pls xspf 옮기기", () ->
        a.organizer.pick(LibraryPanel.IMPORT, "*/*", null));
    add(group, "queue", "대기열 저장", "지금 듣는 순서로 재생목록을 만듭니다.", "큐", s::queue);
    add(group, "wave", "음악 추천", "조건에 맞는 곡이 모이는 목록을 만들고 비슷한 곡을 듣습니다.", "스마트 재생목록 자동화 라디오", () -> new Discovery(s).show());
    add(group, "history", "청취 통계", "많이 들은 곡과 시간을 기간별로 봅니다.", "리포트 연말 결산 기록", () -> new StatsPage(s).show());
    add(group, "export", "여러 곡을 파일로 저장", "재생목록에 있는 곡을 원하는 형식으로 바꿔 저장합니다.", "변환 일괄", () -> Concert.batch(s));
    add(group, "lock", "비공개 보관함", "잠금을 풀어야 들을 수 있는 음악을 관리합니다.", "보안", () -> {
      if (android.os.Build.VERSION.SDK_INT >= 28) Vault.show(s);
      else a.toast("Android 9 이상에서 사용할 수 있습니다");
    });
    group = "파일 관리";
    add(group, "search", "기기 전체 검색", "기기에 있는 음악과 동영상을 한 번에 찾습니다.", "스캔 전체 일괄", a.deviceMedia::choose);
    add(group, "add", "음악 가져오기", "파일이나 폴더를 직접 선택합니다.", "추가 동영상 불러오기", a::importMenu);
    add(group, "folder", "보관함 정리", "앨범이나 폴더를 빼거나 사라진 파일을 찾습니다.", "삭제 제거 원본 누락 동기화 파일 연결", a.cleanup::menu);
    add(group, "sort", "중복 곡 정리", "여러 번 추가한 곡을 찾아 비교합니다.", "중복 파일", a::scanDuplicates);
    add(group, "settings", "저장공간 관리", "앱이 차지하는 용량을 확인하고 캐시를 비웁니다.", "용량 캐시", () -> StorageCare.show(a, false));
    group = "기기 연결";
    add(group, "link", "Mac 무선 연결", "Mac의 음악을 듣고 재생목록을 맞춥니다.", "원격 리모컨 qr 동기화", () -> MacPair.show(s));
    add(group, "folder", "Mac과 곡 정보 주고받기", "가사, 즐겨찾기, 재생 위치를 파일로 옮깁니다. 음악 파일은 옮기지 않습니다.", "전송 파일", () -> Exchange.menu(s));
    add(group, "music", "음악 서버", "서버에 있는 곡을 듣거나 기기에 저장합니다.", "nas smb webdav 오프라인 네트워크", () -> new RemoteMusic(s).show());
    add(group, "play", "블루투스 자동 재생", "차나 이어폰을 연결하면 음악과 음색을 바꿉니다.", "차량 자동차 카 이어폰 연결", () -> AutoStart.show(a));
    add(group, "link", "함께 듣기", "QR 코드로 초대해 다음 곡을 투표로 정합니다.", "wear tv 파티 공유 투표", () -> new Social(s).show());
    add(group, "settings", "다른 앱에서 조작", "Tasker 같은 자동화 앱으로 재생을 조작합니다.", "tasker 자동화", () -> Tasker.setup(s));
    group = "개인 설정";
    add(group, "history", "백업 및 복원", "보관함과 설정을 저장하고 되돌립니다.", "복구 자동 백업", a.backup::show);
    add(group, "palette", "화면 꾸미기", "화면 모드와 색, 앨범아트 모양을 미리 보며 바꿉니다.", "테마 강조색 어두운 다크", s::appearance);
    add(group, "clock", "음악 알람", "정한 시간에 좋아하는 음악으로 깨웁니다.", "예약 기상", () -> MusicAlarm.list(s));
  }

  private static final String[] GROUPS = {
      "가사", "곡 찾기", "재생", "음악 관리", "파일 관리", "기기 연결", "개인 설정"
  };
  private static final String[] ICONS = {"lyrics", "search", "wave", "playlist", "folder", "link", "clock"};
  private static final String[] DETAILS = {
      "가사 찾기, 싱크 조절", "제목, 가사, 허밍으로 찾기", "음향 효과, 셔플, 북마크",
      "곡 편집, 재생목록, 음원 추출", "음악 가져오기, 보관함 정리, 저장공간",
      "Mac, 음악 서버, 블루투스, 함께 듣기", "화면 꾸미기, 음악 알람, 백업"
  };

  void render(LinearLayout box) {
    LibraryPages pages = a.pages;
    ScrollView scroll = new ScrollView(a);
    LinearLayout body = a.column();
    scroll.addView(body);
    Runnable redraw = new Runnable() {
      List<View> settings;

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
              ? new int[]{0xffa5c4ff,0xffbcaaf7,0xff7ddac2,0xffffb9a8,0xff9bc9f4,0xffffc581,0xffc2d0ed}
              : new int[]{0xff4669ad,0xff7653ac,0xff187466,0xff904937,0xff316d9f,0xff98561c,0xff4669ad};
          for (int i = 0; i < GROUPS.length; i++) {
            String group = GROUPS[i];
            pages.row(card, ICONS[i], group, DETAILS[i], colors[i], () -> {
              pages.category = group;
              run();
            });
          }
        } else {
          List<View> extra = new ArrayList<>();
          if (searching) {
            int count = 0;
            Set<String> known = new HashSet<>();
            for (Item item : items) if (item.matches(pages.term)) { known.add(item.name); count++; }
            if (settings == null) settings = a.settingRows();
            for (View row : settings) {
              if (row.getParent() != null) ((ViewGroup) row.getParent()).removeView(row);
              if (MainActivity.matchesSetting((String) row.getTag(), pages.term)
                  && !known.contains(MainActivity.settingName(row))) extra.add(row);
            }
            count += extra.size();
            if (count > 0) {
              TextView hits = a.text(a.tr("검색 결과") + " · " + count, 14, a.muted);
              hits.setPadding(a.dp(6), 0, 0, a.dp(8));
              body.addView(hits);
            }
          } else {
            TextView label = a.text(pages.category, 16, a.ink);
            label.setTypeface(null, android.graphics.Typeface.BOLD);
            label.setPadding(a.dp(6), 0, 0, a.dp(10));
            body.addView(label);
          }
          LinearLayout card = pages.card();
          for (Item item : items) {
            if (searching ? !item.matches(pages.term) : !item.group.equals(pages.category)) continue;
            pages.row(card, item.icon, item.name, item.detail, a.accent, item.action);
          }
          if (card.getChildCount() > 0) body.addView(card);
          if (!extra.isEmpty()) {
            a.sectionTitle(body, "설정");
            LinearLayout more = pages.card();
            for (View row : extra) more.addView(row);
            body.addView(more);
          }
          if (card.getChildCount() == 0 && extra.isEmpty()) body.addView(a.text("일치하는 도구가 없습니다", 15, a.muted));
        }
        scroll.scrollTo(0, 0);
      }
    };
    pages.search(box, "도구와 설정 검색", pages.term, term -> {
      pages.term = term;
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
