package com.coolplayer.android;

import android.graphics.Color;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.*;
import android.widget.*;
import androidx.media3.common.Player;
import com.coolplayer.android.Library.Track;
import com.coolplayer.android.RemoteFiles.*;
import com.coolplayer.android.RemoteLogins.Login;
import java.io.IOException;
import java.net.URI;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One sheet for walking through a server. Songs play in the main player while it stays open. */
final class RemoteBrowser {
  private static final int DEEPEST = 12;
  private final MainActivity a;
  private final Nas nas;
  private final Login login;
  private URI root, folder;
  private List<Entry> all = new ArrayList<>();
  private final List<Entry> shown = new ArrayList<>();
  private final Set<URI> chosen = new LinkedHashSet<>();
  private final Map<URI, Integer> places = new HashMap<>();
  private boolean choosing, quiet;
  private int visit;
  private String query = "";
  private SheetDialog sheet;
  private ListView list;
  private TextView path, count, state, up;
  private EditText search;
  private LinearLayout status, bar, actions;
  private ProgressBar spinner;
  private Object back;

  private final BaseAdapter rows = new BaseAdapter() {
    @Override public int getCount() { return shown.size(); }
    @Override public Entry getItem(int i) { return shown.get(i); }
    @Override public long getItemId(int i) { return i; }
    @Override public View getView(int i, View old, ViewGroup parent) { return row(shown.get(i)); }
  };

