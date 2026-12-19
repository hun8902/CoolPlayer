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
    LinearLayout panel = host.column();
    panel.setPadding(0, 0, 0, 0);
    EditText title = new EditText(host);
    title.setHint(host.tr("곡명"));
    title.setSingleLine();
    title.setText(t.lyricSearchTitle.isEmpty() ? t.title : t.lyricSearchTitle);
    EditText artist = new EditText(host);
    artist.setHint(host.tr("가수 이름"));
    artist.setSingleLine();
    artist.setText(t.artist.equals("알 수 없는 아티스트") ? "" : t.artist);
    LinearLayout fields = host.row();
    fields.setBackground(host.shape(host.card, 24));
    fields.setPadding(host.dp(4), 0, host.dp(4), 0);
    fields.addView(title, new LinearLayout.LayoutParams(0, host.dp(48), 1));
    panel.addView(fields);
    host.space(panel, 8);
    LinearLayout filters = host.row();
    filters.addView(artist, new LinearLayout.LayoutParams(0, host.dp(40), 1));
    panel.addView(filters);
    final boolean[] artistFilter = {false};
    TextView status = host.text(host.tr("곡명 또는 가수 이름으로 검색하세요"), 12, host.muted);
    status.setPadding(host.dp(4), host.dp(12), host.dp(4), host.dp(12));
    panel.addView(status);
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
    final boolean[] busy = {false}, hasMore = {false};
    final String[] terms = {"", ""};
    SheetDialog dialog =
        new SheetDialog.Builder(host).setTitle("가사 검색").setFlexibleView(panel).create();
    Runnable fetch =
        () -> {
          if (busy[0]) return;
          busy[0] = true;
          int gen = generation[0], p = page[0];
          String q = terms[0], ar = terms[1];
          status.setText(host.tr("검색 중…"));
          more.setText(host.tr("불러오는 중…"));
          more.setVisibility(View.VISIBLE);
          more.setEnabled(false);
          host.searchIo.execute(
              () -> {
                Lyrics.Page found = Lyrics.search(q, ar, p);
                host.runOnUiThread(
                    () -> {
                      if (host.destroyed || !dialog.isShowing() || gen != generation[0]) return;
                      busy[0] = false;
                      HashSet<String> ids = new HashSet<>();
                      for (Lyrics.Result r : items) ids.add(r.source + ":" + r.id);
                      for (Lyrics.Result r : found.results)
                        if (ids.add(r.source + ":" + r.id)) items.add(r);
                      page[0]++;
                      hasMore[0] = found.more;
                      a.notifyDataSetChanged();
                      status.setText(
                          items.isEmpty()
                              ? host.tr(
                                  found.notice.trim().isEmpty()
                                      ? "검색 결과가 없습니다"
                                      : "연결이 원활하지 않습니다. 다시 검색해 주세요.")
                              : items.size() + host.tr("개 결과"));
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
              page[0] = 0;
              hasMore[0] = false;
              more.setVisibility(View.GONE);
              items.clear();
              a.notifyDataSetChanged();
              terms[0] = artistFilter[0] ? "" : title.getText().toString().trim();
              terms[1] = artist.getText().toString().trim();
              if ((terms[0] + terms[1]).trim().isEmpty()) {
                status.setText(host.tr("곡명 또는 가수 이름을 입력하세요"));
                return;
              }
              more.setEnabled(true);
              fetch.run();
            });
    TextView clearQuery =
        host.icon(
            "close",
            host.tr("지우기"),
            () -> {
              title.setText("");
              title.requestFocus();
            });
    clearQuery.setVisibility(title.length() == 0 ? View.GONE : View.VISIBLE);
    title.addTextChangedListener(
        new android.text.TextWatcher() {
          public void beforeTextChanged(CharSequence value, int start, int count, int after) {}

          public void onTextChanged(CharSequence value, int start, int before, int count) {
            clearQuery.setVisibility(value.length() == 0 ? View.GONE : View.VISIBLE);
          }

          public void afterTextChanged(android.text.Editable value) {}
        });
    fields.addView(clearQuery, new LinearLayout.LayoutParams(host.dp(48), host.dp(48)));
    fields.addView(search, new LinearLayout.LayoutParams(host.dp(48), host.dp(48)));
    TextView artistOnly = host.text(host.tr("가수로만 검색"), 12, host.muted);
    artistOnly.setGravity(Gravity.CENTER);
    artistOnly.setPadding(host.dp(12), 0, host.dp(12), 0);
    artistOnly.setBackground(host.shape(host.card, 20));
    artistOnly.setFocusable(true);
    artistOnly.setOnClickListener(
        v -> {
          artistFilter[0] = !artistFilter[0];
          artistOnly.setSelected(artistFilter[0]);
          artistOnly.setTextColor(artistFilter[0] ? host.accent : host.muted);
          artistOnly.setText(
              String.format(
                  java.util.Locale.ROOT, "%s%s", artistFilter[0] ? "✓ " : "", host.tr("가수로만 검색")));
          title.setEnabled(!artistFilter[0]);
          title.setAlpha(artistFilter[0] ? .45f : 1);
          search.performClick();
        });
    filters.addView(artistOnly, new LinearLayout.LayoutParams(-2, host.dp(48)));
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
          if (hasMore[0]) fetch.run();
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
          Lyrics.Result selected = items.get(position);
          status.setText(host.tr("가사를 불러오는 중…"));
          host.searchIo.execute(
              () -> {
                try {
                  String raw = Lyrics.resolve(selected);
                  host.runOnUiThread(
                      () -> {
                        if (host.destroyed || !dialog.isShowing()) return;
                        TextView preview = host.text(raw, 15, host.ink);
                        preview.setPadding(host.dp(16), host.dp(8), host.dp(16), host.dp(8));
                        ScrollView scroll = new ScrollView(host);
                        scroll.addView(preview);
                        new SheetDialog.Builder(host)
                            .setTitle(selected.title + " · " + selected.artist)
                            .setView(scroll)
                            .setPositiveButton(
                                "이 가사 사용",
                                (dd, ww) -> {
                                  host.applyLyrics(t, raw);
                                  dialog.dismiss();
                                })
                            .setNegativeButton("취소", null)
                            .show();
                        status.setText(
                            String.format(
                                java.util.Locale.ROOT, "%d%s", items.size(), host.tr("개 결과")));
                      });
                } catch (Exception e) {
                  host.toast("이 결과의 가사를 불러오지 못했습니다");
                  host.runOnUiThread(() -> status.setText(host.tr("다른 검색 결과를 선택해 주세요")));
                }
              });
        });
    dialog.setOnDismissListener(
        d -> {
          generation[0]++;
        });
    dialog.show();
    title.setBackgroundColor(Color.TRANSPARENT);
    title.setPadding(host.dp(14), 0, host.dp(4), 0);
    artist.setBackgroundColor(Color.TRANSPARENT);
    artist.setTextSize(13);
    artist.setPadding(host.dp(8), 0, host.dp(8), 0);
    search.performClick();
  }
}
