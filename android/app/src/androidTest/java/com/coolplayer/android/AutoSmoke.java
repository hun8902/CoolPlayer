package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.ComponentName;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.media.MediaMetadata;
import android.os.Bundle;
import android.net.Uri;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Exercises the legacy media browser protocol used by Android Auto, on an emulator. */
public class AutoSmoke extends Instrumentation {
  private MediaBrowser browser;
  private MediaController controller;
  @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
  private void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
  @Override public void onStart() {
    Bundle report = new Bundle();
    try {
      CountDownLatch connected = new CountDownLatch(1);
      runOnMainSync(() -> {
        browser = new MediaBrowser(getTargetContext(), new ComponentName("com.coolplayer.android",
            "com.coolplayer.android.PlaybackService"), new MediaBrowser.ConnectionCallback() {
          @Override public void onConnected() { connected.countDown(); }
        }, null);
        browser.connect();
      });
      check(connected.await(20, TimeUnit.SECONDS), "legacy browser connection");
      CountDownLatch loaded = new CountDownLatch(1);
      AtomicReference<List<MediaBrowser.MediaItem>> children = new AtomicReference<>();
      runOnMainSync(() -> browser.subscribe(AutoLibraryCallback.RECENT, new MediaBrowser.SubscriptionCallback() {
        @Override public void onChildrenLoaded(String id, List<MediaBrowser.MediaItem> items) {
          children.set(items); loaded.countDown();
        }
      }));
      check(loaded.await(20, TimeUnit.SECONDS), "browse children");
      check(children.get().size() >= 2, "bundled tracks available");
      String id = "cool-player-experience-morning-blue";
      check(children.get().stream().anyMatch(i -> i.getMediaId().endsWith(id) && i.isPlayable()), "Morning Blue playable");
      runOnMainSync(() -> {
        controller = new MediaController(getTargetContext(), browser.getSessionToken());
        controller.getTransportControls().playFromMediaId(id, null);
      });
      MediaMetadata metadata = null;
      for (int n=0; n<100; n++) {
        metadata = controller.getMetadata();
        if (metadata != null && "Morning Blue".equals(metadata.getString(MediaMetadata.METADATA_KEY_TITLE))) break;
        Thread.sleep(100);
      }
      check(metadata != null && "Morning Blue".equals(metadata.getString(MediaMetadata.METADATA_KEY_TITLE)), "play by ID metadata");
      String artwork = metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI);
      if (artwork == null) artwork = metadata.getString(MediaMetadata.METADATA_KEY_ART_URI);
      if (artwork == null) artwork = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
      check(artwork != null && artwork.startsWith("content://"), "content artwork URI");
      try (java.io.InputStream in = getTargetContext().getContentResolver().openInputStream(Uri.parse(artwork))) {
        check(android.graphics.BitmapFactory.decodeStream(in) != null, "read and decode cover");
      }
      for (int n=0; n<100 && (controller.getPlaybackState() == null || controller.getPlaybackState().getState() != 3); n++) Thread.sleep(100);
      check(controller.getPlaybackState() != null && controller.getPlaybackState().getState() == 3, "playback reaches PLAYING");
      controller.getTransportControls().pause();
      controller.getTransportControls().playFromSearch("Morning Blue", null);
      Thread.sleep(1000);
      check("Morning Blue".equals(controller.getMetadata().getString(MediaMetadata.METADATA_KEY_TITLE)), "play from search");
      controller.getTransportControls().pause();
      report.putString("stream", "PASS: legacy connection, browse, Morning Blue play by ID, metadata, content cover decode, playback, search\nARTWORK=" + artwork);
      finish(-1, report);
    } catch (Throwable error) {
      report.putString("stream", "FAIL: " + android.util.Log.getStackTraceString(error)); finish(0, report);
    } finally {
      if (browser != null) runOnMainSync(() -> browser.disconnect());
    }
  }
}
