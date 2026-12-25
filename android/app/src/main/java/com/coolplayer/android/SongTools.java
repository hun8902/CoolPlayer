package com.coolplayer.android;

import com.coolplayer.android.Library.Track;
import java.util.*;

/** Everything that can be done with one song besides playing it, in groups a listener would look for. */
final class SongTools {
  private static final String[] NAMES = {"제목", "가수", "앨범", "앨범 가수", "연도", "디스크", "트랙 번호", "장르", "작곡가"};

  static void show(Studio s, Track t) {
    MainActivity a = s.a;
    MainActivity.Actions menu = a.new Actions();
    menu.section("정보");
    menu.item("edit", "곡 정보 편집", () -> edit(s, t));
    menu.item("bookmark", "별점과 분류 태그", () -> tags(s, t));
    if (TagEditor.can(t)) menu.item("export", "원본 파일에 저장", () -> TagEditor.open(a, Collections.singletonList(t)));
    if (!t.art.isEmpty() && !t.album.isEmpty() && !t.album.equals("앨범 없음"))
      menu.item("album", "앨범 전체에 이 표지 쓰기", () -> cover(s, t));
    menu.section("듣고 연습하기");
    if (a.current() == t) menu.item("bookmark", "지금 위치에 북마크", () -> s.mark(t));
    menu.item("music", "다른 버전 찾기", () -> s.versions(t));
    menu.item("lyrics", "가사 연습", () -> new Practice(s).show(t));
    menu.item("wave", "녹음과 악기 연습실", () -> s.rehearsal.show(t));
    if (android.os.Build.VERSION.SDK_INT >= 34) menu.item("link", "USB DAC로 재생 (실험 기능)", () -> UsbOutput.show(s, t));
    menu.section("만들기");
    if (!t.video && !t.missing) menu.item("bell", "벨소리로 설정", () -> Ringtone.show(a, t));
    if (!LyricData.missing(t)) menu.item("album", "가사 이미지 공유", () -> ShareCards.lyrics(a, t));
    if (!t.clip()) menu.item("queue", "긴 음원을 곡별로 나누기", () -> Concert.show(s, t));
    if (android.os.Build.VERSION.SDK_INT >= 28 && !t.clip() && !t.missing)
      menu.item("lock", "비공개 보관함에 넣기", () -> Vault.add(s, Collections.singletonList(t)));
    menu.section("분석");
    menu.item("info", "음원 품질 확인", () -> Quality.show(s, t));
    menu.item("search", "장르와 악기 알아보기", () -> SoundTags.show(s, t));
    if (Bridge.paired(a)) menu.item("folder", "Mac에서 분석한 결과 열기", () -> s.readText(raw -> StudioResult.open(s, t, raw)));
    menu.grid(t.title);
  }

  static void edit(Studio s, Track t) {
    MainActivity a = s.a;
    Panel panel = new Panel(a, "곡 정보 편집");
    String[] old = {t.title, t.artist, t.album, t.albumArtist, t.year, t.disc, t.number, t.genre, t.composer};
    Panel.Field[] fields = new Panel.Field[old.length];
    for (int i = 0; i < old.length; i++) fields[i] = panel.text(NAMES[i], old[i]);
    fields[0].rule(v -> v.isEmpty() ? "제목을 입력해 주세요" : null);
    boolean[] file = {false};
    if (TagEditor.can(t)) {
      panel.space(8);
      panel.toggle("원본 파일에도 저장", false, on -> file[0] = on);
      panel.note("켜면 다른 앱과 컴퓨터에서도 바뀐 정보가 보입니다. 저장하기 전에 한 번 더 확인합니다.");
    }
    panel.show("저장", () -> {
      Track before = t.copy();
      String[] now = new String[old.length];
      for (int i = 0; i < old.length; i++) {
        now[i] = fields[i].text();
        if (!now[i].equals(old[i])) t.editedFields |= 1 << i;
      }
      set(t, now);
      a.library.save(t);
      a.render();
      if (file[0]) TagEditor.open(a, Collections.singletonList(t));
      else a.undo.show("곡 정보를 저장했습니다", () -> {
        set(t, old);
        t.editedFields = before.editedFields;
        a.library.save(t);
        a.render();
      });
      return null;
    });
  }

  private static void set(Track t, String[] v) {
    t.title = v[0];
    t.artist = v[1];
    t.album = v[2];
    t.albumArtist = v[3];
    t.year = v[4];
    t.disc = v[5];
    t.number = v[6];
    t.genre = v[7];
    t.composer = v[8];
    t.invalidate();
  }

  static void tags(Studio s, Track t) {
    MainActivity a = s.a;
    int[] rating = {t.rating};
    Panel panel = new Panel(a, "별점과 분류 태그");
    panel.stars("별점", t.rating, n -> rating[0] = n);
    Panel.Field tags = panel.text("분류 태그", t.tags).hint("운동, 비 오는 날");
    Panel.Field note = panel.text("메모", t.note);
    Panel.Field alias = panel.text("가수의 다른 이름", t.alias).hint("가사를 찾을 때 함께 씁니다");
    Panel.Field group = panel.text("버전 묶음 이름", t.group).hint("이름이 같은 곡을 같은 노래로 봅니다");
    panel.show("저장", () -> {
      t.rating = rating[0];
      t.tags = tags.text();
      t.note = note.text();
      t.alias = alias.text();
      t.group = group.text();
      t.invalidate();
      a.library.save(t);
      a.render();
      return null;
    });
  }

  private static void cover(Studio s, Track t) {
    MainActivity a = s.a;
    s.confirm("앨범 전체에 이 표지 쓰기", t.albumLabel(), "바꾸기", () -> {
      Map<Track, String> old = new LinkedHashMap<>();
      for (Track one : a.library.tracks) if (one.albumLabel().equals(t.albumLabel()) && !one.art.equals(t.art)) {
        old.put(one, one.art);
        one.art = t.art;
        one.syncArt = "";
      }
      a.library.save();
      a.render();
      a.undo.show(String.format(a.tr("%d곡의 표지를 바꿨습니다"), old.size()), () -> {
        for (Map.Entry<Track, String> e : old.entrySet()) e.getKey().art = e.getValue();
        a.library.save();
        a.render();
      });
    });
  }
}
