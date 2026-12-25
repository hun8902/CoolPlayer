package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.os.*;
import android.view.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import com.coolplayer.android.Library.Track;
import java.util.*;
import java.util.function.*;

/** Album order, the queue as it is heard, songs that cannot be played, browsing and picking several songs. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class QueueRegression extends Instrumentation {
  private int checks;
  private boolean saved;
  private MainActivity a;
  private final List<Track> songs = new ArrayList<>();

  private void check(boolean ok, String message) {
    checks++;
    if (!ok) throw new AssertionError(message);
  }

  @Override public void runOnMainSync(Runnable work) {
    Throwable[] failure = {null};
    super.runOnMainSync(() -> {
      try { work.run(); } catch (Throwable error) { failure[0] = error; }
    });
    if (failure[0] != null) throw new AssertionError(failure[0]);
  }

  private void await(BooleanSupplier ready, String what) {
    long end = SystemClock.uptimeMillis() + 9000;
    boolean[] done = {false};
    while (SystemClock.uptimeMillis() < end) {
      runOnMainSync(() -> done[0] = ready.getAsBoolean());
      if (done[0]) return;
      SystemClock.sleep(20);
    }
    throw new AssertionError("timeout: " + what);
  }

  private static Track track(String title, String artist, String album, String disc, String number, String file) {
    Track t = new Track();
    t.id = "queue-test-" + UUID.randomUUID();
    t.title = title;
    t.artist = artist;
    t.album = album;
    t.disc = disc;
    t.number = number;
    t.uri = file;
    t.duration = 200000;
    return t;
  }

  private static String titles(List<Track> songs) {
    StringBuilder out = new StringBuilder();
    for (Track t : songs) out.append(t.title);
    return out.toString();
  }

  private String heard(Player p) {
    StringBuilder out = new StringBuilder();
    for (int index : PlayQueue.order(p)) out.append(p.getMediaItemAt(index).mediaMetadata.title);
    return out.toString();
  }

  private String ahead(Player p) {
    String all = heard(p);
    return all.substring(all.indexOf(String.valueOf(p.getCurrentMediaItem().mediaMetadata.title)));
  }

  private void order() {
    List<Track> album = new ArrayList<>(Arrays.asList(
        track("d", "A", "X", "2/2", "1/9", "file:///m/x1.mp3"), track("c", "A", "X", "1/2", "10/12", "file:///m/x2.mp3"),
        track("a", "A", "X", "1", "1", "file:///m/x3.mp3"), track("b", "A", "X", "", "2/12", "file:///m/x4.mp3")));
    SongOrder.sort(album, SongOrder.NUMBER, false);
    check(titles(album).equals("abcd"), "disc and track " + titles(album));
    SongOrder.sort(album, SongOrder.NUMBER, true);
    check(titles(album).equals("dcba"), "reverse");
    List<Track> coded = new ArrayList<>(Arrays.asList(track("b", "A", "X", "", "2005", "file:///m/1.mp3"), track("a", "A", "X", "", "1012", "file:///m/2.mp3")));
    SongOrder.sort(coded, SongOrder.NUMBER, false);
    check(titles(coded).equals("ab"), "catalogue numbers");
    List<Track> plain = new ArrayList<>(Arrays.asList(track("c", "A", "X", "", "", "file:///m/10%20song.mp3"),
        track("a", "A", "X", "", "", "file:///m/1%20song.mp3"), track("b", "A", "X", "", "", "file:///m/2%20song.mp3")));
    SongOrder.sort(plain, SongOrder.NUMBER, false);
    check(titles(plain).equals("abc"), "file names count as people do");
    check(SongOrder.section("까만 밤").equals("ㄱ") && SongOrder.section("(live)").equals("L") && SongOrder.section("さくら").equals("あ")
        && SongOrder.section("7 rings").equals("#"), "index marks");

    List<Track> mixed = new ArrayList<>(Arrays.asList(track("1", "가", "모음집", "", "1", "file:///one/1.mp3"),
        track("2", "나", "모음집", "", "2", "file:///one/2.mp3"), track("3", "다", "모음집", "", "3", "file:///one/3.mp3")));
    SongOrder.shelve(mixed);
    check(SongOrder.albums(mixed).size() == 1 && mixed.get(0).albumLabel().contains(SongOrder.MANY), "a compilation is one album");
    List<Track> guest = new ArrayList<>(Arrays.asList(track("1", "아이유", "꽃", "", "1", "file:///two/1.mp3"),
        track("2", "아이유 (feat. 김창완)", "꽃", "", "2", "file:///two/2.mp3"), track("3", "아이유", "꽃", "", "3", "file:///two/3.mp3")));
    SongOrder.shelve(guest);
    check(SongOrder.albums(guest).firstKey().equals("꽃 · 아이유"), "guests stay on the album");
    List<Track> hits = new ArrayList<>(Arrays.asList(track("1", "가", "Best", "", "1", "content://com.android.externalstorage.documents/tree/x/document/primary%3AMusic%2FA%2F1.mp3"),
        track("2", "나", "Best", "", "1", "content://com.android.externalstorage.documents/tree/x/document/primary%3AMusic%2FB%2F1.mp3")));
    SongOrder.shelve(hits);
    check(SongOrder.albums(hits).size() == 2, "same title in other folders stays apart");
    check("primary:Music".equals(SongBrowser.child("", "primary:Music/A/B")) && "primary:Music/A".equals(SongBrowser.child("primary:Music", "primary:Music/A/B"))
        && SongBrowser.child("primary:Mus", "primary:Music/A") == null && SongBrowser.child("primary:Music", "primary:Music") == null, "folder steps");
  }

  private void queue(boolean mixed) {
    String how = mixed ? " (shuffled)" : "";
    runOnMainSync(() -> {
      ExoPlayer p = PlayQueue.player();
      p.setShuffleModeEnabled(mixed);
      a.play(songs.subList(0, 6), 2);
      p.setVolume(0);
      check(ahead(p).startsWith("C") && ahead(p).length() == (mixed ? 6 : 4), "starts at the chosen song" + how + ahead(p));
      a.queuePanel.next(Collections.singletonList(songs.get(6)));
      a.queuePanel.next(Collections.singletonList(songs.get(7)));
      check(ahead(p).startsWith("CGH"), "next keeps the tapped order" + how + ahead(p));
      a.queuePanel.append(Collections.singletonList(songs.get(8)));
      check(heard(p).endsWith("I") && p.getMediaItemCount() == 9, "added at the end" + how);
    });
    await(() -> heard(a.player).equals(heard(PlayQueue.player())), "the screen sees the same order" + how);
    runOnMainSync(() -> {
      ExoPlayer p = PlayQueue.player();
      p.seekToNextMediaItem();
      check(p.getCurrentMediaItem().mediaId.equals(songs.get(6).id), "the added song is really next" + how);
      String before = heard(p);
      int at = before.indexOf('H');
      PlayQueue.move(p, at, 0);
      check(heard(p).equals("H" + before.replace("H", "")), "moved" + how + heard(p));
      PlayQueue.move(p, 0, at);
      check(heard(p).equals(before), "moved back" + how);
      Runnable undo = PlayQueue.remove(p, at);
      check(!heard(p).contains("H"), "removed" + how);
      undo.run();
      check(heard(p).equals(before), "put back" + how + heard(p) + " " + before);
      undo = PlayQueue.clear(p);
      check(heard(p).equals("G"), "only the song being heard" + how);
      undo.run();
      check(heard(p).equals(before), "queue restored" + how + heard(p) + " " + before);
      PlayQueue.jump(p, songs.get(4).media(), 1000);
      check(p.getCurrentMediaItem().mediaId.equals(songs.get(4).id) && p.getMediaItemCount() == 9, "a bookmark keeps the queue" + how);
      PlaybackService.active().saveQueue();
      String saved = a.getSharedPreferences("playback", 0).getString("order", "");
      check(mixed ? saved.equals(new org.json.JSONArray(PlayQueue.order(p)).toString()) : saved.isEmpty(), "order kept for next time" + how);
    });
  }

  private void broken() {
    runOnMainSync(() -> {
      PlayQueue.player().setShuffleModeEnabled(false);
      a.broken.clear();
      a.play(Arrays.asList(songs.get(9), songs.get(1)), 0);
    });
    await(() -> PlayQueue.player().getCurrentMediaItem().mediaId.equals(songs.get(1).id) && PlayQueue.player().isPlaying(), "a broken song is passed over");
    runOnMainSync(() -> {
      check(a.broken.containsKey(songs.get(9).id) && a.undo.visible(), "one notice instead of a dialog");
      check(SheetDialog.top(a) == null, "nothing to dismiss");
      a.undo.remove();
      PlayQueue.player().pause();
    });
  }

  private void screens() {
    runOnMainSync(() -> {
      a.now = a.fullLyrics = false;
      a.tab = "곡";
      a.query = a.albumFilter = a.playlistFilter = "";
      a.browser.restore("1:");
      a.render();
      check(a.browser.listing() && a.browser.groups().containsKey("대기열 가수"), "artists");
      a.browser.open(SongBrowser.ARTISTS, "대기열 가수");
      check(a.visible.size() == 10 && a.browser.inside(), "songs of one artist " + a.visible.size());
      a.navigateBack();
      check(a.browser.listing(), "back to the artists");
      a.browser.restore("0:");
      a.albumFilter = songs.get(0).albumLabel();
      a.render();
      check(titles(a.visible).equals("ABCDEFGHIJ"), "album in track order " + titles(a.visible));
      a.selection.begin(songs.get(1));
      a.selection.toggle(songs.get(0));
      check(titles(a.selection.songs()).equals("AB") && a.mini.getVisibility() == View.GONE, "picked in list order");
      a.navigateBack();
      check(!a.selection.active && a.mini.getVisibility() == View.VISIBLE && !a.albumFilter.isEmpty(), "back leaves the choice first");
      int before = a.library.tracks.size();
      a.library.playlists.put("대기열 시험", new ArrayList<>(Arrays.asList(songs.get(0).id, songs.get(1).id, songs.get(0).id)));
      LibraryUndo.remove(a, Collections.singletonList(songs.get(0)));
      check(a.library.tracks.size() == before - 1 && a.library.playlists.get("대기열 시험").size() == 1, "removed everywhere");
      press("실행 취소");
      check(a.library.tracks.size() == before && a.library.playlists.get("대기열 시험").size() == 3
          && a.library.find(songs.get(0).id) != null, "undo brings back song and lists");
      a.library.playlists.remove("대기열 시험");
      a.queuePanel.showQueue();
      check(SheetDialog.top(a) != null, "queue opens");
    });
    await(() -> SheetDialog.top(a).getWindow().getDecorView().getWidth() > 0, "queue laid out");
    runOnMainSync(() -> SheetDialog.top(a).dismiss());
  }

  private void press(String label) {
    View key = find(a.getWindow().getDecorView(), label);
    check(key != null, "missing " + label);
    key.performClick();
  }

  private View find(View v, String label) {
    if (v instanceof android.widget.TextView && a.tr(label).contentEquals(((android.widget.TextView) v).getText())) return v;
    if (v instanceof ViewGroup)
      for (int i = ((ViewGroup) v).getChildCount() - 1; i >= 0; i--) {
        View found = find(((ViewGroup) v).getChildAt(i), label);
        if (found != null) return found;
      }
    return null;
  }

  @Override public void onCreate(Bundle arguments) {
    super.onCreate(arguments);
    start();
  }

  @Override public void onStart() {
    Bundle report = new Bundle();
    int result = -1;
    try {
      order();
      a = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      await(() -> a.player != null && a.library != null && PlayQueue.player() != null, "service");
      runOnMainSync(() -> {
        a.library.tracks.removeIf(t -> t.id.startsWith("queue-test-"));
        a.library.reindex();
        String demo = a.library.tracks.stream().filter(t -> t.uri.startsWith("file:")).findFirst().get().uri;
        for (int i = 0; i < 10; i++) {
          Track t = track("" + (char) ('A' + i), "대기열 가수", "대기열 앨범", "", (i + 1) + "/10", i == 9 ? "file:///missing/none.mp3" : demo);
          songs.add(t);
        }
        for (int i : new int[] {4, 9, 0, 7, 2, 5, 1, 8, 3, 6}) a.library.append(songs.get(i));
      });
      queue(false);
      queue(true);
      broken();
      screens();
      report.putString("stream", "PASS " + checks + " queue checks\n");
    } catch (Throwable e) {
      result = 0;
      report.putString("stream", "FAIL after " + checks + " " + android.util.Log.getStackTraceString(e));
    } finally {
      if (a != null) runOnMainSync(() -> {
        if (PlayQueue.player() != null) {
          PlayQueue.player().setShuffleModeEnabled(false);
          PlayQueue.player().clearMediaItems();
          PlayQueue.player().setVolume(1);
        }
        a.library.tracks.removeIf(t -> t.id.startsWith("queue-test-"));
        a.library.playlists.remove("대기열 시험");
        a.library.save(null, ok -> saved = true);
      });
      if (a != null) await(() -> saved, "cleaned up");
    }
    finish(result, report);
  }
}
