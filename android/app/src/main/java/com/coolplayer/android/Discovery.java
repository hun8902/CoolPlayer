package com.coolplayer.android;

import android.text.*;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.util.*;

/** Lists that fill themselves: ready-made mixes, the listener's own rules and songs like this one. */
final class Discovery {
  private static final String RULE = "studio.rule.";
  /** Listening history as last read. The list tab draws from this without waiting for the database. */
  private static volatile Listening.Report known;
  private static long knownAt;
  private static boolean reading;

  final MainActivity a;
  final Studio s;

  Discovery(Studio studio) {
    a = studio.a;
    s = studio;
  }

  /** Smart lists by name, in reading order. */
  List<String> names() {
    List<String> names = new ArrayList<>();
    for (String k : s.prefs().getAll().keySet()) if (k.startsWith(RULE)) names.add(k.substring(RULE.length()));
    names.sort(String.CASE_INSENSITIVE_ORDER);
    return names;
  }

  SmartList rule(String name) {
    String saved = s.get("rule." + name);
    return saved.isEmpty() ? null : SmartList.parse(saved);
  }

  /**
   * The songs that fit now. Runs on the main thread and needs no database; call {@link #refresh}
   * so that conditions on listening history are up to date.
   */
  List<Track> tracks(String name) {
    SmartList rule = rule(name);
    if (rule == null) return new ArrayList<>();
    Listening.Report r = known;
    return rule.select(a.library.tracks, r == null ? new Listening.Report() : r, System.currentTimeMillis());
  }

  String describe(String name) {
    SmartList rule = rule(name);
    return rule == null ? "" : rule.describe(a);
  }

  /** Reads the history again when it is over a minute old, then calls back on the main thread. */
  void refresh(Runnable changed) {
    long now = android.os.SystemClock.elapsedRealtime();
    if (reading || known != null && now - knownAt < 60000) return;
    reading = true;
    List<Track> songs = new ArrayList<>(a.library.tracks);
    Listening.io.execute(() -> {
      try {
        known = Listening.read(a, songs, System.currentTimeMillis());
      } catch (RuntimeException e) {
        android.util.Log.w("CoolPlayer", "Listening history unavailable", e);
      }
      a.handler.post(() -> {
        reading = false;
        knownAt = android.os.SystemClock.elapsedRealtime();
        if (!a.destroyed) changed.run();
      });
    });
  }

  static void forget() {
    known = null;
  }

  void open(String name) {
    SmartList rule = rule(name);
    if (rule == null) return;
    s.report(new ArrayList<>(a.library.tracks), r -> {
      known = r;
      knownAt = android.os.SystemClock.elapsedRealtime();
      s.preview(name, tracks(name));
    });
  }

  /** @param undo shows the way back: the sheet's own bar, or the one at the bottom of the app */
  void remove(String name, SheetDialog sheet, Runnable changed) {
    String saved = s.get("rule." + name);
    s.put("rule." + name, "");
    changed.run();
    SheetUndo.show(a, sheet, "스마트 목록을 지웠습니다", () -> {
      s.put("rule." + name, saved);
      changed.run();
    });
  }

  void show() {
    Panel panel = new Panel(a, "음악 추천");
    SheetDialog[] sheet = new SheetDialog[1];
    Runnable[] draw = new Runnable[1];
    draw[0] = () -> {
      panel.box.removeAllViews();
      panel.section("내 스마트 목록");
      List<String> names = names();
      if (names.isEmpty()) panel.note("가수, 장르, 별점 같은 조건을 정해 두면 맞는 곡이 저절로 모입니다.");
      for (String name : names)
        panel.view(new SheetRow(a, "playlist", name,
            String.format(a.tr("%d곡"), tracks(name).size()) + " · " + describe(name), () -> open(name))
            .key("edit", name + " " + a.tr("조건 바꾸기"), () -> edit(name, draw[0]))
            .key("trash", name + " " + a.tr("삭제"), () -> remove(name, sheet[0], () -> {
              draw[0].run();
              a.render();
            })).view);
      panel.action("add", "스마트 목록 만들기", () -> edit("", draw[0]));
      panel.section("바로 듣기");
      pick(panel, Listening.MIXES, this::mix);
      Track seed = a.current();
      panel.section(a.tr("지금 곡에서 이어 듣기") + (seed == null ? "" : " · " + seed.title));
      if (seed == null) panel.note("곡을 재생하면 그 곡과 어울리는 음악을 골라 줍니다.");
      else pick(panel, RADIO, this::radio);
      panel.section("더 보기");
      panel.action("search", "문장으로 곡 찾기", () -> MusicQuery.show(s));
      panel.action("history", "청취 통계", () -> new StatsPage(s).show());
    };
    draw[0].run();
    sheet[0] = panel.show();
    refresh(() -> {
      if (sheet[0].isShowing()) draw[0].run();
    });
  }

