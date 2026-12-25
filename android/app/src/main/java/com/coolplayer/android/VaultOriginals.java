package com.coolplayer.android;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import android.provider.*;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.util.*;

/** Removes the files whose encrypted copies were checked. The system asks before anything is deleted. */
final class VaultOriginals {
  static final int REQUEST = 312;
  private static VaultOriginals waiting;
  private final MainActivity a;
  private final List<Uri> left;
  private final Set<Uri> done = new LinkedHashSet<>();
  private List<Uri> asked = new ArrayList<>();
  private int rounds;

  private VaultOriginals(MainActivity a, List<Uri> uris) {
    this.a = a;
    left = new ArrayList<>(new LinkedHashSet<>(uris));
  }

  static void remove(MainActivity a, List<Uri> uris) {
    waiting = new VaultOriginals(a, uris);
    waiting.next();
  }

  static void answered(MainActivity a, boolean allowed) {
    VaultOriginals w = waiting;
    if (w == null || w.a != a) return;
    if (!allowed) {
      w.finish();
      return;
    }
    if (Build.VERSION.SDK_INT >= 30) {
      w.done.addAll(w.asked);
      w.left.removeAll(w.asked);
      w.finish();
    } else w.next();
  }

  /** The same file as the system's media list knows it, or null. */
  private Uri media(Uri uri) {
    if (MediaStore.AUTHORITY.equals(uri.getAuthority())) return uri;
    if (Build.VERSION.SDK_INT < 29) return null;
    try {
      return MediaStore.getMediaUri(a, uri);
    } catch (RuntimeException unknown) {
      return null;
    }
  }

  private boolean direct(Uri uri) {
    try {
      if ("file".equals(uri.getScheme())) return RemoteSaver.owns(a, new File(uri.getPath())) && new File(uri.getPath()).delete();
      return DocumentsContract.isDocumentUri(a, uri) && DocumentsContract.deleteDocument(a.getContentResolver(), uri);
    } catch (IOException | RuntimeException refused) {
      return false;
    }
  }

  private void next() {
    rounds++;
    RemoteLogins.work.execute(() -> {
      Map<Uri, Uri> consent = new LinkedHashMap<>();
      IntentSender single = null;
      for (Uri uri : new ArrayList<>(left)) {
        if (direct(uri)) {
          done.add(uri);
          left.remove(uri);
          continue;
        }
        Uri media = media(uri);
        if (media == null) continue;
        if (Build.VERSION.SDK_INT >= 30) consent.put(uri, media);
        else
          try {
            if (a.getContentResolver().delete(media, null, null) > 0) {
              done.add(uri);
              left.remove(uri);
            }
          } catch (SecurityException e) {
            if (Build.VERSION.SDK_INT == 29 && e instanceof RecoverableSecurityException
                && rounds <= left.size() + done.size() + 1) {
              single = ((RecoverableSecurityException) e).getUserAction().getActionIntent().getIntentSender();
              break;
            }
          }
      }
      IntentSender sender = single;
      asked = new ArrayList<>(consent.keySet());
      a.organizer.ui(() -> {
        try {
          IntentSender ask = Build.VERSION.SDK_INT >= 30 && !consent.isEmpty()
              ? MediaStore.createDeleteRequest(a.getContentResolver(), new LinkedHashSet<>(consent.values())).getIntentSender()
              : sender;
          if (ask == null) finish();
          else a.startIntentSenderForResult(ask, REQUEST, null, 0, 0, 0);
        } catch (IntentSender.SendIntentException | RuntimeException e) {
          finish();
        }
      });
    });
  }

  private void finish() {
    waiting = null;
    Set<String> gone = new HashSet<>();
    for (Uri uri : done) {
      Set<String> keys = new HashSet<>(Collections.singleton(MusicFiles.key(uri.toString())));
      Uri media = "file".equals(uri.getScheme()) ? null : media(uri);
      if (media != null) keys.add(media.toString());
      for (String key : new String[] {uri.toString(), media == null ? "" : media.toString()}) {
        Track t = key.isEmpty() ? null : a.library.byDocument(key);
        if (t != null) keys.add(MusicFiles.key(t.uri));
      }
      for (Track t : a.library.tracks) if (keys.contains(MusicFiles.key(t.uri))) gone.add(t.id);
    }
    if (!gone.isEmpty()) {
      a.library.tracks.removeIf(t -> gone.contains(t.id));
      for (List<String> ids : a.library.playlists.values()) ids.removeAll(gone);
      PlaybackService.removeDeleted(gone);
      // Undo would bring back the names of songs that were just hidden.
      LibraryStore.get(a).irreversible();
      a.library.save();
      if (a.visibleScreen) a.render();
    }
    if (left.isEmpty()) a.toast("원본을 지웠습니다. 이제 비공개 보관함에서만 들을 수 있습니다");
    else if (a.visibleScreen && !a.destroyed)
      new SheetDialog.Builder(a).setTitle("원본이 남아 있습니다")
          .setMessage(String.format(a.tr("%d곡의 원본은 지우지 못했습니다. 완전히 숨기려면 파일 관리 앱에서 직접 지워 주세요."), left.size()))
          .setNegativeButton("닫기", null).show();
  }
}
