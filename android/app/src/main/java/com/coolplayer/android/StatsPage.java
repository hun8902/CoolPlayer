package com.coolplayer.android;

import android.graphics.Typeface;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.util.*;

/** How much was heard and when: the chosen period, the one before it, and what was played most. */
final class StatsPage {
  private static final int[] SHOWN = {30, 26, 24, 10};
  final Studio s;
  final MainActivity a;
  private final long now = System.currentTimeMillis();
  private final Map<String, Track> songs = new HashMap<>();
  private List<Stats.Entry> all = new ArrayList<>();
  private int unit = Stats.WEEK, back, listed = 5;
  private Panel panel;

  StatsPage(Studio s) {
    this.s = s;
    a = s.a;
  }

  void show() {
    PlaybackTools tools = a.audioPanel.tools();
    if (tools != null && tools.player != null) tools.history.sync(tools.player, -1, tools.driving());
    List<Track> library = new ArrayList<>(a.library.tracks);
    for (Track t : library) songs.put(t.id, t);
    Listening.io.execute(() -> {
      try {
        List<Stats.Entry> read = Listening.entries(a, library);
        a.organizer.ui(() -> {
          all = read;
          panel = new Panel(a, "청취 통계");
          draw();
          panel.show();
        });
      } catch (RuntimeException e) {
        android.util.Log.w("CoolPlayer", "Listening history unavailable", e);
        a.toast("청취 기록을 열 수 없습니다.");
      }
    });
  }

  private Locale locale() {
    return Locale.forLanguageTag(AppLanguage.language(a));
  }

  private String date(Calendar c, String skeleton) {
    Locale l = locale();
    return new java.text.SimpleDateFormat(DateFormat.getBestDateTimePattern(l, skeleton), l).format(c.getTime());
  }

  private String title(Stats.Span span) {
    if (unit == Stats.ALL) return a.tr("지금까지");
    if (unit == Stats.YEAR) return date(span.start, "y");
    if (unit == Stats.MONTH) return date(span.start, "yMMMM");
    if (unit == Stats.DAY) return date(span.start, "MMMMdEEE");
    return date(span.start, "MMMd") + " – " + date(Stats.date(span.to), "MMMd");
  }

  private String mark(Stats.Span span) {
    if (unit == Stats.YEAR) return String.valueOf(span.start.get(Calendar.YEAR));
    if (unit == Stats.MONTH) return date(span.start, "MMM");
    return String.format(Locale.ROOT, "%d/%d", span.start.get(Calendar.MONTH) + 1, span.start.get(Calendar.DAY_OF_MONTH));
  }

  String spoken(long ms) {
    long minutes = ms / 60000;
    if (ms <= 0) return String.format(a.tr("%d분"), 0);
    if (minutes == 0) return a.tr("1분 미만");
    if (minutes < 60) return String.format(a.tr("%d분"), minutes);
    return minutes % 60 == 0 ? String.format(a.tr("%d시간"), minutes / 60)
        : String.format(a.tr("%1$d시간 %2$d분"), minutes / 60, minutes % 60);
  }

  /** Short enough to stand above a column. */
  private String brief(long ms) {
    long minutes = ms / 60000;
    if (ms > 0 && minutes == 0) return "<" + String.format(a.tr("%d분"), 1);
    return minutes < 60 ? String.format(a.tr("%d분"), minutes)
        : String.format(a.tr("%s시간"), minutes >= 600 ? String.valueOf(Math.round(minutes / 60.))
            : String.format(Locale.ROOT, "%.1f", minutes / 60.).replace(".0", ""));
  }