  private void pick(Panel panel, String[] names, java.util.function.IntConsumer run) {
    Panel.Flow keys = new Panel.Flow(a);
    for (int i = 0; i < names.length; i++) {
      int index = i;
      keys.addView(a.button(names[i], () -> run.accept(index)));
    }
    panel.view(keys);
  }

  void mix(int type) {
    PlaybackTools tools = a.audioPanel.tools();
    if (tools != null) tools.history.sync(tools.player, -1, tools.driving());
    Track current = a.current();
    List<Track> songs = new ArrayList<>(a.library.tracks);
    s.report(songs, r -> {
      List<Track> list = r.mix(songs, type, current, System.currentTimeMillis());
      list.removeIf(t -> t.missing || a.library.find(t.id) == null);
      if (list.isEmpty()) a.toast(type == 6 ? "지금 곡과 비슷한 곡을 찾지 못했습니다" : "조건에 맞는 곡이 아직 없습니다.");
      else s.preview(a.tr(Listening.MIXES[type]), list);
    });
  }

  void edit(String name) {
    edit(name, () -> {});
  }

  /** @param name empty for a new list */
  void edit(String name, Runnable done) {
    SmartList old = name.isEmpty() ? null : rule(name);
    String[] v = old == null ? new SmartList().v : old.v.clone();
    Panel panel = new Panel(a, name.isEmpty() ? "스마트 목록 만들기" : "스마트 목록 바꾸기");
    TextView count = a.text("", 15, a.accent);
    count.setTypeface(null, android.graphics.Typeface.BOLD);
    count.setPadding(a.dp(4), a.dp(6), a.dp(4), a.dp(6));
    count.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
    Runnable tally = () -> {
      Listening.Report r = known;
      count.setText(String.format(a.tr("지금 맞는 곡 %d곡"), new SmartList(v)
          .select(a.library.tracks, r == null ? new Listening.Report() : r, System.currentTimeMillis()).size()));
    };
    Runnable changed = () -> {
      a.handler.removeCallbacks(tally);
      a.handler.postDelayed(tally, 250);
    };
    Panel.Field title = panel.text("목록 이름", v[SmartList.NAME]);
    title.rule(text -> text.isEmpty() ? "이름을 입력해 주세요"
        : !text.equals(name) && !s.get("rule." + text).isEmpty() ? "같은 이름이 있습니다. 다른 이름을 입력해 주세요"
        : !text.equals(name) && a.library.playlists.containsKey(text) ? "같은 이름의 재생목록이 있습니다" : null);
    panel.view(count);
    panel.note("비워 둔 조건은 따지지 않습니다. 여러 개를 쓰려면 쉼표로 나눠 주세요.");
    String[] labels = {"가수", "앨범", "장르", "태그"};
    for (int i = 0; i < 4; i++) {
      int at = SmartList.ARTIST + i;
      Panel.Field field = panel.text(labels[i], v[at]);
      List<String> common = common(at);
      if (!common.isEmpty()) {
        a.space(panel.box, 8);
        Panel.Flow keys = new Panel.Flow(a);
        for (String word : common) {
          TextView key = a.button(word, () -> {
            List<String> all = new ArrayList<>();
            for (String part : field.text().split(",")) if (!part.trim().isEmpty()) all.add(part.trim());
            if (!all.remove(word)) all.add(word);
            field.input.setText(String.join(", ", all));
          });
          key.setText(word);
          keys.addView(key);
        }
        panel.view(keys);
      }
      field.input.addTextChangedListener(new TextWatcher() {
        public void beforeTextChanged(CharSequence t, int start, int n, int after) {}
        public void onTextChanged(CharSequence t, int start, int before, int n) {}
        public void afterTextChanged(Editable t) {
          v[at] = t.toString().trim();
          changed.run();
        }
      });
    }
    a.space(panel.box, 8);
    panel.stars("최소 별점", num(v[SmartList.STARS]), n -> put(v, SmartList.STARS, n, changed));
    panel.toggle("즐겨찾기한 곡만", num(v[SmartList.HEARTS]) > 0,
        on -> put(v, SmartList.HEARTS, on ? 1 : 0, changed));
    java.util.function.IntFunction<String> beat = n -> n == 39 ? "제한 없음" : n + " BPM";
    panel.slider("빠르기 최소", pace(v[SmartList.BPM_MIN]), 39, 220, beat,
        n -> put(v, SmartList.BPM_MIN, n == 39 ? 0 : n, changed));
    panel.slider("빠르기 최대", pace(v[SmartList.BPM_MAX]), 39, 220, beat,
        n -> put(v, SmartList.BPM_MAX, n == 39 ? 0 : n, changed));
    panel.note("빠르기는 1분에 몇 박자인지입니다. 음량 평준화의 '전체 곡 분석'을 마친 곡만 알 수 있습니다.");
    java.util.function.IntFunction<String> length = n -> n == 0 ? "제한 없음" : Library.time(n * 30000L);
    panel.slider("길이 최소", Math.min(40, num(v[SmartList.SHORTEST]) / 30), 0, 40, length,
        n -> put(v, SmartList.SHORTEST, n * 30, changed));
    panel.slider("길이 최대", Math.min(40, (num(v[SmartList.LONGEST]) + 29) / 30), 0, 40, length,
        n -> put(v, SmartList.LONGEST, n * 30, changed));
    panel.slider("최근에 들은 곡 빼기", Math.min(180, num(v[SmartList.REST_DAYS])), 0, 180,
        n -> n == 0 ? "빼지 않음" : String.format(a.tr("%d일 안에 들은 곡"), n),
        n -> put(v, SmartList.REST_DAYS, n, changed));
    panel.choice("순서", SmartList.SORTS, Math.min(SmartList.SORTS.length - 1, num(v[SmartList.SORT])),
        n -> put(v, SmartList.SORT, n, changed));
    panel.slider("최대 곡 수", Math.min(40, (num(v[SmartList.MOST]) + 4) / 5), 0, 40,
        n -> n == 0 ? "제한 없음" : String.format(a.tr("%d곡"), n * 5),
        n -> put(v, SmartList.MOST, n * 5, changed));
    tally.run();
    refresh(tally);
    panel.show("저장", () -> {
      int low = num(v[SmartList.BPM_MIN]), high = num(v[SmartList.BPM_MAX]);
      if (high > 0 && low > high) return "빠르기 최소가 최대보다 큽니다";
      low = num(v[SmartList.SHORTEST]);
      high = num(v[SmartList.LONGEST]);
      if (high > 0 && low > high) return "길이 최소가 최대보다 깁니다";
      v[SmartList.NAME] = title.text();
      if (!name.isEmpty() && !name.equals(title.text())) s.put("rule." + name, "");
      s.put("rule." + title.text(), new SmartList(v).save());
      done.run();
      a.render();
      a.toast("저장했습니다. 맞는 곡이 생기면 저절로 들어갑니다");
      return null;
    });
  }

