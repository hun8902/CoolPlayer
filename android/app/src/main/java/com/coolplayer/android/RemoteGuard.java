package com.coolplayer.android;

import android.content.Context;
import android.net.*;
import android.os.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import com.coolplayer.android.Library.Track;
import com.coolplayer.android.RemoteFiles.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;

/** Looks after server songs in the player: titles and covers, Wi-Fi, and carrying on after a gap. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class RemoteGuard implements Player.Listener {
  private static final long PATIENCE = 10 * 60_000;
  private final Context context;
  private final ExoPlayer player;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private boolean awake, closed;
  private long stopped;
  private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
    @Override public void onAvailable(Network n) {
      // The address and the DNS settings arrive a moment after the network does.
      handler.postDelayed(RemoteGuard.this::resume, 1200);
    }
  };

  RemoteGuard(Context c, ExoPlayer p) {
    context = c;
    player = p;
    p.addListener(this);
    try {
      c.getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network, handler);
    } catch (RuntimeException tooMany) {
      android.util.Log.w("CoolPlayer", "Network changes are not reported");
    }
    wake();
  }

  static Problem problem(PlaybackException e) {
    int n = e == null ? -1 : e.errorCode - RemoteSource.CODE;
    return n >= 0 && n < Problem.values().length ? Problem.values()[n] : null;
  }

  /** The next song from the same server would fail in the same way. */
  static boolean stops(PlaybackException e) {
    Problem p = problem(e);
    return p != null && p != Problem.MISSING && p != Problem.DENIED && p != Problem.ANSWER;
  }

  private void resume() {
    Problem p = closed ? null : problem(player.getPlayerError());
    if (p == null || !player.getPlayWhenReady() || SystemClock.elapsedRealtime() - stopped > PATIENCE) return;
    if (p == Problem.OFFLINE || p == Problem.WIFI || p == Problem.HOST || p.retry) player.prepare();
  }

  private void wake() {
    MediaItem item = player.getCurrentMediaItem();
    boolean remote = item != null && item.localConfiguration != null
        && RemoteTracks.SCHEME.equals(item.localConfiguration.uri.getScheme());
    if (remote == awake) return;
    awake = remote;
    player.setWakeMode(remote ? C.WAKE_MODE_NETWORK : C.WAKE_MODE_LOCAL);
  }

  @Override public void onMediaItemTransition(MediaItem item, int reason) { wake(); }

  @Override public void onPlayerError(PlaybackException error) { stopped = SystemClock.elapsedRealtime(); }

  @Override public void onTracksChanged(Tracks tracks) {
    MediaItem item = player.getCurrentMediaItem();
    if (!RemoteTracks.remote(item) || tracks.isEmpty()) return;
    MediaMetadata.Builder tags = new MediaMetadata.Builder();
    int rate = 0, bits = 0;
    for (Tracks.Group g : tracks.getGroups()) {
      if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
      Format f = g.getTrackFormat(0);
      if (f.metadata != null) tags.populateFromMetadata(f.metadata);
      rate = Math.max(0, f.sampleRate);
      bits = f.pcmEncoding == C.ENCODING_PCM_16BIT ? 16 : f.pcmEncoding == C.ENCODING_PCM_24BIT ? 24
          : f.pcmEncoding == C.ENCODING_PCM_32BIT ? 32 : 0;
    }
    MediaMetadata found = tags.build();
    String id = item.mediaId;
    int sampleRate = rate, depth = bits;
    long duration = player.getDuration();
    RemoteLogins.work.execute(() -> {
      String cover = cover(found.artworkData, id);
      String words = words(id);
      handler.post(() -> learned(id, found, cover, words, Math.max(0, duration), sampleRate, depth));
    });
  }

  private String cover(byte[] art, String id) {
    if (art == null || art.length > 12_000_000) return "";
    File f = new File(context.getFilesDir(), id + ".jpg");
    if (f.length() == art.length) return f.getAbsolutePath();
    try (FileOutputStream out = new FileOutputStream(f)) {
      out.write(art);
      return f.getAbsolutePath();
    } catch (IOException full) {
      return "";
    }
  }

  private String words(String id) {
    URI file = RemoteTracks.words(id);
    Track t = Library.catalog(context).find(id);
    if (file == null || t == null || !t.lyrics.isEmpty()) return "";
    Uri uri = Uri.parse(t.uri).buildUpon().encodedPath(file.getRawPath()).build();
    try (Body body = RemoteTracks.open(context, uri, 0)) {
      return MusicFiles.validText(
          new String(Library.readBytes(body.in, 2_000_000), StandardCharsets.UTF_8).replace("\ufeff", ""));
    } catch (IOException unreadable) {
      return "";
    }
  }

  private static boolean has(CharSequence s) { return s != null && !s.toString().trim().isEmpty(); }

  private void learned(String id, MediaMetadata m, String cover, String words, long duration, int rate, int bits) {
    if (closed) return;
    boolean owned = Library.catalog(context).own(id) != null;
    Library library = owned ? LibraryStore.get(context).editing() : Library.catalog(context);
    Track t = library.find(id);
    if (t == null) return;
    Track next = t.copy();
    if (t.editedFields == 0) {
      if (has(m.title)) next.title = m.title.toString().trim();
      if (has(m.artist)) next.artist = m.artist.toString().trim();
      if (has(m.albumTitle)) next.album = m.albumTitle.toString().trim();
      if (has(m.albumArtist)) next.albumArtist = m.albumArtist.toString().trim();
      if (has(m.genre)) next.genre = m.genre.toString().trim();
      if (has(m.composer)) next.composer = m.composer.toString().trim();
      if (m.recordingYear != null) next.year = "" + m.recordingYear;
      if (m.trackNumber != null) next.number = "" + m.trackNumber;
      if (m.discNumber != null) next.disc = "" + m.discNumber;
    }
    if (duration > 0) next.duration = duration;
    if (rate > 0) next.sampleRate = rate;
    if (bits > 0) next.bitDepth = bits;
    if (next.art.isEmpty()) next.art = cover;
    if (next.lyrics.isEmpty() && !words.isEmpty()) next.lyrics = words;
    if (next.same(t)) return;
    if (owned) {
      library.replace(next);
      library.save(next);
    } else RemoteTracks.keep(context, next);
    for (int i = 0; i < player.getMediaItemCount(); i++)
      if (player.getMediaItemAt(i).mediaId.equals(id)) player.replaceMediaItem(i, next.media());
  }

  void close() {
    closed = true;
    handler.removeCallbacksAndMessages(null);
    player.removeListener(this);
    try {
      context.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
    } catch (RuntimeException notRegistered) {
      // It was refused when the player started.
    }
  }

  /** Explains why a server song stopped. False leaves the message to the usual screen. */
  static boolean show(MainActivity a, Track t, PlaybackException e) {
    Problem p = problem(e);
    if (p == null) return false;
    if (a.destroyed || !a.visibleScreen) return true;
    SheetDialog.Builder b = new SheetDialog.Builder(a)
        .setTitle("서버의 곡을 재생할 수 없습니다")
        .setMessage(a.tr(p.words)
            + (p == Problem.OFFLINE || p == Problem.WIFI ? "\n\n" + a.tr("다시 연결되면 이어서 재생합니다.") : ""))
        .setNegativeButton("닫기", null);
    RemoteLogins.Login l = t == null ? null : RemoteLogins.find(a, String.valueOf(Uri.parse(t.uri).getHost()));
    Runnable again = () -> {
      if (a.player == null) return;
      a.player.prepare();
      a.player.play();
    };
    if (l != null && !l.temporary && (p == Problem.LOGIN || p == Problem.PASSWORD))
      b.setPositiveButton("암호 입력", (d, w) -> new Nas(new RemoteMusic(a.studio)).password(l, again));
    else if (p == Problem.FORGOTTEN)
      b.setPositiveButton("음악 서버 열기", (d, w) -> new RemoteMusic(a.studio).show());
    else b.setPositiveButton("다시 시도", (d, w) -> again.run());
    if (p == Problem.WIFI) b.setNeutralButton("연결 설정", (d, w) -> new RemoteMusic(a.studio).options());
    b.show();
    return true;
  }

  static boolean details(MainActivity a, Track t) {
    if (!RemoteTracks.remote(t.uri)) return false;
    String text = t.artist + "\n" + t.album + "\n\n" + t.format
        + (t.duration > 0 ? " · " + Library.time(t.duration) : "")
        + (t.sampleRate > 0 ? " · " + t.sampleRate + " Hz" : "")
        + (t.bitDepth > 0 ? " · " + t.bitDepth + " bit" : "")
        + "\n\n" + t.mediaDocument;
    new SheetDialog.Builder(a).setTitle(t.title).setMessage(text)
        .setPositiveButton("닫기", null)
        .setNeutralButton("기기에 저장", (d, w) -> RemoteSaver.save(a, t))
        .show();
    return true;
  }
}
