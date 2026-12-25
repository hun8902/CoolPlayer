package com.coolplayer.android;

import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import com.coolplayer.android.Library.Track;
import java.util.*;

/** The queue in the order it will be heard, shuffled or not. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class QueuePanel {
  final MainActivity host;

  QueuePanel(MainActivity host) { this.host = host; }

  private ExoPlayer ready() {
    ExoPlayer p = host.player == null ? null : PlayQueue.player();
    if (p == null) host.toast("재생을 준비하고 있습니다. 잠시 후 다시 눌러 주세요.");
    return p;
  }

  void play(List<Track> tracks, int index) {
    if (index < 0 || index >= tracks.size()) return;
    ExoPlayer p = ready();
    if (p == null) return;
    PlayQueue.start(p, PlayQueue.media(new ArrayList<>(tracks)), index, PlaybackContinuity.position(host, tracks.get(index)));
  }

  void shuffle(List<Track> tracks) {
    if (tracks.isEmpty()) return;
    ExoPlayer p = ready();
    if (p == null) return;
    p.setShuffleModeEnabled(true);
    PlayQueue.start(p, PlayQueue.media(new ArrayList<>(tracks)), new Random().nextInt(tracks.size()), 0);
  }

  void next(List<Track> tracks) {
    ExoPlayer p = tracks.isEmpty() ? null : ready();
    if (p == null) return;
    int place = PlayQueue.next(p, PlayQueue.media(tracks));
    added(tracks, place, "‘%s’ 다음에 재생합니다", "다음에 재생합니다");
  }

  void append(List<Track> tracks) {
    ExoPlayer p = tracks.isEmpty() ? null : ready();
    if (p == null) return;
    int place = p.getMediaItemCount();
    PlayQueue.append(p, PlayQueue.media(tracks));
    added(tracks, place, "‘%s’ 대기열 끝에 추가했습니다", "대기열 끝에 추가했습니다");
  }

  private void added(List<Track> tracks, int place, String one, String many) {
    String done = tracks.size() == 1 ? String.format(host.tr(one), tracks.get(0).title)
        : String.format(host.tr("%d곡"), tracks.size()) + " · " + host.tr(many);
    host.undo.show(done, () -> {
      ExoPlayer p = PlayQueue.player();
      if (p == null) return;
      List<Integer> order = PlayQueue.order(p);
      List<Integer> gone = new ArrayList<>();
      for (int i = 0; i < tracks.size() && place + i < order.size(); i++) {
        int index = order.get(place + i);
        if (index != p.getCurrentMediaItemIndex() && p.getMediaItemAt(index).mediaId.equals(tracks.get(i).id)) gone.add(index);
      }
      gone.sort(Collections.reverseOrder());
      for (int index : gone) p.removeMediaItem(index);
    });
  }

  void toggle() {
    if (host.player == null) { host.toast("재생을 준비하고 있습니다. 잠시 후 다시 눌러 주세요."); return; }
    PlaybackCommands.toggle(host.player, () -> {
      if (host.library.tracks.isEmpty()) host.importMenu();
      else play(host.library.tracks, 0);
    });
  }

  /** The songs in the order heard, for saving or sharing the queue. */
  List<Track> songs() {
    List<Track> songs = new ArrayList<>();
    Player p = PlayQueue.player() == null ? host.player : PlayQueue.player();
    if (p == null) return songs;
    for (int index : PlayQueue.order(p)) {
      Track t = host.library.find(p.getMediaItemAt(index).mediaId);
      if (t != null) songs.add(t);
    }
    return songs;
  }

  private final class Rows extends BaseAdapter implements Player.Listener, View.OnAttachStateChangeListener {
    final ReorderList list = new ReorderList(host);
    final List<Integer> order = new ArrayList<>();
    final List<MediaItem> items = new ArrayList<>();
    int playing = -1;
    Runnable changed = () -> {};
    private ExoPlayer source;

    Rows() {
      list.setVerticalScrollBarEnabled(false);
      list.setAdapter(this);
      list.addOnAttachStateChangeListener(this);
      list.moves = new ReorderList.Moves() {
        public void swap(int from, int to) {
          items.add(to, items.remove(from));
          order.add(to, order.remove(from));
          if (playing == from) playing = to;
          else if (from < playing && to >= playing) playing--;
          else if (from > playing && to <= playing) playing++;
          notifyDataSetChanged();
        }
        public void drop(int from, int to) {
          ExoPlayer p = PlayQueue.player();
          if (p != null) PlayQueue.move(p, from, to);
        }
      };
      read();
    }

    void read() {
      if (list.dragging()) return;
      order.clear();
      items.clear();
      playing = -1;
      Player p = PlayQueue.player() == null ? host.player : PlayQueue.player();
      if (p != null) {
        order.addAll(PlayQueue.order(p));
        for (int index : order) items.add(p.getMediaItemAt(index));
        playing = order.indexOf(p.getCurrentMediaItemIndex());
      }
      notifyDataSetChanged();
      changed.run();
    }

    public void onViewAttachedToWindow(View v) {
      source = PlayQueue.player();
      if (source != null) source.addListener(this);
      read();
    }

    public void onViewDetachedFromWindow(View v) {
      if (source != null) source.removeListener(this);
      source = null;
    }

    @Override public void onEvents(Player p, Player.Events events) {
      if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
          Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) read();
    }

    public int getCount() { return items.size(); }
    public MediaItem getItem(int p) { return items.get(p); }
    public long getItemId(int p) { return p; }

    public View getView(int place, View old, ViewGroup parent) {
      MediaItem item = items.get(place);
      Track track = host.library.find(item.mediaId);
      boolean now = place == playing;
      String name = String.valueOf(item.mediaMetadata.title);
      LinearLayout row = host.row();
      row.setPadding(host.dp(8), host.dp(6), 0, host.dp(6));
      if (now) row.setBackground(host.shape(host.glass, 16));
      else row.setBackground(host.pages.ripple(16));
      ImageView cover = new ImageView(host);
      cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
      cover.setBackground(host.shape(host.card, 10));
      cover.setClipToOutline(true);
      host.artwork(cover, track);
      row.addView(cover, new LinearLayout.LayoutParams(host.dp(44), host.dp(44)));
      LinearLayout labels = host.column();
      labels.setPadding(host.dp(12), 0, host.dp(4), 0);
      TextView title = host.text(name, 15, now ? host.accent : place < playing ? host.muted : host.ink);
      title.setSingleLine();
      title.setEllipsize(TextUtils.TruncateAt.END);
      labels.addView(title);
      TextView detail = host.text((now ? host.tr("지금 재생") + " · " : "") + item.mediaMetadata.artist, 12, host.muted);
      detail.setSingleLine();
      detail.setEllipsize(TextUtils.TruncateAt.END);
      detail.setPadding(0, host.dp(4), 0, 0);
      labels.addView(detail);
      row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
      TextView drop = host.icon("close", name + " · " + host.tr("대기열에서 빼기"), () -> {
        ExoPlayer p = PlayQueue.player();
        if (p == null || place >= items.size() || items.get(place) != item) return;
        host.undo.show(String.format(host.tr("‘%s’ 대기열에서 뺐습니다"), name), PlayQueue.remove(p, place));
      });
      host.setIcon(drop, "close", host.muted, 17);
      row.addView(drop);
      list.handle(row, place, items.size(), name);
      row.setOnClickListener(v -> {
        ExoPlayer p = PlayQueue.player();
        if (p == null || place >= order.size()) return;
        p.seekTo(order.get(place), PlaybackContinuity.position(host, track));
        p.prepare();
        p.play();
      });
      return row;
    }
  }

  void buildInlineQueue(LinearLayout parent) {
    TextView heading = host.text("재생 대기열", 16, host.ink);
    heading.setPadding(host.dp(8), host.dp(8), 0, host.dp(12));
    parent.addView(heading);
    Rows rows = new Rows();
    parent.addView(rows.list, new LinearLayout.LayoutParams(-1, 0, 1));
    rows.list.setSelection(Math.max(0, rows.playing));
  }

  void showQueue() {
    if (ready() == null) return;
    LinearLayout panel = host.column();
    TextView summary = host.text("", 13, host.muted);
    summary.setPadding(host.dp(4), 0, 0, host.dp(8));
    summary.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    panel.addView(summary);
    Rows rows = new Rows();
    panel.addView(rows.list, new LinearLayout.LayoutParams(-1, 0, 1));
    TextView empty = host.text("대기열이 비어 있습니다", 16, host.muted);
    empty.setGravity(Gravity.CENTER);
    panel.addView(empty, new LinearLayout.LayoutParams(-1, 0, 1));
    rows.list.setEmptyView(empty);
    SheetDialog dialog = new SheetDialog.Builder(host).setTitle("재생 대기열").setFlexibleView(panel).create();
    LinearLayout actions = host.row();
    TextView save = host.pages.link("playlist", "재생목록으로 저장", () -> {
      dialog.dismiss();
      host.studio.queue();
    });
    TextView clear = host.pages.link("trash", "대기열 비우기", () -> {
      ExoPlayer p = PlayQueue.player();
      if (p != null) host.undo.show("지금 듣는 곡만 남겼습니다", PlayQueue.clear(p));
    });
    actions.addView(save, new LinearLayout.LayoutParams(0, -2, 1));
    actions.addView(clear, new LinearLayout.LayoutParams(0, -2, 1));
    LinearLayout more = host.column();
    host.settingSwitch(more, "대기열이 끝나면 비슷한 곡 이어 듣기", EndlessQueue.on(host), on -> EndlessQueue.turn(host, on));
    panel.addView(more);
    panel.addView(actions);
    TextView browse = host.pages.link("music", "나의 음악", () -> {
      dialog.dismiss();
      host.now = host.fullLyrics = host.pages.inTools = host.pages.inLyrics = false;
      host.tab = "곡";
      host.query = host.albumFilter = host.playlistFilter = "";
      host.render();
    });
    panel.addView(browse);
    rows.changed = () -> {
      int count = rows.items.size();
      actions.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
      browse.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
      summary.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
      clear.setEnabled(count > 1);
      clear.setAlpha(count > 1 ? 1 : .5f);
      ExoPlayer p = PlayQueue.player();
      summary.setText(String.format(Locale.getDefault(), host.tr("현재 곡  %1$d / %2$d곡"), rows.playing + 1, count)
          + (p != null && p.getShuffleModeEnabled() ? " · " + host.tr("셔플된 순서") : ""));
    };
    rows.changed.run();
    dialog.show();
    rows.list.setSelection(Math.max(0, rows.playing - 1));
  }
}
