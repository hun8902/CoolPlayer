package com.coolplayer.android;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.session.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

final class QueuePanel {
  final MainActivity host;

  QueuePanel(MainActivity host) {
    this.host = host;
  }

  void play(java.util.List<Library.Track> tracks, int index) {
    if (host.player == null) {
      host.toast("재생 서비스를 준비하고 있습니다");
      return;
    }
    if (index < 0 || index >= tracks.size()) return;
    ArrayList<MediaItem> items = new ArrayList<>();
    for (Library.Track t : new ArrayList<>(tracks)) items.add(t.media());
    host.player.setMediaItems(items, index, PlaybackContinuity.position(host, tracks.get(index)));
    host.player.prepare();
    host.player.play();
  }

  void toggle() {
    if (host.player != null)
      PlaybackCommands.toggle(host.player, () -> play(host.library.tracks, 0));
  }

  void buildInlineQueue(LinearLayout parent) {
    TextView heading = host.text(host.tr("재생 대기열"), 16, host.ink);
    heading.setPadding(host.dp(8), host.dp(8), 0, host.dp(12));
    parent.addView(heading);
    ListView queue = new ListView(host);
    queue.setDivider(null);
    queue.setVerticalScrollBarEnabled(false);
    BaseAdapter items =
        new BaseAdapter() {
          public int getCount() {
            return host.player == null ? 0 : host.player.getMediaItemCount();
          }

          public Object getItem(int p) {
            return host.player.getMediaItemAt(p);
          }

          public long getItemId(int p) {
            return p;
          }

          public View getView(int p, View old, ViewGroup container) {
            MediaItem item = host.player.getMediaItemAt(p);
            LinearLayout entry = host.row();
            entry.setPadding(host.dp(8), host.dp(8), host.dp(4), host.dp(8));
            ImageView art = new ImageView(host);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.setBackground(host.shape(host.card, 8));
            art.setClipToOutline(true);
            host.artwork(art, host.library.find(item.mediaId));
            entry.addView(art, new LinearLayout.LayoutParams(host.dp(42), host.dp(42)));
            LinearLayout names = host.column();
            names.setPadding(host.dp(12), 0, 0, 0);
            TextView title =
                host.text(
                    String.valueOf(item.mediaMetadata.title),
                    15,
                    p == host.player.getCurrentMediaItemIndex() ? host.accent : host.ink);
            title.setSingleLine();
            title.setEllipsize(TextUtils.TruncateAt.END);
            TextView artist = host.text(String.valueOf(item.mediaMetadata.artist), 12, host.muted);
            artist.setSingleLine();
            artist.setEllipsize(TextUtils.TruncateAt.END);
            names.addView(title);
            names.addView(artist);
            entry.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
            entry.setOnClickListener(
                v -> {
                  host.player.seekTo(
                      p, PlaybackContinuity.position(host, host.library.find(item.mediaId)));
                  host.player.play();
                });
            return entry;
          }
        };
    queue.setAdapter(items);
    parent.addView(queue, new LinearLayout.LayoutParams(-1, 0, 1));
    Player.Listener listener =
        new Player.Listener() {
          public void onEvents(Player source, Player.Events events) {
            items.notifyDataSetChanged();
          }
        };
    queue.addOnAttachStateChangeListener(
        new View.OnAttachStateChangeListener() {
          public void onViewAttachedToWindow(View v) {
            if (host.player != null) host.player.addListener(listener);
          }

          public void onViewDetachedFromWindow(View v) {
            if (host.player != null) host.player.removeListener(listener);
          }
        });
    queue.setSelection(
        host.player == null ? 0 : Math.max(0, host.player.getCurrentMediaItemIndex()));
  }