  private void draw() {
    LinearLayout box = panel.box;
    box.removeAllViews();
    Stats.Span span = Stats.span(unit, now, back);
    Stats.Sum sum = Stats.sum(all, span);
    panel.chips(new String[] {"하루", "한 주", "한 달", "한 해", "전체"}, i -> i == unit, true, (i, on) -> {
      unit = i;
      back = 0;
      listed = 5;
      draw();
    });
    a.space(box, 10);
    LinearLayout head = a.row();
    TextView name = a.text(title(span), 15, a.ink);
    name.setGravity(android.view.Gravity.CENTER);
    name.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
    if (unit != Stats.ALL) {
      head.addView(a.icon("left", a.tr("이전 기간"), () -> go(back + 1)));
      head.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
      TextView next = a.icon("right", a.tr("다음 기간"), () -> go(back - 1));
      next.setEnabled(back > 0);
      next.setAlpha(back > 0 ? 1 : .35f);
      head.addView(next);
      panel.view(head);
    }
    TextView total = a.text(spoken(sum.all.ms), 30, a.ink);
    total.setTypeface(null, Typeface.BOLD);
    total.setPadding(a.dp(4), a.dp(10), a.dp(4), a.dp(6));
    panel.view(total);
    panel.note(String.format(a.tr("%1$d번 재생 · 끝까지 %2$d번 · 건너뜀 %3$d번"),
        sum.all.plays, sum.all.complete, sum.all.skips));
    if (unit != Stats.ALL) panel.note(compare(sum));
    if (sum.all.ms == 0) panel.note(all.isEmpty()
        ? "아직 들은 기록이 없습니다. 음악을 들으면 여기에 쌓입니다." : "이 기간에는 들은 기록이 없습니다.");

    if (unit != Stats.ALL) {
      int first = all.isEmpty() ? Integer.MAX_VALUE : Collections.min(all, Comparator.comparingInt(e -> e.day)).day;
      int count = Math.max(back + 1, 7);
      while (count < SHOWN[unit] && Stats.span(unit, now, count - 1).from > first) count++;
      if (unit == Stats.YEAR) for (count = back + 1; count < SHOWN[unit]
          && Stats.span(unit, now, count - 1).from > first; count++);
      long[] values = new long[count];
      String[] below = new String[count], words = new String[count];
      for (int i = 0; i < count; i++) {
        Stats.Span each = Stats.span(unit, now, count - 1 - i);
        values[i] = Stats.sum(all, each).all.ms;
        below[i] = mark(each);
        words[i] = title(each);
      }
      int last = count - 1;
      panel.section("기간별 들은 시간");
      panel.view(new BarChart(a, values, below, words, last - back, true, this::brief, i -> go(last - i)));
      panel.note("막대를 누르면 그 기간을 볼 수 있습니다.");
    }
    if (sum.all.ms > 0) {
      String[] hours = new String[8], spoken = new String[8];
      for (int i = 0; i < 8; i++) {
        hours[i] = i * 3 + "–" + (i * 3 + 3);
        spoken[i] = String.format(a.tr("%1$d시부터 %2$d시까지"), i * 3, i * 3 + 3);
      }
      int peak = BarChart.highest(sum.slots);
      panel.section("하루 중 언제");
      panel.view(new BarChart(a, sum.slots, hours, spoken, peak, false, this::brief, i -> {}));
      panel.note(String.format(a.tr("가장 많이 들은 때는 %s입니다."), spoken[peak]));
    }
    if (unit != Stats.DAY && sum.all.ms > 0) {
      String[] days = new String[7], spoken = new String[7];
      Calendar monday = Stats.start(Stats.WEEK, now);
      for (int i = 0; i < 7; i++) {
        days[i] = date(monday, "ccc");
        spoken[i] = date(monday, "cccc");
        monday.add(Calendar.DATE, 1);
      }
      int peak = BarChart.highest(sum.week);
      panel.section("무슨 요일에");
      panel.view(new BarChart(a, sum.week, days, spoken, peak, false, this::brief, i -> {}));
      panel.note(String.format(a.tr("가장 많이 들은 요일은 %s입니다."), spoken[peak]));
    }
    lists(sum);
    panel.section("기록 관리");
    if (sum.all.ms > 0) panel.action("album", "이 기간을 이미지로 공유", () -> share(sum, title(span)));
    if (sum.all.ms > 0) panel.action("export", "이 기간을 표로 저장 (CSV)", () -> s.writeText("Listening.csv", csv(sum)));
    panel.action("trash", "청취 기록 지우기", this::erase);
  }