  private final Player.Listener playing = new Player.Listener() {
    @Override public void onEvents(Player p, Player.Events events) {
      if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED,
          Player.EVENT_PLAY_WHEN_READY_CHANGED)) rows.notifyDataSetChanged();
    }
  };

  RemoteBrowser(Nas n, Login l) {
    nas = n;
    a = n.a;
    login = l;
  }

  void show() {
    try {
      root = login.root();
    } catch (Failure e) {
      a.toast(Problem.ADDRESS.words);
      return;
    }
    build();
    URI last = root;
    String saved = nas.remote.config.getString("last." + login.id, "");
    try {
      if (!saved.isEmpty() && !login.list()) {
        URI u = RemoteFiles.at(root, saved);
        if (inside(u)) last = u;
      }
    } catch (Failure moved) {
      // Start at the top.
    }
    open(last);
  }

  private boolean inside(URI u) { return u.getPath().startsWith(root.getPath()) && u.getPath().endsWith("/"); }

  private boolean top() { return folder == null || folder.equals(root); }

  private void build() {
    LinearLayout box = a.column();
    LinearLayout head = a.row();
    up = a.icon("back", a.tr("상위 폴더"), this::up);
    head.addView(up);
    path = a.text("", 15, a.ink);
    path.setMaxLines(2);
    path.setEllipsize(TextUtils.TruncateAt.START);
    path.setPadding(a.dp(6), 0, a.dp(6), 0);
    if (android.os.Build.VERSION.SDK_INT >= 28) path.setAccessibilityHeading(true);
    head.addView(path, new LinearLayout.LayoutParams(0, -2, 1));
    head.addView(a.icon("more", a.tr("폴더 메뉴"), this::menu));
    box.addView(head);
    search = a.pages.search(box, "이 폴더에서 검색", "", value -> {
      query = value;
      if (!quiet) filter();
    });
    count = a.text("", 13, a.muted);
    count.setPadding(a.dp(4), a.dp(10), a.dp(4), a.dp(6));
    count.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    box.addView(count);
    actions = a.row();
    box.addView(actions);
    list = new ListView(a);
    list.setDivider(null);
    list.setItemsCanFocus(true);
    list.setAdapter(rows);
    box.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    status = a.column();
    status.setGravity(Gravity.CENTER);
    spinner = new ProgressBar(a);
    status.addView(spinner, new LinearLayout.LayoutParams(a.dp(36), a.dp(36)));
    state = a.text("", 15, a.muted);
    state.setGravity(Gravity.CENTER);
    state.setLineSpacing(a.dp(3), 1);
    state.setPadding(a.dp(20), a.dp(14), a.dp(20), a.dp(14));
    state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    status.addView(state);
    bar = a.column();
    bar.setGravity(Gravity.CENTER);
    status.addView(bar);
    box.addView(status, new LinearLayout.LayoutParams(-1, 0, 1));
    sheet = new SheetDialog.Builder(a).setTitle(login.name).setFlexibleView(box).show();
    if (a.player != null) a.player.addListener(playing);
    sheet.setOnKeyListener((d, code, event) -> {
      if (code != KeyEvent.KEYCODE_BACK || top() && !choosing) return false;
      if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) up();
      return true;
    });
    sheet.setOnDismissListener(d -> {
      visit++;
      if (a.player != null) a.player.removeListener(playing);
    });
  }

  /** While there is somewhere to go back to, the back gesture goes there instead of closing. */
  private void backward() {
    if (android.os.Build.VERSION.SDK_INT < 33) return;
    boolean need = sheet.isShowing() && (!top() || choosing);
    if (need == (back != null)) return;
    if (need) {
      android.window.OnBackInvokedCallback go = this::up;
      sheet.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
          android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, go);
      back = go;
    } else {
      sheet.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback((android.window.OnBackInvokedCallback) back);
      back = null;
    }
  }

  private void up() {
    if (choosing) {
      choose(false);
      return;
    }
    if (!top()) open(RemoteFiles.parent(folder));
  }

  private void message(String words, boolean busy) {
    list.setVisibility(View.GONE);
    actions.setVisibility(View.GONE);
    status.setVisibility(View.VISIBLE);
    spinner.setVisibility(busy ? View.VISIBLE : View.GONE);
    state.setText(a.tr(words));
    bar.removeAllViews();
  }

  private void offer(String label, Runnable run) {
    a.space(bar, 8);
    bar.addView(a.button(label, run), new LinearLayout.LayoutParams(-2, -2));
  }

  private void open(URI target) {
    if (folder != null) places.put(folder, list.getFirstVisiblePosition());
    URI before = folder;
    int turn = ++visit;
    folder = target;
    choosing = false;
    chosen.clear();
    all = new ArrayList<>();
    shown.clear();
    rows.notifyDataSetChanged();
    quiet = true;
    search.setText("");
    quiet = false;
    query = "";
    String place = target.equals(root) ? login.temporary ? a.tr("공유한 폴더") : Nas.readable(login.address) : RemoteFiles.title(target);
    path.setText(place);
    up.setVisibility(top() ? View.GONE : View.VISIBLE);
    count.setText("");
    backward();
    message("폴더를 여는 중", true);
    if (before != null && !before.equals(target)) offer("취소", () -> open(before));
    RemoteLogins.work.execute(() -> {
      try {
        Problem blocked = RemoteLogins.blocked(a, target);
        if (blocked != null) throw new Failure(blocked);
        List<Entry> found = RemoteLogins.open(a, login).list(target);
        a.organizer.ui(() -> {
          if (turn == visit && sheet.isShowing()) loaded(found);
        });
      } catch (IOException | RuntimeException e) {
        Problem p = RemoteFiles.failure(e).problem;
        a.organizer.ui(() -> {
          if (turn == visit && sheet.isShowing()) failed(p);
        });
      }
    });
  }

  private void loaded(List<Entry> found) {
    all = found;
    nas.remote.config.edit().putString("last." + login.id, folder.getRawPath()).apply();
    filter();
    Integer place = places.get(folder);
    list.setSelection(place == null ? 0 : place);
  }

  private void failed(Problem p) {
    message(p.words, false);
    if (p == Problem.PASSWORD || p == Problem.LOGIN)
      offer("암호 입력", () -> nas.password(login, () -> open(folder)));
    else offer("다시 시도", () -> open(folder));
    if (p == Problem.WIFI) offer("연결 설정", () -> nas.remote.options());
    if (!top()) offer("첫 폴더로", () -> open(root));
    else if (!login.temporary) offer("연결 정보 수정", () -> {
      sheet.dismiss();
      nas.edit(login, null, null);
    });
  }

  private List<Entry> songs() {
    List<Entry> songs = new ArrayList<>();
    for (Entry e : shown) if (!e.folder) songs.add(e);
    return songs;
  }

  private void filter() {
    String term = Studio.compact(query);
    shown.clear();
    int folders = 0, songs = 0;
    for (Entry e : all) {
      if (!e.folder && !RemoteFiles.song(e.uri.getPath()) || !Studio.compact(e.name).contains(term)) continue;
      shown.add(e);
      if (e.folder) folders++;
      else songs++;
    }
    rows.notifyDataSetChanged();
    if (shown.isEmpty()) {
      count.setText("");
      message(term.isEmpty() ? "이 폴더에는 들을 수 있는 곡이 없습니다" : "검색 결과가 없습니다", false);
      if (term.isEmpty()) {
        offer("다시 읽기", () -> open(folder));
        if (!top()) offer("상위 폴더", this::up);
      }
      return;
    }
    status.setVisibility(View.GONE);
    list.setVisibility(View.VISIBLE);
    List<String> parts = new ArrayList<>();
    if (folders > 0) parts.add(String.format(a.tr("폴더 %d개"), folders));
    if (songs > 0) parts.add(String.format(a.tr("노래 %d곡"), songs));
    count.setText(String.join(" · ", parts));
    controls(songs);
  }

  private void controls(int songs) {
    actions.removeAllViews();
    actions.setVisibility(View.VISIBLE);
    if (choosing) {
      String many = String.format(a.tr("%d곡 선택"), chosen.size());
      count.setText(many);
      action("play", "재생", () -> {
        List<Entry> picked = picked();
        if (!picked.isEmpty()) play(picked, 0);
      });
      action("download", "저장", () -> {
        List<Entry> picked = picked();
        if (!picked.isEmpty()) confirm(RemoteSaver.items(login, picked, all));
      });
      action("close", "선택 끝내기", () -> choose(false));
      return;
    }
    if (songs > 0) action("play", "모두 재생", () -> play(songs(), 0));
    if (songs > 0) action("shuffle", "섞어 재생", () -> {
      List<Entry> mixed = songs();
      Collections.shuffle(mixed);
      play(mixed, 0);
    });
    action("download", "폴더 저장", () -> collect(folder));
  }

  private void action(String symbol, String name, Runnable run) {
    TextView v = a.pages.link(symbol, name, run);
    PlayerGlyph.centerStartIcon(v);
    actions.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
  }

  private List<Entry> picked() {
    List<Entry> list = new ArrayList<>();
    for (Entry e : all) if (chosen.contains(e.uri)) list.add(e);
    if (list.isEmpty()) a.toast("곡을 먼저 선택해 주세요");
    return list;
  }

  private void choose(boolean on) {
    choosing = on;
    chosen.clear();
    backward();
    filter();
  }

  private void play(List<Entry> songs, int index) {
    List<Track> tracks = RemoteTracks.put(a, login, songs, all);
    if (index < tracks.size()) a.play(tracks, index);
  }

  private Track track(Entry e) {
    return RemoteTracks.put(a, login, Collections.singletonList(e), all).get(0);
  }

  private View row(Entry e) {
    String id = e.folder ? "" : RemoteTracks.id(RemoteTracks.uri(login.id, e.uri));
    Track owned = e.folder ? null : a.library.own(id);
    boolean saved = owned != null && owned.uri.startsWith("file:");
    boolean current = !e.folder && a.player != null && a.player.getCurrentMediaItem() != null
        && a.player.getCurrentMediaItem().mediaId.equals(id);
    boolean picked = chosen.contains(e.uri);
    LinearLayout row = a.row();
    row.setPadding(a.dp(8), a.dp(8), a.dp(2), a.dp(8));
    row.setMinimumHeight(a.dp(56));
    row.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x337D98C4),
        a.shape(current || picked ? a.card : Color.TRANSPARENT, 14), a.shape(Color.WHITE, 14)));
    ImageView icon = new ImageView(a);
    icon.setImageDrawable(new PlayerGlyph(e.folder ? "folder" : "music",
        e.folder || current ? a.accent : a.muted, a.dp(22)));
    icon.setScaleType(ImageView.ScaleType.CENTER);
    icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    row.addView(icon, new LinearLayout.LayoutParams(a.dp(36), a.dp(36)));
    LinearLayout labels = a.column();
    labels.setPadding(a.dp(10), 0, a.dp(6), 0);
    TextView name = a.text("", 15, current ? a.accent : a.ink);
    name.setText(e.folder ? e.name : RemoteTracks.stem(e.name));
    name.setMaxLines(2);
    name.setEllipsize(TextUtils.TruncateAt.END);
    labels.addView(name);
    String detail = e.folder ? "" : e.extension().toUpperCase(Locale.ROOT)
        + (e.size > 0 ? " · " + Formatter.formatShortFileSize(a, e.size) : "")
        + (saved ? " · " + a.tr("기기에 저장됨") : "");
    if (!detail.isEmpty()) {
      TextView info = a.text("", 12, a.muted);
      info.setText(detail);
      info.setPadding(0, a.dp(4), 0, 0);
      labels.addView(info);
    }
    row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
    row.setClickable(true);
    row.setFocusable(true);
    if (e.folder) {
      row.setContentDescription(a.tr("폴더") + " " + e.name);
      row.addView(a.text("›", 18, a.muted));
      row.setOnClickListener(v -> open(e.uri));
      row.setEnabled(!choosing);
      if (choosing) row.setAlpha(.45f);
    } else if (choosing) {
      CheckBox mark = new CheckBox(a);
      mark.setChecked(picked);
      mark.setClickable(false);
      mark.setFocusable(false);
      row.addView(mark, new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));
      row.setOnClickListener(v -> {
        if (!chosen.remove(e.uri)) chosen.add(e.uri);
        filter();
      });
    } else {
      row.setOnClickListener(v -> {
        if (current) {
          a.toggle();
          return;
        }
        List<Entry> songs = songs();
        play(songs, songs.indexOf(e));
      });
      row.setOnLongClickListener(v -> {
        choosing = true;
        chosen.add(e.uri);
        backward();
        filter();
        return true;
      });
      row.addView(a.icon("more", e.name + " " + a.tr("메뉴"), () -> song(e)));
    }
    return row;
  }

  private void song(Entry e) {
    nas.s.menu(e.name, Studio.parts("다음에 재생|대기열에 추가|재생목록에 추가|기기에 저장|곡 정보"),
        Studio.parts("next|queue|playlist|download|info"), i -> {
      if (i == 3) {
        confirm(RemoteSaver.items(login, Collections.singletonList(e), all));
        return;
      }
      Track t = track(e);
      if (i == 2) a.addPlaylist(t);
      else if (i == 4) TrackDetails.show(a, t);
      else if (a.player == null) a.toast("재생 준비 중입니다. 잠시 후 다시 눌러 주세요.");
      else if (a.player.getMediaItemCount() == 0) a.play(Collections.singletonList(t), 0);
      else {
        int at = i == 0 ? a.player.getCurrentMediaItemIndex() + 1 : a.player.getMediaItemCount();
        a.player.addMediaItem(Math.min(at, a.player.getMediaItemCount()), t.media());
        a.toast(i == 0 ? "이 곡을 다음에 재생합니다" : "대기열에 추가했습니다");
      }
    });
  }

  private void menu() {
    nas.s.menu(login.name, Studio.parts("여러 곡 선택|폴더 전체 저장|다시 읽기|첫 폴더로|기기에 저장한 곡"),
        Studio.parts("edit|download|repeat|up|music"), i -> {
      if (i == 0) {
        if (songs().isEmpty()) a.toast("이 폴더에는 들을 수 있는 곡이 없습니다");
        else choose(true);
      } else if (i == 1) collect(folder);
      else if (i == 2) open(folder);
      else if (i == 3) open(root);
      else nas.remote.offline();
    });
  }

  /** Looks through the folder and everything below it, then asks before anything is copied. */
  private void collect(URI start) {
    AtomicBoolean stop = new AtomicBoolean();
    TextView found = a.text("노래를 찾는 중", 15, a.ink);
    found.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    LinearLayout box = a.row();
    box.addView(new ProgressBar(a), new LinearLayout.LayoutParams(a.dp(26), a.dp(26)));
    found.setPadding(a.dp(12), a.dp(12), 0, a.dp(16));
    box.addView(found, new LinearLayout.LayoutParams(0, -2, 1));
    SheetDialog d = new SheetDialog.Builder(a).setTitle("폴더 저장").setView(box)
        .setNegativeButton("취소", (x, w) -> stop.set(true)).show();
    d.setOnCancelListener(x -> stop.set(true));
    RemoteLogins.work.execute(() -> {
      List<RemoteSaver.Item> items = new ArrayList<>();
      Problem wrong = null;
      try {
        Problem blocked = RemoteLogins.blocked(a, start);
        if (blocked != null) throw new Failure(blocked);
        walk(RemoteLogins.open(a, login), start, 0, items, stop, found);
      } catch (IOException | RuntimeException e) {
        wrong = RemoteFiles.failure(e).problem;
      }
      Problem p = wrong;
      a.organizer.ui(() -> {
        if (stop.get()) return;
        d.dismiss();
        if (p != null) a.toast(p.words);
        else if (items.isEmpty()) a.toast("이 폴더에는 들을 수 있는 곡이 없습니다");
        else confirm(items);
      });
    });
  }

  private void walk(RemoteFiles files, URI at, int depth, List<RemoteSaver.Item> items, AtomicBoolean stop,
      TextView found) throws IOException {
    if (stop.get() || depth > DEEPEST || items.size() >= RemoteFiles.MOST) return;
    List<Entry> listing = files.list(at);
    items.addAll(RemoteSaver.items(login, listing, listing));
    int n = items.size();
    a.organizer.ui(() -> found.setText(String.format(a.tr("노래 %d곡"), n)));
    for (Entry e : listing) {
      if (!e.folder) continue;
      try {
        walk(files, e.uri, depth + 1, items, stop, found);
      } catch (Failure closed) {
        // One folder without permission does not stop the others.
        if (closed.problem != Problem.DENIED && closed.problem != Problem.MISSING) throw closed;
      }
    }
  }

  private void confirm(List<RemoteSaver.Item> items) {
    long size = 0;
    boolean unknown = false;
    for (RemoteSaver.Item i : items) {
      unknown |= i.size < 0;
      size += Math.max(0, i.size);
    }
    long total = size;
    boolean open = unknown;
    RemoteLogins.work.execute(() -> {
      long limit = nas.remote.config.getInt("gb", 5) * 1000000000L;
      long room = Math.max(0, limit - RemoteSaver.used(RemoteSaver.root(a)));
      a.organizer.ui(() -> {
        String words = String.format(a.tr("노래 %d곡"), items.size())
            + (total > 0 && !open ? " · " + Formatter.formatShortFileSize(a, total) : "")
            + "\n" + String.format(a.tr("저장 한도까지 %s 남음"), Formatter.formatShortFileSize(a, room))
            + (total > room ? "\n\n" + a.tr("남은 한도보다 커서 일부만 저장됩니다. 연결 설정에서 한도를 늘릴 수 있습니다.") : "")
            + "\n\n" + a.tr("저장한 곡은 보관함의 곡 목록에 추가되고 네트워크 없이 들을 수 있습니다.");
        nas.s.confirm("기기에 저장", words, "저장", () -> {
          if (choosing) choose(false);
          RemoteSaver.begin(a, items);
        });
      });
    });
  }
}
