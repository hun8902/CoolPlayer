package com.coolplayer.android;

import android.graphics.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;

final class LyricsSearch {
  private final MainActivity host;

  LyricsSearch(MainActivity host) {
    this.host = host;
  }

  void show(Library.Track t) {
    Library.Track before = t.copy();
    Library.Track query = LyricData.query(t);
    LinearLayout panel = host.column();
    panel.setPadding(0, 0, 0, 0);
    EditText title = new EditText(host);
    title.setHint(host.tr("곡명"));
    title.setSingleLine();
    title.setText(query.title);
    EditText artist = new EditText(host);
    artist.setHint(host.tr("가수 이름"));
    artist.setSingleLine();
    artist.setText(query.artist.equals("알 수 없는 아티스트") ? "" : query.artist);
    LinearLayout modes = host.row();
    panel.addView(modes);
    host.space(panel, 8);
    LinearLayout fields = host.row();
    fields.setBackground(host.shape(host.card, 24));
    fields.setPadding(host.dp(4), 0, host.dp(4), 0);
    fields.addView(title, new LinearLayout.LayoutParams(0, host.dp(48), 1));
    panel.addView(fields);
    LinearLayout filters = host.row();
    filters.setBackground(host.shape(host.card, 24));
    filters.setPadding(host.dp(4), 0, host.dp(4), 0);
    filters.addView(artist, new LinearLayout.LayoutParams(0, host.dp(48), 1));
    LinearLayout.LayoutParams fieldParams = new LinearLayout.LayoutParams(-1, -2);
    fieldParams.topMargin = host.dp(6);
    panel.addView(filters, fieldParams);
    final int[] mode = {0};
    TextView status = host.text(host.tr("곡명이나 가수를 입력하세요"), 12, host.muted);
    status.setPadding(host.dp(4), host.dp(12), host.dp(4), host.dp(12));
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    panel.addView(status);
    ProgressBar loading = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
    loading.setIndeterminate(true);
    loading.setVisibility(View.INVISIBLE);
    panel.addView(loading, new LinearLayout.LayoutParams(-1, host.dp(6)));
    ListView results = new ListView(host);
    ArrayList<Lyrics.Result> items = new ArrayList<>();
    BaseAdapter a =
        new BaseAdapter() {
          public int getCount() {
            return items.size();
          }

          public Object getItem(int position) {
            return items.get(position);
          }

          public long getItemId(int position) {
            return position;
          }

          public View getView(int position, View recycled, ViewGroup parent) {
            Lyrics.Result result = items.get(position);
            LinearLayout entry = host.column();
            entry.setPadding(host.dp(14), host.dp(13), host.dp(14), host.dp(13));
            TextView name = host.text(result.title, 16, host.ink);
            name.setMaxLines(2);
            name.setTypeface(null, Typeface.BOLD);
            name.setEllipsize(TextUtils.TruncateAt.END);
            entry.addView(name);
            TextView artistText = host.text(result.artist, 13, host.muted);
            artistText.setSingleLine();
            artistText.setEllipsize(TextUtils.TruncateAt.END);
            artistText.setPadding(0, host.dp(6), 0, 0);
            entry.addView(artistText);
            if (!result.album.isEmpty() && !result.album.equalsIgnoreCase(result.title)) {
              TextView album = host.text(result.album, 12, host.muted);
              album.setMaxLines(1);
              album.setEllipsize(TextUtils.TruncateAt.END);
              album.setPadding(0, host.dp(4), 0, 0);
              entry.addView(album);
            }
            String delta =
                result.seconds > 0 && t.duration > 0
                    ? String.format(Locale.ROOT, host.tr(" · %+.1f초"), result.seconds - t.duration / 1000.0)
                    : "";
            entry.addView(
                host.text(
                    result.detail()
                        + delta
                        + (LyricData.rejected(before, result.key()) ? host.tr(" · 제외됨") : ""),
                    12,
                    host.muted));
            return entry;
          }
        };
    results.setDivider(
        new android.graphics.drawable.ColorDrawable(host.darkTheme ? 0xff303640 : 0xffe3e7ed));
    results.setDividerHeight(host.dp(1));
    results.setVerticalScrollBarEnabled(false);
    results.setBackgroundColor(Color.TRANSPARENT);
    results.setAdapter(a);
    panel.addView(results, new LinearLayout.LayoutParams(-1, 0, 1));
    TextView more = host.button(host.tr("검색"), () -> {});
    more.setTextSize(13);
    more.setBackgroundColor(android.graphics.Color.TRANSPARENT);
    more.setVisibility(View.GONE);
    panel.addView(more, new LinearLayout.LayoutParams(-1, host.dp(44)));
    final int[] page = {0}, generation = {0};
    java.util.concurrent.Future<?>[] pending = {null};
    final boolean[] busy = {false}, hasMore = {false};
    final String[] terms = {"", ""};
    SheetDialog dialog =
        new SheetDialog.Builder(host).setTitle("가사 검색").setFlexibleView(panel).create();
    LyricsAuto.Fetcher network = url -> LyricJob.fetch(host, url, Lyrics::request, 3_600_000);
    Runnable fetch =
        () -> {
          if (busy[0]) return;
          busy[0] = true;
          loading.setVisibility(View.VISIBLE);
          int gen = generation[0], p = page[0];
          String q = terms[0], ar = terms[1];
          status.setText(host.tr("검색 중…"));
          more.setText(host.tr("불러오는 중…"));
          more.setVisibility(View.VISIBLE);
          more.setEnabled(false);
          if (pending[0] != null) pending[0].cancel(true);
          pending[0] = host.searchIo.submit(
              () -> {
                Lyrics.Page found = Lyrics.search(q, ar, p, network);
                host.runOnUiThread(
                    () -> {
                      if (host.destroyed || !dialog.isShowing() || gen != generation[0]) return;
                      busy[0] = false;
                      loading.setVisibility(View.INVISIBLE);
                      HashSet<String> ids = new HashSet<>();
                      for (Lyrics.Result r : items) ids.add(r.source + ":" + r.id);
                      for (Lyrics.Result r : found.results)
                        if (ids.add(r.source + ":" + r.id)) items.add(r);
                      if (found.results.isEmpty() && !found.notice.trim().isEmpty()) {
                        hasMore[0] = false;
                        status.setText(found.summary(host::tr));
                        more.setText(host.tr("다시 시도"));
                        more.setEnabled(true);
                        more.setVisibility(View.VISIBLE);
                        return;
                      }
                      page[0]++;
                      hasMore[0] = found.more;
                      a.notifyDataSetChanged();
                      String total = items.isEmpty() ? host.tr("검색 결과가 없습니다")
                          : String.format(host.tr("%d개 결과"), items.size());
                      status.setText(found.notice.isEmpty() ? total : total + " · " + found.summary(host::tr));
                      more.setText(
                          host.tr(
                              found.more
                                  ? "결과 더 불러오기"
                                  : items.isEmpty() ? "검색 결과가 없습니다" : "마지막 결과입니다"));
                      more.setEnabled(found.more);
                      more.setVisibility(found.more ? View.VISIBLE : View.GONE);
                    });
              });
        };
    TextView search =
        host.icon(
            "search",
            "검색",
            () -> {
              android.view.inputmethod.InputMethodManager keyboard =
                  (android.view.inputmethod.InputMethodManager)
                      host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
              if (keyboard != null) keyboard.hideSoftInputFromWindow(title.getWindowToken(), 0);
              title.clearFocus();
              artist.clearFocus();
              generation[0]++;
              busy[0] = false;
              loading.setVisibility(View.INVISIBLE);
              page[0] = 0;
              hasMore[0] = false;
              more.setVisibility(View.GONE);
              items.clear();
              a.notifyDataSetChanged();
              terms[0] = mode[0] == 2 ? "" : title.getText().toString().trim();
              terms[1] = mode[0] == 1 ? "" : artist.getText().toString().trim();
              if ((terms[0] + terms[1]).trim().isEmpty()) {
                (mode[0] == 2 ? artist : title).requestFocus();
                status.setText(host.tr("곡명이나 가수를 입력하세요"));
                return;
              }
              more.setEnabled(true);
              fetch.run();
            });
    TextView clearQuery =
        host.icon(
            "close",
            host.tr("곡명 지우기"),
            () -> {
              title.setText("");
              title.requestFocus();
            });
    clearQuery.setVisibility(title.length() == 0 ? View.GONE : View.VISIBLE);
    TextView clearArtist = host.icon("close", host.tr("가수 이름 지우기"), () -> {
      artist.setText("");
      artist.requestFocus();
    });
    clearArtist.setVisibility(artist.length() == 0 ? View.GONE : View.VISIBLE);
    TextWatcher changed = new TextWatcher() {
      public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
      public void onTextChanged(CharSequence value, int start, int before, int count) {
        clearQuery.setVisibility(title.length() == 0 ? View.GONE : View.VISIBLE);
        clearArtist.setVisibility(artist.length() == 0 ? View.GONE : View.VISIBLE);
        // Ignore any response or lyric preview belonging to the previous query.
        if (pending[0] != null) pending[0].cancel(true);
        generation[0]++;
        busy[0] = hasMore[0] = false;
        items.clear();
        a.notifyDataSetChanged();
        more.setVisibility(View.GONE);
        loading.setVisibility(View.INVISIBLE);
        status.setText(host.tr("돋보기를 눌러 다시 검색하세요."));
      }
      public void afterTextChanged(Editable value) {}
    };
    title.addTextChangedListener(changed);
    artist.addTextChangedListener(changed);
    fields.addView(clearQuery, new LinearLayout.LayoutParams(host.dp(48), host.dp(48)));
    filters.addView(clearArtist, new LinearLayout.LayoutParams(host.dp(48), host.dp(48)));
    modes.addView(search, new LinearLayout.LayoutParams(host.dp(48), host.dp(48)));
    String[] choices = {"곡명 + 가수", "곡명만", "가수만"};
    TextView[] tabs = new TextView[3];
    for (int i = 0; i < 3; i++) {
      final int index = i;
      TextView tab =
          tabs[i] = host.text(host.tr(choices[i]), 13, i == 0 ? host.accent : host.muted);
      tab.setContentDescription(host.tr(new String[] {"곡명과 가수로 검색", "곡명으로만 검색", "가수로만 검색"}[i]));
      tab.setGravity(Gravity.CENTER);
      tab.setFocusable(true);
      tab.setSelected(i == 0);
      tab.setBackground(host.shape(i == 0 ? host.card : Color.TRANSPARENT, 18));
      tab.setOnClickListener(
          v -> {
            mode[0] = index;
            for (int j = 0; j < tabs.length; j++) {
              tabs[j].setSelected(index == j);
              tabs[j].setBackground(host.shape(index == j ? host.card : Color.TRANSPARENT, 18));
              tabs[j].setTextColor(index == j ? host.accent : host.muted);
            }
            fields.setVisibility(index == 2 ? View.GONE : View.VISIBLE);
            filters.setVisibility(index == 1 ? View.GONE : View.VISIBLE);
            search.performClick();
          });
      tab.setMinHeight(host.dp(48));
      modes.addView(tab, i, new LinearLayout.LayoutParams(0, -2, i == 0 ? 1.45f : 1f));
    }
    title.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
    title.setOnEditorActionListener(
        (view, action, event) -> {
          if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
            search.performClick();
            return true;
          }
          return false;
        });
    artist.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
    artist.setOnEditorActionListener(
        (view, action, event) -> {
          if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
            search.performClick();
            return true;
          }
          return false;
        });
    more.setOnClickListener(
        v -> {
          if (!busy[0]) fetch.run();
        });
    results.setOnScrollListener(
        new AbsListView.OnScrollListener() {
          public void onScrollStateChanged(AbsListView v, int state) {}

          public void onScroll(AbsListView v, int first, int count, int total) {
            if (total > 0 && first > 0 && first + count >= total && hasMore[0] && !busy[0])
              fetch.run();
          }
        });
    results.setOnItemClickListener(
        (p, v, position, id) -> {
          if (position < 0 || position >= items.size()) return;
          Lyrics.Result selected = items.get(position);
          int gen = ++generation[0];
          busy[0] = true;
          loading.setVisibility(View.VISIBLE);
          status.setText(host.tr("가사를 불러오는 중…"));
          if (pending[0] != null) pending[0].cancel(true);
          pending[0] = host.searchIo.submit(
              () -> {
                try {
                  selected.text = Lyrics.resolve(selected, network);
                  host.runOnUiThread(
                      () -> {
                        if (host.destroyed || !dialog.isShowing() || gen != generation[0]) return;
                        busy[0] = false;
                        loading.setVisibility(View.INVISIBLE);
                        status.setText(
                            String.format(Locale.ROOT, host.tr("%d개 결과"), items.size()));
                        host.lyricTools.compare(before, selected, dialog::dismiss);
                      });
                } catch (Exception e) {
                  host.runOnUiThread(
                      () -> {
                        if (!dialog.isShowing() || gen != generation[0]) return;
                        busy[0] = false;
                        loading.setVisibility(View.INVISIBLE);
                        status.setText(e instanceof Lyrics.HttpFailure && ((Lyrics.HttpFailure) e).cooling()
                            ? ((Lyrics.HttpFailure) e).availableAfter(host::tr)
                            : host.tr("가사를 불러오지 못했습니다. 다른 결과를 선택하세요."));
                      });
                }
              });
        });
    dialog.setOnDismissListener(
        d -> {
          if (pending[0] != null) pending[0].cancel(true);
          generation[0]++;
        });
    dialog.show();
    title.setBackgroundColor(Color.TRANSPARENT);
    title.setPadding(host.dp(14), 0, host.dp(4), 0);
    artist.setBackgroundColor(Color.TRANSPARENT);
    artist.setTextSize(15);
    artist.setPadding(host.dp(8), 0, host.dp(8), 0);
    search.performClick();
  }
}