  private void go(int next) {
    if (next < 0 || next == back) return;
    back = next;
    listed = 5;
    draw();
  }

  private String compare(Stats.Sum sum) {
    long before = Stats.before(all, unit, now, back).all.ms, gap = sum.all.ms - before;
    String than = a.tr(new String[] {"전날", "앞 주", "앞 달", "앞 해"}[unit]);
    if (back == 0) than = String.format(a.tr("%s 같은 때까지"), than);
    if (before == 0) return String.format(a.tr("%s에는 들은 기록이 없습니다."), than);
    if (Math.abs(gap) < 60000) return String.format(a.tr("%s와 비슷하게 들었습니다."), than);
    return String.format(a.tr(gap > 0 ? "%1$s보다 %2$s 더 들었습니다." : "%1$s보다 %2$s 덜 들었습니다."),
        than, spoken(Math.abs(gap)));
  }

  private void share(Stats.Sum sum, String period) {
    List<Track> played = new ArrayList<>();
    for (Map.Entry<String, Stats.Tally> e : Stats.rank(sum.songs)) if (songs.get(e.getKey()) != null) played.add(songs.get(e.getKey()));
    List<String> best = new ArrayList<>(), singers = new ArrayList<>();
    best.add(a.tr("많이 들은 곡"));
    for (Track t : played.subList(0, Math.min(5, played.size()))) best.add(best.size() + "  " + t.title + " · " + t.artist);
    singers.add(a.tr("많이 들은 가수"));
    for (Map.Entry<String, Stats.Tally> e : Stats.rank(Stats.group(sum, id -> songs.containsKey(id) ? songs.get(id).artist : null)))
      if (singers.size() <= 5) singers.add(singers.size() + "  " + e.getKey());
    android.graphics.Bitmap card = ShareCards.recap(a, period, spoken(sum.all.ms),
        String.format(a.tr("%1$d곡을 %2$d번 들었습니다"), sum.songs.size(), sum.all.plays), Arrays.asList(best, singers), played);
    Panel look = new Panel(a, "이미지로 공유");
    android.widget.ImageView view = new android.widget.ImageView(a);
    view.setImageBitmap(card);
    view.setContentDescription(String.join(", ", best));
    look.box.addView(view, new LinearLayout.LayoutParams(-1, a.dp(420)));
    look.show("공유", () -> {
      ShareFiles.picture(a, card, AudioExport.safeName(period));
      return null;
    });
  }

  private void lists(Stats.Sum sum) {
    List<Track> played = new ArrayList<>();
    for (Map.Entry<String, Stats.Tally> e : Stats.rank(sum.songs)) {
      Track t = songs.get(e.getKey());
      if (t != null) played.add(t);
    }
    if (played.isEmpty()) return;
    panel.section("많이 들은 곡");
    LinearLayout card = a.pages.card();
    for (int i = 0; i < Math.min(listed, played.size()); i++) {
      int index = i;
      Track t = played.get(i);
      Stats.Tally n = sum.songs.get(t.id);
      row(card, i + 1, t, t.title, t.artist, n, () -> a.play(played, index));
    }
    panel.view(card);
    if (played.size() > listed) {
      a.space(panel.box, 8);
      panel.view(a.button("더 보기", () -> {
        listed += 15;
        draw();
      }));
    }
    group("많이 들은 가수", Stats.group(sum, id -> songs.containsKey(id) ? songs.get(id).artist : null), played,
        t -> t.artist, t -> "");
    group("많이 들은 앨범", Stats.group(sum, id -> songs.containsKey(id) && !songs.get(id).album.equals("앨범 없음")
        ? songs.get(id).albumLabel() : null), played, Track::albumLabel, t -> t.artist);
  }