  private static void put(String[] v, int at, int value, Runnable changed) {
    v[at] = value == 0 ? "" : String.valueOf(value);
    changed.run();
  }

  private static int pace(String v) {
    return Math.max(39, Math.min(220, num(v)));
  }

  /** The words the library uses most, offered so that nothing has to be spelled out. */
  private List<String> common(int field) {
    if (field == SmartList.ALBUM) return Collections.emptyList();
    Map<String, Integer> seen = new HashMap<>();
    for (Track t : a.library.tracks)
      for (String part : (field == SmartList.ARTIST ? t.artist : field == SmartList.GENRE ? t.genre : t.tags).split(","))
        if (!part.trim().isEmpty() && !part.trim().equals("알 수 없는 아티스트")) seen.merge(part.trim(), 1, Integer::sum);
    List<String> out = new ArrayList<>(seen.keySet());
    out.sort(Comparator.comparingInt((String w) -> -seen.get(w)).thenComparing(w -> w));
    return out.subList(0, Math.min(6, out.size()));
  }

  static int num(String v) {
    return v.matches("\\d{1,6}") ? Integer.parseInt(v) : 0;
  }

  static boolean matches(Track t, Listening.Row r, String[] v, long now) {
    return new SmartList(v).matches(t, r, now);
  }

  static final String[] RADIO = {
    "비슷한 음악", "아직 안 들은 비슷한 음악", "같은 가수의 숨은 곡", "좋아하는 곡의 다른 버전", "한동안 안 들은 곡", "이 시간에 듣던 곡"
  };

  void radio(int type) {
    Track seed = a.current();
    if (seed == null) {
      a.toast("먼저 곡을 재생해 주세요.");
      return;
    }
    List<Track> songs = new ArrayList<>(a.library.tracks);
    s.report(songs, r -> {
      long now = System.currentTimeMillis();
      String name = a.tr(RADIO[type]);
      songs.removeIf(t -> t.missing || type == 1 && r.get(t.id).plays > 0);
      if (type == 0 || type == 1 || type == 4) {
        s.preview(name, r.mix(songs, type == 4 ? 2 : 6, seed, now));
        return;
      }
      Set<String> liked = new HashSet<>();
      for (Track t : songs) if (t.favorite) liked.add(Studio.version(t));
      songs.removeIf(t -> t == seed || switch (type) {
        case 2 -> !t.artist.equalsIgnoreCase(seed.artist);
        case 3 -> t.favorite || !liked.contains(Studio.version(t));
        default -> r.get(t.id).slot <= 0;
      });
      songs.sort(Comparator.comparingInt(t -> type == 5 ? -r.get(t.id).slot : r.get(t.id).plays));
      s.preview(name, songs);
    });
  }

  static String cell(String v) {
    v = v.replace("\n", " ").replace("\r", " ");
    if (!v.trim().isEmpty() && "=+-@".indexOf(v.trim().charAt(0)) >= 0) v = "'" + v;
    return "\"" + v.replace("\"", "\"\"") + "\"";
  }

}