  void showQueue() {
    if (host.player == null) return;
    LinearLayout panel = host.column();
    TextView summary = host.text(host.tr("다음 재생"), 13, host.muted);
    summary.setPadding(0, 0, 0, host.dp(12));
    panel.addView(summary);
    ListView queue = new ListView(host);
    queue.setDivider(null);
    queue.setVerticalScrollBarEnabled(false);
    panel.addView(queue, new LinearLayout.LayoutParams(-1, 0, 1));
    BaseAdapter queueAdapter =
        new BaseAdapter() {
          public int getCount() {
            return host.player.getMediaItemCount();
          }

          public Object getItem(int p) {
            return host.player.getMediaItemAt(p);
          }

          public long getItemId(int p) {
            return p;
          }

          public View getView(int position, View old, ViewGroup parent) {
            MediaItem item = host.player.getMediaItemAt(position);
            Library.Track track = host.library.find(item.mediaId);
            LinearLayout row = host.row();
            row.setPadding(host.dp(10), host.dp(10), host.dp(2), host.dp(10));
            if (position == host.player.getCurrentMediaItemIndex())
              row.setBackground(host.shape(host.card, 16));
            ImageView cover = new ImageView(host);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackground(host.shape(host.card, 10));
            cover.setClipToOutline(true);
            host.artwork(cover, track);
            row.addView(cover, new LinearLayout.LayoutParams(host.dp(46), host.dp(46)));
            LinearLayout labels = host.column();
            labels.setPadding(host.dp(12), 0, host.dp(4), 0);
            TextView title =
                host.text(
                    String.valueOf(item.mediaMetadata.title),
                    15,
                    position == host.player.getCurrentMediaItemIndex() ? host.accent : host.ink);
            title.setSingleLine();
            title.setEllipsize(TextUtils.TruncateAt.END);
            labels.addView(title);
            TextView detail =
                host.text(
                    (position == host.player.getCurrentMediaItemIndex() ? "지금 재생 · " : "")
                        + String.valueOf(item.mediaMetadata.artist),
                    12,
                    host.muted);
            detail.setSingleLine();
            detail.setEllipsize(TextUtils.TruncateAt.END);
            detail.setPadding(0, host.dp(5), 0, 0);
            labels.addView(detail);
            row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            row.setOnClickListener(
                v -> {
                  if (position < host.player.getMediaItemCount()) {
                    host.player.seekTo(position, PlaybackContinuity.position(host, track));
                    host.player.play();
                  }
                });
            row.addView(
                host.icon(
                    "more",
                    "대기열 곡 메뉴",
                    () ->
                        new SheetDialog.Builder(host)
                            .setTitle(String.valueOf(item.mediaMetadata.title))
                            .setItems(
                                new String[] {"위로 이동", "아래로 이동", "대기열에서 제거"},
                                (d, w) -> {
                                  if (position >= host.player.getMediaItemCount()
                                      || !host.player
                                          .getMediaItemAt(position)
                                          .mediaId
                                          .equals(item.mediaId)) return;
                                  if (w == 0 && position > 0)
                                    host.player.moveMediaItem(position, position - 1);
                                  else if (w == 1 && position + 1 < host.player.getMediaItemCount())
                                    host.player.moveMediaItem(position, position + 1);
                                  else if (w == 2) host.player.removeMediaItem(position);
                                })
                            .show()));
            return row;
          }
        };
    queue.setAdapter(queueAdapter);
    TextView empty = host.text(host.tr("대기열이 비어 있습니다"), 16, host.muted);
    panel.addView(empty);
    queue.setEmptyView(empty);
    SheetDialog dialog =
        new SheetDialog.Builder(host)
            .setTitle("재생 대기열")
            .setFlexibleView(panel)
            .setNeutralButton(
                "대기열 비우기",
                (d, w) ->
                    new SheetDialog.Builder(host)
                        .setTitle("대기열을 비울까요?")
                        .setMessage("현재 재생도 멈춥니다. 보관함의 음원은 유지됩니다.")
                        .setPositiveButton("비우기", (dd, ww) -> host.player.clearMediaItems())
                        .setNegativeButton("취소", null)
                        .show())
            .create();
    Player.Listener listener =
        new Player.Listener() {
          @Override
          public void onEvents(Player p, Player.Events events) {
            queueAdapter.notifyDataSetChanged();
          }
        };
    host.player.addListener(listener);
    dialog.setOnDismissListener(
        d -> {
          if (host.player != null) host.player.removeListener(listener);
        });
    dialog.show();
    queue.setSelection(Math.max(0, host.player.getCurrentMediaItemIndex()));
  }
}
