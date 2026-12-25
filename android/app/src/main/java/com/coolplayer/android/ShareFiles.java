package com.coolplayer.android;

import android.content.*;
import android.graphics.Bitmap;
import android.net.Uri;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Hands songs and pictures to other apps. Files kept inside this app are copied out for the occasion. */
final class ShareFiles {
  static final String AUTHORITY = BuildConfig.APPLICATION_ID + ".share";

  static File folder(Context c) throws IOException {
    File dir = new File(c.getCacheDir(), "share");
    if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException();
    return dir;
  }

  static void clean(Context c) {
    File[] old = new File(c.getCacheDir(), "share").listFiles();
    if (old == null) return;
    long limit = System.currentTimeMillis() - 86_400_000L;
    for (File f : old) if (f.lastModified() < limit) f.delete();
  }

  static Uri uri(Context c, File f) {
    return androidx.core.content.FileProvider.getUriForFile(c, AUTHORITY, f);
  }

  static void songs(MainActivity a, List<Track> songs) {
    LinkedHashSet<String> seen = new LinkedHashSet<>();
    List<Track> files = new ArrayList<>();
    for (Track t : songs) if (!t.missing && seen.add(t.uri)) files.add(t);
    if (files.isEmpty()) { a.toast("공유할 수 있는 파일이 없습니다"); return; }
    if (files.size() > 100) { a.toast("한 번에 100곡까지 공유할 수 있습니다"); return; }
    a.io.execute(() -> {
      ArrayList<Uri> uris = new ArrayList<>();
      try {
        clean(a);
        for (Track t : files) {
          Uri uri = Uri.parse(t.uri);
          if ("file".equals(uri.getScheme())) {
            File copy = new File(folder(a), SongOrder.file(t));
            Files.copy(new File(uri.getPath()).toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING);
            uri = uri(a, copy);
          }
          if ("content".equals(uri.getScheme())) uris.add(uri);
        }
      } catch (IOException | RuntimeException e) {
        a.toast("파일을 준비하지 못했습니다. 저장 공간을 확인해 주세요.");
        return;
      }
      a.organizer.ui(() -> {
        if (uris.isEmpty()) { a.toast("서버에 있는 곡은 먼저 기기에 저장해 주세요"); return; }
        send(a, uris, "audio/*", files.size() == 1 ? files.get(0).title : "");
      });
    });
  }

  static void picture(MainActivity a, Bitmap image, String name) {
    a.io.execute(() -> {
      try {
        clean(a);
        File f = new File(folder(a), name + ".png");
        try (OutputStream out = new FileOutputStream(f)) { image.compress(Bitmap.CompressFormat.PNG, 100, out); }
        a.organizer.ui(() -> send(a, new ArrayList<>(Collections.singletonList(uri(a, f))), "image/png", name));
      } catch (IOException | RuntimeException e) {
        a.toast("이미지를 만들지 못했습니다");
      }
    });
  }

  static void send(MainActivity a, ArrayList<Uri> uris, String type, String title) {
    Intent send = new Intent(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE).setType(type)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    if (uris.size() == 1) send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
    else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
    if (!title.isEmpty()) send.putExtra(Intent.EXTRA_TITLE, title);
    // The grant travels with the clip, also through the system's chooser.
    ClipData clip = ClipData.newRawUri("", uris.get(0));
    for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
    send.setClipData(clip);
    try {
      a.startActivity(Intent.createChooser(send, null));
    } catch (SecurityException | ActivityNotFoundException e) {
      a.toast("이 파일은 다른 앱으로 보낼 수 없습니다");
    }
  }
}
