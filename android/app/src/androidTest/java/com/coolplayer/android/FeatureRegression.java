package com.coolplayer.android;

import android.content.*;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.*;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

/** Opening files, notification buttons, similar songs, word lyrics, readings, pictures and ringtones. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class FeatureRegression extends ScreenTest {
  private final List<Uri> made = new ArrayList<>();
  private final Set<String> before = new HashSet<>();

  private void words() {
    List<Lyrics.Line> l = Lyrics.parse("[00:10.00] <00:10.00> 너를 <00:10.50> 만나 <00:11.20>\n[00:12.00]보통 줄\n[00:20.00][00:30.00]되풀이");
    check(l.size() == 4 && l.get(0).text.equals("너를 만나"), "times hidden: " + l.get(0).text);
    check(Lyrics.sung(l.get(0), 9999) == 0 && l.get(0).text.substring(0, Lyrics.sung(l.get(0), 10100)).trim().equals("너를")
        && Lyrics.sung(l.get(0), 11300) == l.get(0).text.length(), "word by word");
    check(Lyrics.nextWord(l.get(0), 10100) == 10500 && Lyrics.nextWord(l.get(1), 0) == -1, "next word");
    check(l.get(1).wordTimes == null && l.get(2).text.equals("되풀이") && l.get(3).time == 30000, "ordinary lines as before");
    List<Lyrics.Line> square = Lyrics.parse("[00:01.00]Hello [00:01.50]big [00:02.00]world");
    check(square.size() == 1 && square.get(0).text.equals("Hello big world") && square.get(0).wordTimes.length == 2, "square word times " + square.size());
    check(LyricData.body("[00:01.00]<00:01.00>너를 <00:02.00>만나").equals(LyricData.body("[00:01.00]너를 만나")), "same words, same lyrics");
    check(LyricData.inspect("[00:01.00]<00:01.00>가 <00:02.00>나\n[00:03.00]다", 9000).type.equals(LyricData.SYNC), "valid");
    String yaml = "version: '1.0'\nmetadata:\n  title: x\nlines:\n- text: 'It''s me'\n  start_ms: 1000\n  end_ms: 2000\n  words:\n"
        + "  - text: 'It''s '\n    start_ms: 1000\n  - text: \"me\"\n    start_ms: 1500\n- text: 끝\n  start_ms: 3000\n  words: []\n";
    String lrc = Lyrics.fromLyricsfile(yaml);
    check(lrc.equals("[00:01.00]<00:01.00>It's <00:01.50>me\n[00:03.00]끝\n"), "lyricsfile " + lrc);
    check(Lyrics.fromLyricsfile("lines:\n- text: a\n  start_ms: 5\n").isEmpty(), "no words, no change");
  }

  private void readings() {
    check(LyricTranslate.kana("きみのこえ").equals("키미노코에"), LyricTranslate.kana("きみのこえ"));
    check(LyricTranslate.kana("きゃっと").equals("캿토"), LyricTranslate.kana("きゃっと"));
    check(LyricTranslate.kana("しゃしん").equals("샤신"), LyricTranslate.kana("しゃしん"));
    check(LyricTranslate.kana("ファン").equals("판"), LyricTranslate.kana("ファン"));
    check(LyricTranslate.kana("サクラ").equals("사쿠라") && LyricTranslate.kana("君の声").equals("君노声"), "kanji stays");
    check(LyricTranslate.familiar("오늘 tonight", "ko") && !LyricTranslate.familiar("tonight", "ko") && LyricTranslate.familiar("12 ♪", "ko"), "familiar");
    if (Build.VERSION.SDK_INT >= 29) {
      SharedPreferences p = LyricTranslate.prefs(a);
      boolean old = p.getBoolean(LyricTranslate.SOUND, false);
      p.edit().putBoolean(LyricTranslate.SOUND, true).commit();
      check(LyricTranslate.sound(a, "Привет").equalsIgnoreCase("privet") && LyricTranslate.sound(a, "hello").isEmpty(), "reading " + LyricTranslate.sound(a, "Привет"));
      p.edit().putBoolean(LyricTranslate.SOUND, old).commit();
    }
  }

  private void opened() throws Exception {
    File source = new File(a.getFilesDir(), "experience/amazing-grace.mp3");
    ContentValues v = new ContentValues();
    v.put(MediaStore.MediaColumns.DISPLAY_NAME, "받은 노래 " + System.nanoTime() + ".mp3");
    v.put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg");
    Uri uri = a.getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
    made.add(uri);
    try (OutputStream out = a.getContentResolver().openOutputStream(uri)) { Files.copy(source.toPath(), out); }
    int[] count = {0};
    runOnMainSync(() -> {
      count[0] = a.library.tracks.size();
      a.onNewIntent(new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/mpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    });
    await(() -> a.now && a.current() != null && !before.contains(a.current().id), "opened and playing");
    Track[] t = {null};
    runOnMainSync(() -> {
      PlayQueue.player().setVolume(0);
      t[0] = a.current();
      check(a.library.tracks.size() == count[0] + 1, "one song more");
    });
    check(t[0].uri.startsWith("file:") && new File(Uri.parse(t[0].uri).getPath()).isFile(), "kept, since the permission ends");
    runOnMainSync(() -> a.onNewIntent(new Intent(Intent.ACTION_SEND).setType("audio/mpeg").putExtra(Intent.EXTRA_STREAM, uri)));
    SystemClock.sleep(1500);
    runOnMainSync(() -> check(a.library.tracks.size() == count[0] + 1, "the same file twice is one song"));
    check(Incoming.files(new Intent(Intent.ACTION_VIEW, Uri.parse("file:///data/data/com.coolplayer.android/files/library.json"))).isEmpty(), "no paths from outside");
    runOnMainSync(() -> {
      a.now = false;
      LibraryUndo.remove(a, Collections.singletonList(t[0]));
    });
    Incoming.drop(a, t[0]);
    check(!new File(Uri.parse(t[0].uri).getPath()).exists(), "copy removed");
  }

  private void buttons() throws Exception {
    boolean[] liked = {false};
    MediaController[] c = {null};
    runOnMainSync(() -> {
      a.play(a.library.tracks, 0);
      PlayQueue.player().setVolume(0);
    });
    await(() -> a.current() != null && a.player.getMediaItemCount() > 0, "queue");
    runOnMainSync(() -> {
      liked[0] = a.current().favorite;
      c[0] = a.player;
      check(c[0].getMediaButtonPreferences().size() == 2, "two more buttons");
      check(c[0].isSessionCommandAvailable(SessionKeys.FAVORITE), "allowed");
      c[0].sendCustomCommand(SessionKeys.FAVORITE, Bundle.EMPTY);
    });
    await(() -> a.current().favorite != liked[0], "heart from outside");
    await(() -> c[0].getMediaButtonPreferences().get(0).icon == (liked[0] ? CommandButton.ICON_HEART_UNFILLED : CommandButton.ICON_HEART_FILLED), "heart drawn");
    runOnMainSync(() -> {
      c[0].sendCustomCommand(SessionKeys.FAVORITE, Bundle.EMPTY);
      c[0].sendCustomCommand(SessionKeys.SHUFFLE, Bundle.EMPTY);
    });
    await(() -> a.current().favorite == liked[0] && PlayQueue.player().getShuffleModeEnabled(), "back, and shuffled");
    SharedPreferences p = a.getSharedPreferences("settings", 0);
    int old = p.getInt(SessionKeys.PREF, 0);
    p.edit().putInt(SessionKeys.PREF, 1).commit();
    runOnMainSync(() -> {
      PlayQueue.player().setShuffleModeEnabled(false);
      PlayQueue.player().pause();
      PlayQueue.player().seekTo(15_000);
      PlaybackService.active().keys();
      c[0].sendCustomCommand(SessionKeys.BACK, Bundle.EMPTY);
    });
    await(() -> Math.abs(PlayQueue.player().getCurrentPosition() - 5000) < 300, "ten seconds back");
    p.edit().putInt(SessionKeys.PREF, old).commit();
    runOnMainSync(() -> PlaybackService.active().keys());
  }

  private void endless() {
    SharedPreferences p = a.getSharedPreferences("settings", 0);
    Track one = a.library.tracks.get(0);
    runOnMainSync(() -> {
      a.play(Collections.singletonList(one), 0);
      PlayQueue.player().pause();
    });
    SystemClock.sleep(700);
    runOnMainSync(() -> check(PlayQueue.player().getMediaItemCount() == 1, "off by default"));
    p.edit().putBoolean(EndlessQueue.PREF, true).commit();
    runOnMainSync(() -> {
      a.play(Collections.singletonList(one), 0);
      PlayQueue.player().pause();
    });
    await(() -> PlayQueue.player().getMediaItemCount() > 1, "more songs follow");
    runOnMainSync(() -> {
      ExoPlayer x = PlayQueue.player();
      check(x.getCurrentMediaItem().mediaId.equals(one.id) && x.hasNextMediaItem(), "the current song goes on");
      Set<String> ids = new HashSet<>();
      for (int i = 0; i < x.getMediaItemCount(); i++) check(ids.add(x.getMediaItemAt(i).mediaId), "no song twice");
      x.setRepeatMode(Player.REPEAT_MODE_ALL);
      a.play(Collections.singletonList(one), 0);
      x.pause();
    });
    SystemClock.sleep(700);
    runOnMainSync(() -> {
      check(PlayQueue.player().getMediaItemCount() == 1, "repeat wins");
      PlayQueue.player().setRepeatMode(Player.REPEAT_MODE_OFF);
    });
    p.edit().remove(EndlessQueue.PREF).commit();
  }

  private void pictures() {
    Track t = a.library.tracks.get(0);
    Bitmap card = ShareCards.card(Arrays.asList("아주 긴 첫 줄이 여기에 있고 다음 줄로 넘어갑니다", "둘째 줄"), t.title, t.artist, null);
    check(card.getWidth() == 1080 && card.getHeight() == 1350, "lyric card");
    Bitmap year = ShareCards.recap(a, "2026년", "123시간 45분", "50곡을 900번 들었습니다", Arrays.asList(
        Arrays.asList("많이 들은 곡", "1  가", "2  나"), Arrays.asList("많이 들은 가수", "1  다")), a.library.tracks);
    check(year.getHeight() == 1920, "recap");
    runOnMainSync(() -> {
      String old = t.lyrics;
      t.lyrics = "[00:01.00]하나\n[00:02.00]둘\n[00:03.00]셋";
      ShareCards.lyrics(a, t);
      check(seen("시작할 줄") != null, "lyric picture sheet");
      closeSheets();
      SongTools.show(a.studio, t);
      check(seen("벨소리로 설정") != null && seen("곡 정보 편집") != null && seen("Mac에서 분석한 결과") == null, "song tools");
      closeSheets();
      SongTools.edit(a.studio, t);
      check(seen("원본 파일에도 저장") != null, "details sheet");
      closeSheets();
      t.lyrics = old;
    });
  }

  private void ringtone() throws Exception {
    if (Build.VERSION.SDK_INT < 29) return;
    Track t = a.library.find("cool-player-experience-morning-blue");
    File cut = File.createTempFile("audio-", ".m4a", a.getNoBackupFilesDir());
    try {
      AudioExport.export(a, Uri.parse(t.uri), 10_000, 14_000, AudioExport.Mode.AAC, cut, new java.util.concurrent.atomic.AtomicBoolean(), x -> {});
      Uri uri = Ringtone.store(a, cut, "벨소리 시험", 0);
      made.add(uri);
      try (android.database.Cursor q = a.getContentResolver().query(uri, new String[] {MediaStore.Audio.Media.IS_RINGTONE,
          MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.SIZE}, null, null, null)) {
        check(q.moveToFirst() && q.getInt(0) == 1 && q.getString(1).startsWith("Ringtones") && q.getLong(2) > 10_000, "a real ringtone");
      }
    } finally {
      cut.delete();
    }
    runOnMainSync(() -> {
      Ringtone.show(a, t);
      check(seen("전화 벨소리") != null && seen("이 부분 들어 보기") != null, "ringtone sheet");
      closeSheets();
    });
  }

  /** Codes from a Mac, genre names, waiting times and the sound of a video. */
  private void links() throws Exception {
    byte[] certificate = new byte[900];
    String token = new String(new char[43]).replace('\0', 'A');
    String code = MacPair.code("192.168.0.9", 5000, token, certificate, true);
    android.net.Uri link = android.net.Uri.parse(code);
    check(MacPair.link(link) && link.getQueryParameter("u").equals("192.168.0.9:5000/" + token)
        && link.getQueryParameter("f").length() == 43 && link.getQueryParameter("s").equals("1"), "code from a Mac");
    check(!MacPair.link(android.net.Uri.parse("https://pair?u=1")) && !MacPair.link(null), "other codes are left alone");
    for (String bad : new String[] {
        "coolplayer://pair?u=8.8.8.8:5000/" + token + "&f=" + token,
        "coolplayer://pair?u=evil.example/" + token + "&f=" + token,
        "coolplayer://pair?u=192.168.0.9:5000/short&f=" + token,
        "coolplayer://pair?u=192.168.0.9:5000/" + token,
        "coolplayer://pair?u=192.168.0.9:5000/" + token + "&f=short"}) {
      boolean refused = false;
      try { MacPair.fetch(android.net.Uri.parse(bad)); } catch (Exception e) { refused = true; }
      check(refused, "refused " + bad);
    }
    android.content.SharedPreferences mac = MacPair.prefs(a);
    mac.edit().putString("pair", "{}").putBoolean("sync", false).putLong("at", System.currentTimeMillis() - 7_200_000).commit();
    check(MacPair.saved(a).isEmpty() && !mac.contains("pair"), "a Mac that stopped sharing is forgotten");
    runOnMainSync(() -> MacPair.show(a.studio));
    runOnMainSync(() -> check(seen("QR 코드 찍기") != null && seen("연결 파일 열기") != null, "ways to connect"));
    check(SoundTags.name(134).equals("현악기") && SoundTags.name(210).equals("스크래치") && SoundTags.name(211).equals("팝")
        && SoundTags.name(259).equals("전통 음악") && SoundTags.name(230).equals("재즈") && SoundTags.name(186).equals("바이올린"), "sound names line up");
    check(SoundTags.genreTag(211).equals("Pop") && SoundTags.genreTag(259).equals("Traditional") && SoundTags.genreTag(232).equals("Classical")
        && SoundTags.genreTag(258).equals("Ska"), "genre names line up");
    check(Waiting.remaining(a, 30_000).equals("1분 안에 끝납니다") && Waiting.remaining(a, 125_000).equals("약 3분 남음")
        && Waiting.remaining(a, 3_900_000).equals("약 1시간 5분 남음"), "time left");
    check(VideoLab.shift(a, 0).equals("그대로") && VideoLab.shift(a, 50).equals("0.05초 빠르게")
        && VideoLab.shift(a, -1500).equals("1.5초 늦게"), "video sound words");
    Track t = a.library.find("cool-player-experience-morning-blue");
    String genre = t.genre;
    int fields = t.editedFields;
    runOnMainSync(() -> {
      t.genre = "";
      closeSheets();
      SoundTags.accept(a.studio, new java.util.LinkedHashMap<>(java.util.Collections.singletonMap(t, "Pop")));
    });
    runOnMainSync(() -> press("저장"));
    check(t.genre.equals("Pop") && (t.editedFields & 128) != 0, "genre saved");
    await(() -> SheetDialog.top(a) == null && find(a.getWindow().getDecorView(), says("실행 취소")) != null, "undo bar");
    runOnMainSync(() -> find(a.getWindow().getDecorView(), says("실행 취소")).performClick());
    check(t.genre.isEmpty() && t.editedFields == fields, "genre undone");
    t.genre = genre;
    int id = new SoundTags(a, Melody.decode(a, android.net.Uri.parse(t.uri), 60_000, 10, new java.util.concurrent.atomic.AtomicBoolean()),
        new java.util.concurrent.atomic.AtomicBoolean()).genre();
    check(id == -1 || id >= 211 && id <= 259, "genre from sound " + id);
    Track video = t.copy();
    a.studio.put("delay." + t.id, "");
    runOnMainSync(() -> { closeSheets(); new VideoLab(a).timing(video); });
    runOnMainSync(() -> press("0.05초 빠르게"));
    runOnMainSync(() -> press("0.05초 빠르게"));
    check(a.studio.get("delay." + t.id).equals("100"), "sound moved twice");
    runOnMainSync(() -> press("원래 위치로"));
    check(a.studio.get("delay." + t.id).isEmpty(), "sound back in place");
  }

  @Override void body() throws Exception {
    runOnMainSync(() -> { for (Track t : a.library.tracks) before.add(t.id); });
    links();
    words();
    readings();
    buttons();
    endless();
    pictures();
    ringtone();
    opened();
  }

  @Override void clean() {
    if (a == null) return;
    a.getSharedPreferences("settings", 0).edit().remove(EndlessQueue.PREF).commit();
    for (Uri uri : made) a.getContentResolver().delete(uri, null, null);
    runOnMainSync(() -> {
      closeSheets();
      if (!before.isEmpty()) a.library.tracks.removeIf(t -> !before.contains(t.id));
      a.library.reindex();
      a.library.save();
      if (PlayQueue.player() != null) {
        PlayQueue.player().pause();
        PlayQueue.player().setShuffleModeEnabled(false);
      }
    });
    SystemClock.sleep(500);
  }
}
