package com.coolplayer.android;

import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.util.*;
import java.util.concurrent.Future;

/** The list remains mounted while looking at a song, changing filters or opening an editor. */
final class LyricsLibraryPage {
  final MainActivity a;
  boolean progress;
  String scope = "보관함 전체", filter = "", query = "";
  private Set<String> selected;
  private ListView list;
  private int position, offset, generation;
  private Future<?> task;
  private final Runnable reload = this::load;
  private LinearLayout body, controls, filters;
  private TextView message, bulk, scopeButton, clearFilter;
  private ProgressBar spinner;
  private TrackList adapter;
  private LyricTools.Audit audit;
  private static final String TIME = "시간 문제";

  LyricsLibraryPage(MainActivity activity) { a = activity; }

  void reset(String title, List<Track> tracks) {
    scope = title;
    selected = null;
    if (tracks != null && tracks != a.library.tracks) {
      selected = new LinkedHashSet<>();
      for (Track t : tracks) if (t != null) selected.add(t.id);
    }
    query = filter = "";
    position = offset = 0;
    audit = null;
  }

  boolean visible() {
    return a.pages.inLyrics && !a.now && !a.destroyed && body != null && a.body == body;
  }

  void changed() {
    if (!visible() || progress) return;
    a.handler.removeCallbacks(reload);
    a.handler.postDelayed(reload, 350);
  }

  void render(LinearLayout host) {
    generation++;
    if (task != null) task.cancel(true);
    a.handler.removeCallbacks(reload);
    body = host;
    LinearLayout tabs = a.row();
    tabs.setPadding(a.dp(3), a.dp(3), a.dp(3), a.dp(3));
    tabs.setBackground(a.shape(a.card, 15));
    for (boolean jobs : new boolean[]{false, true}) {
      TextView b = a.pages.link(jobs ? "history" : "lyrics", jobs ? "검색 현황" : "보관함", () -> {
        if (jobs == progress) return;
        progress = jobs;
        a.render();
      });
      b.setSelected(jobs == progress);
      if (b.isSelected()) b.setBackground(a.dockSurface(13));
      b.setTextColor(b.isSelected() ? a.accent : a.ink);
      tabs.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
    }
    host.addView(tabs);
    a.space(host, 8);
    list = new ListView(a);
    list.setDivider(null);
    list.setItemsCanFocus(true);
    list.setVerticalScrollBarEnabled(true);
    list.setClipToPadding(false);
    controls = a.column();
    list.addHeaderView(controls, null, false);
    host.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    adapter = new TrackList();
    list.setAdapter(adapter);
    if (progress) {
      a.lyricTools.renderProgress(controls, adapter);
      return;
    }
    LinearLayout actions = a.row();
    scopeButton = a.pages.link("folder", scope, a.lyricTools::scope);
    scopeButton.setSingleLine();
    scopeButton.setEllipsize(TextUtils.TruncateAt.END);
    scopeButton.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
    actions.addView(scopeButton, new LinearLayout.LayoutParams(0, -2, 1));
    TextView options = a.pages.link("sort", "필터", this::chooseFilter);
    options.setEnabled(false);
    options.setAlpha(.55f);
    filterOptions = options;
    actions.addView(options);
    controls.addView(actions);
    filters = a.row();
    controls.addView(filters);
    a.space(controls, 12);
    a.pages.search(controls, "곡명 또는 가수 검색", query, term -> { query = term; update(true); });
    a.space(controls, 8);
    bulk = a.button("", this::search);
    bulk.setBackground(a.shape(a.accent, 15));
    bulk.setTextColor(a.bg);
    bulk.setCompoundDrawablePadding(a.dp(6));
    bulk.setCompoundDrawablesRelativeWithIntrinsicBounds(new PlayerGlyph("download", a.bg, a.dp(18)), null, null, null);
    bulk.setVisibility(View.GONE);
    controls.addView(bulk);
    a.space(controls, 8);
    spinner = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    spinner.setIndeterminate(true);
    controls.addView(spinner, new LinearLayout.LayoutParams(-1, a.dp(8)));
    message = a.text("가사를 확인하는 중입니다", 13, a.muted);
    message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    message.setPadding(a.dp(4), a.dp(8), 0, a.dp(4));
    controls.addView(message);
    clearFilter = a.pages.link("close", "필터 해제", () -> {
      filter = "";
      update(true);
    });
    clearFilter.setVisibility(View.GONE);
    controls.addView(clearFilter);
    load();
  }

  private TextView filterOptions;