  private void group(String heading, Map<String, Stats.Tally> of, List<Track> played,
      java.util.function.Function<Track, String> key, java.util.function.Function<Track, String> under) {
    List<Map.Entry<String, Stats.Tally>> best = Stats.rank(of);
    if (best.isEmpty()) return;
    panel.section(heading);
    LinearLayout card = a.pages.card();
    for (int i = 0; i < Math.min(5, best.size()); i++) {
      String name = best.get(i).getKey();
      List<Track> theirs = new ArrayList<>();
      for (Track t : played) if (key.apply(t).equals(name)) theirs.add(t);
      Track cover = theirs.stream().filter(t -> !t.art.isEmpty()).findFirst().orElse(theirs.get(0));
      boolean album = !under.apply(cover).isEmpty();
      row(card, i + 1, cover, album ? cover.album : name, under.apply(cover), best.get(i).getValue(),
          () -> s.preview(album ? cover.album : name, theirs));
    }
    panel.view(card);
  }

  private void row(LinearLayout card, int rank, Track cover, String title, String under, Stats.Tally n, Runnable run) {
    LinearLayout row = a.row();
    row.setMinimumHeight(a.dp(64));
    row.setPadding(a.dp(10), a.dp(8), a.dp(12), a.dp(8));
    row.setBackground(a.pages.ripple(14));
    TextView place = a.text(String.valueOf(rank), 14, a.muted);
    place.setGravity(android.view.Gravity.CENTER);
    row.addView(place, new LinearLayout.LayoutParams(a.dp(24), -2));
    ImageView art = new ImageView(a);
    art.setScaleType(ImageView.ScaleType.CENTER_CROP);
    art.setBackground(a.shape(a.card, 9));
    art.setClipToOutline(true);
    a.artwork(art, cover);
    LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(a.dp(44), a.dp(44));
    at.setMarginStart(a.dp(6));
    row.addView(art, at);
    LinearLayout names = a.column();
    names.setPadding(a.dp(12), 0, 0, 0);
    TextView main = a.text("", 15, a.ink);
    main.setText(title);
    main.setMaxLines(2);
    main.setEllipsize(TextUtils.TruncateAt.END);
    names.addView(main);
    TextView detail = a.text("", 12, a.muted);
    detail.setText((under.isEmpty() ? "" : under + " · ") + spoken(n.ms) + " · " + String.format(a.tr("%d번"), n.plays));
    detail.setMaxLines(2);
    a.space(names, 3);
    names.addView(detail);
    row.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
    row.setContentDescription(rank + ". " + title + ", " + detail.getText());
    row.setOnClickListener(v -> run.run());
    card.addView(row);
  }

  String csv(Stats.Sum sum) {
    StringBuilder b = new StringBuilder("\ufefftitle,artist,album,plays,complete,skips,seconds\n");
    for (Map.Entry<String, Stats.Tally> e : Stats.rank(sum.songs)) {
      Track t = songs.get(e.getKey());
      if (t == null) continue;
      Stats.Tally n = e.getValue();
      b.append(Discovery.cell(t.title)).append(',').append(Discovery.cell(t.artist)).append(',')
          .append(Discovery.cell(t.album)).append(',').append(n.plays).append(',').append(n.complete)
          .append(',').append(n.skips).append(',').append(n.ms / 1000).append('\n');
    }
    return b.toString();
  }

  private void erase() {
    s.confirm("청취 기록을 모두 지울까요?", "통계와 자동으로 고른 음악이 처음부터 다시 시작됩니다. 되돌릴 수 없습니다. 곡과 재생목록은 그대로입니다.",
        "모두 삭제", () -> {
          PlaybackTools live = a.audioPanel.tools();
          if (live != null && live.player != null) live.history.reset(live.player);
          Listening.io.execute(() -> {
            try {
              Listening.clear(a);
              a.organizer.ui(() -> {
                all = new ArrayList<>();
                back = 0;
                draw();
                a.toast("청취 기록을 지웠습니다");
              });
            } catch (RuntimeException e) {
              a.toast("청취 기록을 지우지 못했습니다");
            }
          });
        });
  }
}
