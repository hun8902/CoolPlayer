package com.coolplayer.android;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** Only use explicit tags from the metadata prefix. Never send the file or path. */
final class RecordingLookup {
  static String recording(byte[] data, int length) {
    String tags = new String(data, 0, length, StandardCharsets.ISO_8859_1).replace("\u0000", "");
    Matcher mb =
        Pattern.compile(
                "(?i)(?:MusicBrainz (?:Recording|Track)"
                    + " Id|MUSICBRAINZ_TRACKID|MUSICBRAINZ_RECORDINGID)[^a-z0-9]{0,8}([0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12})")
            .matcher(tags);
    if (mb.find()) return mb.group(1);
    Matcher isrc =
        Pattern.compile("(?i)(?:ISRC=|TSRC.{0,7}?)([a-z]{2}[a-z0-9]{3}[0-9]{7})").matcher(tags);
    return isrc.find() ? isrc.group(1).toUpperCase(Locale.ROOT) : "";
  }

  static void identify(Context c, Library.Track t) {
    if (!t.lyricRecording.isEmpty() || t.clip()) return;
    Uri u = Uri.parse(t.uri);
    if (!"content".equals(u.getScheme()) && !"file".equals(u.getScheme())) return;
    try (InputStream in = c.getContentResolver().openInputStream(u)) {
      byte[] data = new byte[131072];
      int n = 0, k;
      while (n < data.length && (k = in.read(data, n, data.length - n)) > 0) n += k;
      t.lyricRecording = recording(data, n);
    } catch (Exception ignored) {
    }
  }
}