  private void load() {
    if (!visible() || progress) return;
    int token = ++generation;
    if (task != null) task.cancel(true);
    spinner.setVisibility(View.VISIBLE);
    filterOptions.setEnabled(false);
    filterOptions.setAlpha(.55f);
    bulk.setEnabled(false);
    bulk.setAlpha(.55f);
    message.setOnClickListener(null);
    message.setVisibility(View.VISIBLE);
    message.setText(a.tr("가사를 확인하는 중입니다"));
    ArrayList<Track> snapshot = new ArrayList<>();
    for (Track track : a.library.tracks)
      if (selected == null || selected.contains(track.id)) snapshot.add(track.copy());
    task = a.batchIo.submit(() -> {
      try {
        LyricTools.Audit next = a.lyricTools.inspect(snapshot);
        if (Thread.currentThread().isInterrupted()) return;
        a.lyricTools.ui(() -> {
          if (token != generation || !visible()) return;
          audit = next;
          filterOptions.setEnabled(true);
          filterOptions.setAlpha(1f);
          spinner.setVisibility(View.GONE);
          message.setOnClickListener(null);
          scopeButton.setText(String.format(Locale.getDefault(), "%s · %d곡", scope, next.all.size()));
          update(false);
        });
      } catch (RuntimeException e) {
        a.lyricTools.ui(() -> {
          if (token != generation || !visible()) return;
          spinner.setVisibility(View.GONE);
          message.setText(a.tr("가사를 확인할 수 없습니다. 눌러서 다시 시도하세요."));
          message.setOnClickListener(v -> load());
        });
      }
    });
  }

  private List<Track> matches(String key) {
    if (key.isEmpty()) return audit.all;
    if (key.equals(TIME)) {
      List<Track> both = new ArrayList<>(matches(LyricData.BAD));
      both.addAll(matches(LyricData.PART));
      return both;
    }
    return audit.groups.getOrDefault(key, Collections.emptyList());
  }

  private void chooseFilter() {
    if (audit == null) return;
    List<String> keys = new ArrayList<>();
    keys.add("");
    keys.addAll(audit.groups.keySet());
    String[] names = keys.stream().map(k -> (k.isEmpty() ? "전체" : LyricData.display(k)) + " · " + matches(k).size() + "곡")
        .toArray(String[]::new);
    a.studio.menu("가사 상태", names, i -> { filter = keys.get(i); update(true); });
  }

