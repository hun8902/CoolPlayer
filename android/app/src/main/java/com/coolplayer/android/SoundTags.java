package com.coolplayer.android;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.tensorflow.lite.Interpreter;

final class SoundTags {
  final String[] labels;
  final double[] score = new double[521];
  final List<String> scenes = new ArrayList<>();
  int windows;

  SoundTags(Context c, Melody pcm, AtomicBoolean cancel) throws Exception {
    try (InputStream in = c.getAssets().open("yamnet_labels.txt")) {
      labels = new String(Library.readBytes(in, 32000), StandardCharsets.UTF_8).split("\\r?\\n");
    }
    ByteBuffer model;
    try (InputStream in = c.getAssets().open("yamnet.tflite")) {
      byte[] weights = Library.readBytes(in, 6000000);
      model = ByteBuffer.allocateDirect(weights.length).order(ByteOrder.nativeOrder());
      model.put(weights);
      model.rewind();
    }
    try (Interpreter engine = new Interpreter(model, new Interpreter.Options().setNumThreads(2))) {
      int n = engine.getInputTensor(0).numElements();
      if (n < 8000
          || n > 64000
          || labels.length != 521
          || engine.getOutputTensor(0).numElements() != 521) throw new IOException();
      ByteBuffer samples = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder());
      ByteBuffer out = ByteBuffer.allocateDirect(521 * 4).order(ByteOrder.nativeOrder());
      for (int pos = 0; pos < pcm.count; pos += n) {
        AudioExport.check(cancel);
        samples.rewind();
        out.rewind();
        for (int j = pos; j < pos + n; j++)
          samples.putFloat(j < pcm.count ? pcm.pcm[j] / 32768f : 0);
        samples.rewind();
        engine.run(samples, out);
        for (int i = 0; i < 521; i++) score[i] += out.getFloat(i * 4);
        if (scenes.size() < 40) {
          String kind =
              out.getFloat(62 * 4) > .35
                  ? "박수"
                  : out.getFloat(61 * 4) > .45 ? "환호" : out.getFloat(0) > .65 ? "말소리" : "";
          if (!kind.isEmpty()) scenes.add(Library.time(pos * 1000L / 16000) + " " + AppLanguage.text(c, kind));
        }
        windows++;
      }
      for (int i = 0; i < 521; i++) score[i] /= Math.max(1, windows);
    }
  }

  List<Integer> top(int from, int to) {
    List<Integer> ids = new ArrayList<>();
    for (int i = from; i <= to; i++) if (score[i] >= .005) ids.add(i);
    ids.sort(Comparator.comparingDouble(i -> -score[i]));
    return ids.subList(0, Math.min(3, ids.size()));
  }

  /** The genre when one stands out, otherwise -1. */
  int genre() {
    List<Integer> ids = top(211, 259);
    ids = new ArrayList<>(ids);
    ids.removeIf(i -> STYLE.contains(i) || score[i] < .03);
    return ids.isEmpty() ? -1 : ids.get(0);
  }

  /** Ways of singing rather than genres. */
  private static final Set<Integer> STYLE = new HashSet<>(Arrays.asList(213, 247, 249, 250, 259));

  // Model order: sounds 134 to 210, genres 211 to 259.
  private static final String[] NAMES = (
      "현악기|기타|일렉트릭 기타|베이스 기타|어쿠스틱 기타|슬라이드 기타|기타 태핑|기타 스트로크|밴조|시타르|만돌린|치터|우쿨렐레|건반악기|피아노"
          + "|전자 피아노|오르간|전자 오르간|해먼드 오르간|신시사이저|샘플러|하프시코드|타악기|드럼 세트|드럼 머신|드럼|스네어 드럼|림샷|드럼 롤"
          + "|베이스 드럼|팀파니|타블라|심벌즈|하이햇|우드 블록|탬버린|래틀|마라카스|징|튜블러 벨|말렛 타악기|마림바·실로폰|글로켄슈필|비브라폰|스틸팬"
          + "|오케스트라|금관악기|호른|트럼펫|트롬본|활로 켜는 현악기|현악 합주|바이올린|피치카토|첼로|콘트라베이스|목관악기|플루트|색소폰|클라리넷"
          + "|하프|종|교회 종|징글벨|자전거 벨|소리굽쇠|차임|풍경|종 연주|하모니카|아코디언|백파이프|디저리두|쇼파르|테레민|싱잉볼|스크래치"
          + "|팝|힙합|비트박스|록|헤비메탈|펑크 록|그런지|프로그레시브 록|로큰롤|사이키델릭 록|R&B|소울|레게|컨트리|스윙|블루그래스|펑크(Funk)|포크"
          + "|중동 음악|재즈|디스코|클래식|오페라|일렉트로닉|하우스|테크노|덥스텝|드럼 앤 베이스|일렉트로니카|EDM|앰비언트|트랜스|라틴|살사|플라멩코"
          + "|블루스|동요|뉴에이지|성악·보컬|아카펠라|아프리카 음악|아프로비트|CCM|가스펠|아시아 음악|카르나틱|볼리우드|스카|전통 음악").split("\\|");
  /** What music files usually say, so other apps group the songs the same way. */
  private static final String[] GENRES = (
      "Pop|Hip-Hop|Beatboxing|Rock|Heavy Metal|Punk Rock|Grunge|Progressive Rock|Rock & Roll|Psychedelic Rock|R&B|Soul|Reggae|Country|Swing"
          + "|Bluegrass|Funk|Folk|Middle Eastern|Jazz|Disco|Classical|Opera|Electronic|House|Techno|Dubstep|Drum & Bass|Electronica|Dance|Ambient"
          + "|Trance|Latin|Salsa|Flamenco|Blues|Children's Music|New Age|Vocal|A Cappella|African|Afrobeat|Christian|Gospel|Asian|Carnatic"
          + "|Bollywood|Ska|Traditional").split("\\|");

  static String name(int id) { return NAMES[id - 134]; }

  static String genreTag(int id) { return GENRES[id - 211]; }

  String describe(MainActivity a, List<Integer> ids) {
    StringBuilder b = new StringBuilder();
    for (int i : ids) b.append(a.tr(name(i))).append("  ").append(Math.round(score[i] * 100)).append("%\n");
    return ids.isEmpty() ? a.tr("뚜렷한 후보 없음") + "\n" : b.toString();
  }

  private static Melody listen(MainActivity a, Library.Track t, int seconds, AtomicBoolean stop) throws Exception {
    long whole = Math.max(0, t.duration);
    // The middle tells more about a song than its intro.
    long skip = seconds < 90 && whole > seconds * 2000L ? whole / 3 : 0;
    int length = whole > 0 ? (int) Math.min(seconds, (whole - skip + 999) / 1000) : seconds;
    return Melody.decode(a, Uri.parse(t.uri), t.startMs + skip, length, stop);
  }

  static void show(Studio s, Library.Track t) {
    MainActivity a = s.a;
    AtomicBoolean stop = new AtomicBoolean();
    SheetDialog d =
        new SheetDialog.Builder(a)
            .setTitle("장르와 악기 알아보는 중")
            .setMessage("곡의 앞부분을 최대 90초 듣습니다. 소리는 이 기기 안에서만 살펴봅니다.")
            .setNegativeButton("중지", (x, w) -> stop.set(true))
            .show();
    d.setOnCancelListener(x -> stop.set(true));
    new Thread(() -> {
      try {
        SoundTags result = new SoundTags(a, listen(a, t, 90, stop), stop);
        a.organizer.ui(() -> {
          d.dismiss();
          if (!stop.get()) result(s, t, result);
        });
      } catch (Exception | LinkageError e) {
        a.organizer.ui(d::dismiss);
        if (!stop.get()) a.toast("이 파일의 소리를 읽을 수 없습니다");
      }
    }, "sound-tags").start();
  }

  private static void result(Studio s, Library.Track t, SoundTags found) {
    MainActivity a = s.a;
    List<Integer> genres = found.top(211, 259), sounds = found.top(134, 210);
    Panel panel = new Panel(a, t.title);
    panel.section("장르");
    if (genres.isEmpty()) panel.note("뚜렷한 후보 없음");
    else {
      panel.note(a.tr("누르면 이 곡의 장르로 저장합니다.") + (t.genre.isEmpty() ? "" : "\n" + a.tr("지금 장르") + " · " + t.genre));
      panel.chips(genres.stream().map(i -> a.tr(name(i)) + "  " + Math.round(found.score[i] * 100) + "%").toArray(String[]::new),
          i -> genreTag(genres.get(i)).equals(t.genre), true, (i, on) -> set(a, t, genreTag(genres.get(i)), t.tags));
    }
    panel.section("악기");
    if (sounds.isEmpty()) panel.note("뚜렷한 후보 없음");
    else {
      panel.note("누르면 분류 태그에 더하거나 뺍니다.");
      panel.chips(sounds.stream().map(i -> a.tr(name(i)) + "  " + Math.round(found.score[i] * 100) + "%").toArray(String[]::new),
          i -> tags(t).contains(a.tr(name(sounds.get(i)))), false, (i, on) -> {
            List<String> all = tags(t);
            String tag = a.tr(name(sounds.get(i)));
            all.remove(tag);
            if (on) all.add(tag);
            set(a, t, t.genre, String.join(",", all));
          });
    }
    if (!found.scenes.isEmpty()) panel.section("들린 소리").note(String.join("\n", found.scenes));
    panel.note("소리만 듣고 짐작한 결과라 실제와 다를 수 있습니다.");
    panel.action("export", "결과를 파일로 저장", () -> s.writeText("SoundTags.txt",
        t.title + "\n\n" + a.tr("장르") + "\n" + found.describe(a, genres) + "\n" + a.tr("악기") + "\n"
            + found.describe(a, sounds) + "\n" + String.join("\n", found.scenes)));
    panel.show();
  }

  private static List<String> tags(Library.Track t) {
    List<String> all = new ArrayList<>();
    for (String tag : t.tags.split(",")) if (!tag.trim().isEmpty()) all.add(tag.trim());
    return all;
  }

  private static void set(MainActivity a, Library.Track t, String genre, String tags) {
    if (!t.genre.equals(genre)) t.editedFields |= 128;
    t.genre = genre;
    t.tags = tags;
    t.invalidate();
    a.library.save(t);
    a.render();
  }

  static void missing(Studio s) {
    List<Library.Track> songs = new ArrayList<>(s.a.library.tracks);
    fill(s, songs);
  }

  /** Suggests a genre for the chosen songs that have none. Nothing changes before the list is accepted. */
  static void fill(Studio s, List<Library.Track> chosen) {
    MainActivity a = s.a;
    List<Library.Track> songs = new ArrayList<>();
    for (Library.Track t : chosen) if (t.genre.isEmpty() && !t.missing && !t.video) songs.add(t);
    if (songs.isEmpty()) {
      a.toast("장르가 비어 있는 곡이 없습니다");
      return;
    }
    s.confirm("빠진 장르 채우기", String.format(a.tr("장르가 비어 있는 곡이 %d곡 있습니다. 곡마다 30초씩 듣고 장르를 짐작합니다. 저장하기 전에 결과를 확인할 수 있습니다."),
        songs.size()), "시작", () -> listen(s, songs));
  }

  private static void listen(Studio s, List<Library.Track> songs) {
    MainActivity a = s.a;
    AtomicBoolean stop = new AtomicBoolean();
    Waiting view = new Waiting(a, "장르를 알아보는 중", "그만 듣고 결과 보기", stop);
    new Thread(() -> {
      Map<Library.Track, String> found = new LinkedHashMap<>();
      for (int i = 0; i < songs.size() && !stop.get(); i++) {
        Library.Track t = songs.get(i);
        view.at(i, songs.size(), t.title);
        try {
          int id = new SoundTags(a, listen(a, t, 30, stop), stop).genre();
          if (id >= 0) found.put(t, genreTag(id));
        } catch (Exception | LinkageError e) {
          if (!stop.get()) android.util.Log.w("CoolPlayer", "No genre", e);
        }
      }
      a.organizer.ui(() -> {
        view.close();
        if (view.left) return;
        if (found.isEmpty()) a.toast("장르를 짐작할 수 있는 곡이 없습니다");
        else accept(s, found);
      });
    }, "genres").start();
  }

  static void accept(Studio s, Map<Library.Track, String> found) {
    MainActivity a = s.a;
    Set<Library.Track> off = new HashSet<>();
    Panel panel = new Panel(a, "찾은 장르");
    panel.note(String.format(a.tr("%d곡의 장르를 찾았습니다. 맞지 않는 곡은 끄세요. 앱 안의 정보만 바뀌고 원본 파일은 그대로 둡니다."), found.size()));
    int shown = 0;
    for (Map.Entry<Library.Track, String> e : found.entrySet()) {
      if (++shown > 200) {
        panel.note(String.format(a.tr("나머지 %d곡도 함께 저장합니다."), found.size() - 200));
        break;
      }
      panel.toggle(e.getValue() + " · " + e.getKey().title, true, on -> { if (on) off.remove(e.getKey()); else off.add(e.getKey()); });
    }
    panel.show("저장", () -> {
      found.keySet().removeAll(off);
      if (found.isEmpty()) return "저장할 곡이 없습니다";
      Map<Library.Track, Integer> before = new HashMap<>();
      found.forEach((t, genre) -> {
        if (a.library.find(t.id) != t || !t.genre.isEmpty()) return;
        before.put(t, t.editedFields);
        t.genre = genre;
        t.editedFields |= 128;
        t.invalidate();
      });
      a.library.save();
      a.render();
      a.undo.show(String.format(a.tr("%d곡의 장르를 저장했습니다"), before.size()), () -> {
        before.forEach((t, fields) -> {
          t.genre = "";
          t.editedFields = fields;
          t.invalidate();
        });
        a.library.save();
        a.render();
      });
      return null;
    });
  }
}