  private void counter(String key, String label, String symbol, int color) {
    boolean chosen = filter.equals(key);
    int count = matches(key).size();
    LinearLayout card = a.column();
    card.setPadding(a.dp(9), a.dp(11), a.dp(6), a.dp(11));
    card.setBackground(chosen ? a.shape(a.accent, 16) : a.dockSurface(16));
    TextView value = a.text(Integer.toString(count), 21, chosen ? a.bg : a.ink);
    value.setTypeface(null, Typeface.BOLD);
    value.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
        new PlayerGlyph(symbol, chosen ? a.bg : color, a.dp(18)), null);
    card.addView(value);
    a.space(card, 4);
    card.addView(a.text(label, 12, chosen ? a.bg : a.ink));
    card.setContentDescription(label + " " + count + "곡");
    card.setFocusable(true);
    card.setSelected(chosen);
    card.setForeground(a.pages.ripple(16));
    card.setOnClickListener(v -> { filter = chosen ? "" : key; update(true); });
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
    if (filters.getChildCount() > 0) p.setMarginStart(a.dp(7));
    filters.addView(card, p);
  }

  private boolean timing() {
    return filter.equals(TIME) || filter.equals(LyricData.PLAIN) || filter.equals(LyricData.PART)
        || filter.equals(LyricData.BAD);
  }

  private void update(boolean reset) {
    if (audit == null || !visible() || progress || !filterOptions.isEnabled()) return;
    int first = reset ? 0 : position, top = reset ? 0 : offset;
    filters.removeAllViews();
    counter(LyricData.NONE, "가사 없음", "lyrics", a.accent);
    counter(LyricData.PLAIN, "싱크 없음", "clock", a.darkTheme ? 0xffeeb366 : 0xffa56817);
    counter(TIME, "싱크 오류", "history", a.darkTheme ? 0xffffa4a0 : 0xffba4848);
    String text = Studio.compact(query);
    List<Track> tracks = new ArrayList<>();
    int eligible = 0;
    for (Track t : matches(filter)) {
      if (!text.isEmpty() && !Studio.compact(t.title + " " + t.artist).contains(text)) continue;
      tracks.add(t);
      if (!LyricData.protectedSong(t)) eligible++;
    }
    adapter.set(tracks, audit.notes, Collections.emptySet(), false);
    String caption = filter.isEmpty() ? "전체" : filter.equals(TIME) ? "시간이 잘못되거나 빠진 가사" : LyricData.display(filter);
    if (tracks.isEmpty()) caption += " · 해당하는 곡이 없습니다";
    else caption += " · " + tracks.size() + "곡";
    message.setText(caption);
    message.setVisibility(filter.isEmpty() && text.isEmpty() && !tracks.isEmpty() ? View.GONE : View.VISIBLE);
    clearFilter.setVisibility(filter.isEmpty() ? View.GONE : View.VISIBLE);
    bulk.setVisibility(tracks.isEmpty() ? View.GONE : View.VISIBLE);
    bulk.setEnabled(eligible > 0);
    bulk.setAlpha(eligible > 0 ? 1f : .55f);
    if (eligible == 0 && !tracks.isEmpty()) {
      message.setVisibility(View.VISIBLE);
      message.setText(String.format(Locale.getDefault(), "%s · %s", caption,
          a.tr("잠근 곡, 연주곡, 원본이 없는 곡은 건너뜁니다")));
    }
    String action = filter.equals(LyricData.NONE) ? "빠진 가사 찾기" : timing() ? "싱크 가사 찾기"
        : filter.isEmpty() && text.isEmpty() ? "전체 가사 검색" : "검색 결과에서 가사 찾기";
    bulk.setText(eligible == 0 ? a.tr("검색할 곡이 없습니다")
        : String.format(Locale.getDefault(), "%s · %d%s", a.tr(action), eligible, a.tr("곡")));
    list.setSelectionFromTop(first, top);
    list.setOnScrollListener(new AbsListView.OnScrollListener() {
      public void onScrollStateChanged(AbsListView v, int state) {}
      public void onScroll(AbsListView v, int index, int shown, int total) {
        if (v == list && !progress && v.getChildCount() > 0) {
          position = index;
          offset = v.getChildAt(0).getTop();
        }
      }
    });
  }

  private void search() {
    int mode = filter.equals(LyricData.NONE) ? LyricJob.FILL : timing() ? LyricJob.UPGRADE : LyricJob.CHECK;
    a.lyricTools.offer(adapter.rows, mode);
  }

  final class TrackList extends BaseAdapter {
    List<Track> rows = Collections.emptyList();
    Map<String,String> notes = Collections.emptyMap();
    Set<String> candidates = Collections.emptySet();
    boolean results;

    void set(List<Track> rows, Map<String,String> notes, Set<String> candidates, boolean results) {
      this.rows = rows;
      this.notes = notes;
      this.candidates = candidates;
      this.results = results;
      notifyDataSetChanged();
    }

    public int getCount() { return rows.size(); }
    public Track getItem(int index) { return rows.get(index); }
    public long getItemId(int index) { return index; }
    public View getView(int index, View old, ViewGroup parent) {
      Track t = getItem(index);
      LinearLayout row = old == null ? a.row() : (LinearLayout) old;
      row.removeAllViews();
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.setPadding(a.dp(4), a.dp(9), 0, a.dp(9));
      row.setFocusable(true);
      row.setBackground(a.pages.ripple(12));
      ImageView image = new ImageView(a);
      image.setScaleType(ImageView.ScaleType.CENTER_CROP);
      image.setBackground(a.shape(a.card, 9));
      image.setClipToOutline(true);
      a.artwork(image, t);
      row.addView(image, new LinearLayout.LayoutParams(a.dp(44), a.dp(44)));
      LinearLayout labels = a.column();
      labels.setPadding(a.dp(11), 0, a.dp(5), 0);
      TextView title = a.text(t.title, 15, a.ink);
      title.setSingleLine();
      title.setEllipsize(TextUtils.TruncateAt.END);
      labels.addView(title);
      String note = notes.getOrDefault(t.id, "");
      String state = results ? note : LyricData.display(LyricData.state(t)) + (note.isEmpty() ? "" : " · " + note);
      if (!results && LyricData.locked(t)) state += " · 잠금";
      if (t.missing) state += " · 음원 없음";
      labels.addView(a.text(t.artist + " · " + state, 12, a.darkTheme ? a.muted : 0xff58677c));
      row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
      boolean review = candidates.contains(t.id);
      row.addView(a.icon(review ? "lyrics" : "search", review ? "가사 비교" : "가사 직접 검색", () -> {
        Track live = a.library.find(t.id);
        if (live == null) { a.toast("곡을 찾을 수 없습니다"); return; }
        if (review) a.lyricTools.review(live);
        else a.searchLyrics(live);
      }));
      row.setOnClickListener(v -> {
        Track live = a.library.find(t.id);
        if (live != null && review) a.lyricTools.review(live);
        else if (live != null) a.lyricTools.track(live);
        else a.toast("곡을 찾을 수 없습니다");
      });
      return row;
    }
  }
}
