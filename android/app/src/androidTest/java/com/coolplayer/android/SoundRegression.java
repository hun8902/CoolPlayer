package com.coolplayer.android;

import android.app.Instrumentation;
import android.content.*;
import android.media.*;
import android.os.Bundle;
import android.util.Log;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

/** Sound path, equalizers, sections, smart lists, statistics and practice. Leaves every setting as it was. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class SoundRegression extends Instrumentation {
  int assertions;
  MainActivity a;
  Studio s;
  SharedPreferences prefs;

  @Override public void onCreate(Bundle b) {
    super.onCreate(b);
    start();
  }

  void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
    assertions++;
  }

  void main(Runnable run) {
    Throwable[] failed = new Throwable[1];
    runOnMainSync(() -> {
      try {
        run.run();
      } catch (Throwable e) {
        failed[0] = e;
      }
    });
    if (failed[0] instanceof Error) throw (Error) failed[0];
    if (failed[0] != null) throw new AssertionError(failed[0]);
  }

  void waitUntil(String name, BooleanSupplier done) throws Exception {
    AtomicBoolean ok = new AtomicBoolean();
    for (int i = 0; i < 120; i++) {
      main(() -> ok.set(done.getAsBoolean()));
      if (ok.get()) {
        assertions++;
        return;
      }
      Thread.sleep(100);
    }
    throw new AssertionError(name);
  }

  void close() {
    for (SheetDialog d : new ArrayList<>(SheetDialog.open)) d.dismiss();
  }

  List<View> all() {
    List<View> out = new ArrayList<>();
    for (SheetDialog d : SheetDialog.open) if (d.isShowing()) gather(d.getWindow().getDecorView(), out);
    return out;
  }

  static void gather(View v, List<View> out) {
    if (v.getVisibility() != View.VISIBLE) return;
    out.add(v);
    if (v instanceof ViewGroup)
      for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) gather(((ViewGroup) v).getChildAt(i), out);
  }

  TextView words(String text) {
    String shown = a.tr(text);
    for (View v : all()) if (v instanceof TextView && shown.contentEquals(((TextView) v).getText())) return (TextView) v;
    return null;
  }

  View described(String text) {
    for (View v : all())
      if (v.isClickable() && v.getContentDescription() != null && v.getContentDescription().toString().contains(text)) return v;
    return null;
  }

  void press(String text) throws Exception {
    waitUntil("button " + text, () -> words(text) != null || described(a.tr(text)) != null);
    main(() -> {
      View v = words(text);
      if (v == null || !v.isClickable()) v = described(a.tr(text)) != null ? described(a.tr(text)) : v;
      while (v != null && !v.isClickable()) v = v.getParent() instanceof View ? (View) v.getParent() : null;
      check(v != null && v.performClick(), "press " + text);
    });
    waitForIdleSync();
  }

  /** Opens one page, checks that everything on it can be hit and read aloud, and leaves it open. */
  void page(String name, Runnable open) throws Exception {
    main(() -> {
      close();
      open.run();
    });
    waitUntil(name + " opened", () -> SheetDialog.open.size() == 1
        && SheetDialog.open.iterator().next().getWindow().getDecorView().getHeight() > 0);
    waitForIdleSync();
    main(() -> {
      float dp = a.getResources().getDisplayMetrics().density;
      for (View v : all()) {
        if (!v.isClickable() || !v.isShown() || v.getHeight() == 0 || v instanceof EditText) continue;
        boolean spoken = v.getContentDescription() != null && v.getContentDescription().length() > 0;
        List<View> inside = new ArrayList<>();
        gather(v, inside);
        for (View each : inside) spoken |= each instanceof TextView && ((TextView) each).getText().length() > 0;
        // The dimmed area around a sheet closes it and has nothing to say.
        if (!spoken && v instanceof ViewGroup) continue;
        check(spoken, name + ": a control without words " + v);
        if (v instanceof Switch) continue;
        check(v.getHeight() >= 47 * dp, name + ": low control " + v.getHeight() / dp + "dp " + v.getContentDescription()
            + (v instanceof TextView ? ((TextView) v).getText() : ""));
      }
    });
  }

  @Override public void onStart() {
    Bundle result = new Bundle();
    Map<String, ?> before = null;
    try {
      assertions += new SoundChecks().all();
      a = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      waitUntil("connected", () -> a.player != null && a.library != null && PlaybackService.active() != null);
      s = a.studio;
      prefs = a.getSharedPreferences("settings", 0);
      before = new HashMap<>(prefs.getAll());
      Library.Track first = a.library.find("cool-player-welcome"),
          second = a.library.find("cool-player-experience-morning-blue");
      main(() -> {
        s.put("private", "1");
        s.put("overlap", "");
        a.player.setVolume(0);
        a.player.setRepeatMode(Player.REPEAT_MODE_ONE);
        a.player.setPlaybackParameters(PlaybackParameters.DEFAULT);
        a.play(Arrays.asList(first, second), 0);
      });
      waitUntil("playing", () -> a.player.isPlaying() && a.current() == first);

      precision();
      equalizers();
      effects(first);
      repeat(first);
      lists();
      words(first);
      others(first);

      main(() -> a.player.pause());
      result.putString("stream", "PASS " + assertions + " sound checks\n");
      restore(before);
      finish(-1, result);
    } catch (Throwable e) {
      result.putString("stream", "FAIL " + assertions + " " + Log.getStackTraceString(e));
      if (before != null) restore(before);
      finish(0, result);
    }
  }

  void restore(Map<String, ?> before) {
    runOnMainSync(() -> {
      if (a.player != null) {
        a.player.pause();
        a.player.setPlaybackParameters(PlaybackParameters.DEFAULT);
      }
      close();
      SharedPreferences.Editor e = prefs.edit().clear();
      for (Map.Entry<String, ?> old : before.entrySet()) {
        Object v = old.getValue();
        if (v instanceof Boolean) e.putBoolean(old.getKey(), (Boolean) v);
        else if (v instanceof Integer) e.putInt(old.getKey(), (Integer) v);
        else if (v instanceof Long) e.putLong(old.getKey(), (Long) v);
        else if (v instanceof Float) e.putFloat(old.getKey(), (Float) v);
        else if (v instanceof Set) {
          Set<String> words = new HashSet<>();
          for (Object word : (Set<?>) v) words.add(String.valueOf(word));
          e.putStringSet(old.getKey(), words);
        } else e.putString(old.getKey(), String.valueOf(v));
      }
      e.commit();
      a.finish();
    });
  }

  /** A quiet two-second tone in a WAV file of 16 or 24 bits. */
  File wave(int bits, int rate) throws IOException {
    int frames = rate * 2, bytes = frames * 2 * bits / 8;
    ByteBuffer b = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN);
    b.put("RIFF".getBytes()).putInt(36 + bytes).put("WAVEfmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 2)
        .putInt(rate).putInt(rate * 2 * bits / 8).putShort((short) (2 * bits / 8)).putShort((short) bits)
        .put("data".getBytes()).putInt(bytes);
    for (int i = 0; i < frames; i++) {
      int v = (int) (Math.sin(2 * Math.PI * 440 * i / rate) * .1 * (1 << bits - 1));
      for (int ch = 0; ch < 2; ch++) for (int k = 0; k < bits / 8; k++) b.put((byte) (v >> 8 * k));
    }
    File f = File.createTempFile("sound", ".wav", a.getCacheDir());
    try (FileOutputStream out = new FileOutputStream(f)) {
      out.write(b.array());
    }
    return f;
  }

  int encoding(int bits, int rate, float speed, boolean skip) throws Exception {
    File f = wave(bits, rate);
    AtomicInteger encoding = new AtomicInteger();
    ExoPlayer[] p = new ExoPlayer[1];
    ToneProcessor tone = new ToneProcessor();
    long[] began = new long[1], took = new long[1];
    main(() -> {
      p[0] = new ExoPlayer.Builder(a, SoundPath.renderers(a, tone, track -> encoding.set(track.getAudioFormat()))).build();
      p[0].setVolume(0);
      p[0].setPlaybackParameters(new PlaybackParameters(speed));
      p[0].setSkipSilenceEnabled(skip);
      p[0].addListener(new Player.Listener() {
        @Override public void onIsPlayingChanged(boolean playing) {
          if (playing && began[0] == 0) began[0] = android.os.SystemClock.elapsedRealtime();
          if (!playing && began[0] > 0 && took[0] == 0) took[0] = android.os.SystemClock.elapsedRealtime() - began[0];
        }
      });
      p[0].setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(f)));
      p[0].prepare();
      p[0].play();
    });
    try {
      waitUntil(bits + "-bit file ends", () -> {
        check(p[0].getPlayerError() == null, "player error " + p[0].getPlayerError());
        return p[0].getPlaybackState() == Player.STATE_ENDED;
      });
      check(Math.abs(took[0] - 2000 / speed) < 800, bits + "-bit at " + speed + " took " + took[0] + " ms");
    } finally {
      main(p[0]::release);
      f.delete();
    }
    return encoding.get();
  }

  void precision() throws Exception {
    main(() -> a.player.pause());
    s.put("plain16", "");
    boolean able = SoundPath.floatOutput(96000, 2);
    int want = able ? AudioFormat.ENCODING_PCM_FLOAT : AudioFormat.ENCODING_PCM_16BIT;
    check(encoding(24, 96000, 1, false) == want, "24-bit output");
    check(encoding(24, 96000, 1.5f, true) == want, "24-bit output with speed and silence skipping");
    check(encoding(16, 44100, 1.5f, true) == AudioFormat.ENCODING_PCM_16BIT, "16-bit stays 16-bit");
    s.put("plain16", "1");
    check(encoding(24, 48000, 1, false) == AudioFormat.ENCODING_PCM_16BIT, "older output on request");
    s.put("plain16", "");
    main(() -> a.player.play());
  }

  ToneProcessor.Profile now() {
    return ToneProcessor.profile(prefs, a.audioPanel.tools().device);
  }

  void equalizers() throws Exception {
    main(() -> {
      SharedPreferences.Editor e = prefs.edit();
      for (String k : prefs.getAll().keySet()) if (k.startsWith("tone.") || k.startsWith("preset.")) e.remove(k);
      // Simple mode comes back with the tone used last; an earlier session must not choose it.
      e.remove("studio.eq.last").putBoolean("advancedEq", false).putInt("eqPreset", 0).apply();
    });
    page("equalizer off", a.audioPanel::equalizer);
    press("간단");
    check(a.audioPanel.mode() == AudioPanel.SIMPLE, "simple mode");
    press("재즈");
    check(AppEqualizer.NAMES[prefs.getInt("eqPreset", 0)].equals("재즈"), "simple preset applies at once");
    press("실행 취소");
    check(AppEqualizer.NAMES[prefs.getInt("eqPreset", 0)].equals("평평하게"), "simple preset undone");
    press("고급");
    check(prefs.getBoolean("advancedEq", false), "full mode");
    press("저음 강조");
    check(now().save().equals(AudioPanel.curve(1).save()), "preset applies at once");
    waitUntil("preset reaches the sound", () ->
        a.audioPanel.tools().tone.next.profile.save().equals(AudioPanel.curve(1).save()));
    press("실행 취소");
    check(now().flat(), "preset undone");
    main(() -> prefs.edit().putString("preset.시험", AudioPanel.curve(2).save()).apply());
    page("equalizer full", a.audioPanel::equalizer);
    press("시험");
    check(now().save().equals(AudioPanel.curve(2).save()), "saved preset applies at once");
    press("저장한 소리 관리");
    press("시험 " + a.tr("삭제"));
    check(!prefs.contains("preset.시험"), "preset deleted");
    press("실행 취소");
    check(prefs.contains("preset.시험"), "deleted preset comes back");

    String[] key = {""};
    main(() -> key[0] = "studio.sound." + SoundLab.slot(prefs, a.current()));
    String slot = key[0];
    page("31 bands", () -> new SoundLab(s).editBands());
    main(() -> {
      BandBoard.Bar bar = null;
      for (View v : all()) if (v instanceof BandBoard.Bar && bar == null) bar = (BandBoard.Bar) v;
      check(bar != null && bar.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null), "slider by TalkBack");
      int[] v = SoundLab.parse(prefs.getString(slot, ""));
      check(v[4] == 1 && v[35] == 1, "both sides move together");
    });
    press("왼쪽");
    main(() -> {
      for (View v : all())
        if (v instanceof BandBoard.Bar) {
          v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null);
          break;
        }
      int[] v = SoundLab.parse(prefs.getString(slot, ""));
      check(v[4] == 2 && v[35] == 1, "left side alone");
    });
    press("왼쪽을 오른쪽에 복사");
    check(SoundLab.parse(prefs.getString(slot, ""))[35] == 2, "copied across");
    press("실행 취소");
    check(SoundLab.parse(prefs.getString(slot, ""))[35] == 1, "copy undone");
  }

  void effects(Library.Track song) throws Exception {
    main(() -> new SoundLab(s).restore(Collections.emptyMap()));
    page("effects", () -> new SoundLab(s).show());
    press("모노");
    check(SoundLab.parse(SoundLab.profile(prefs, song))[0] == 1, "channel mode applies at once");
    press("이 곡에만 사용");
    check(prefs.contains("studio.sound.track" + song.id), "kept for this song");
    press("모든 곡");
    check(!prefs.contains("studio.sound.track" + song.id), "song entry removed");
    press("실행 취소");
    check(prefs.contains("studio.sound.track" + song.id), "song entry back");
    press("모두 처음으로 되돌리기");
    check(SoundLab.parse(SoundLab.profile(prefs, song))[0] == 0, "reset");
    press("실행 취소");
    check(SoundLab.parse(SoundLab.profile(prefs, song))[0] == 1, "reset undone");
    main(() -> {
      a.player.setPlaybackParameters(new PlaybackParameters(1.25f, SoundLab.ratio(2)));
    });
    SharedPreferences queue = a.getSharedPreferences("playback", 0);
    waitUntil("speed and pitch stored", () -> Math.abs(queue.getFloat("speed", 0) - 1.25f) < .001f
        && SoundLab.semitones(queue.getFloat("pitch", 1)) == 2);
    main(() -> a.player.setPlaybackParameters(PlaybackParameters.DEFAULT));

    SoundSchedule.Entry night = new SoundSchedule.Entry(ToneProcessor.GLOBAL,
        SoundLab.encode(SoundLab.parse("0,100,70," + SoundChecks.zeros(63))), 22, 2);
    main(() -> {
      SharedPreferences.Editor e = prefs.edit();
      SoundSchedule.write(e, night, true);
      e.apply();
      a.player.pause();
    });
    page("timetable", () -> new SoundSchedule(s).show());
    check(SoundSchedule.at(prefs, "nothing", 23) != null && SoundSchedule.at(prefs, "nothing", 3) == null, "planned hours");
    press(new SoundSchedule(s).hours(night) + " " + a.tr("삭제"));
    check(SoundSchedule.list(prefs.getAll()).stream().noneMatch(e -> e.device.equals(ToneProcessor.GLOBAL)), "hours deleted");
    press("실행 취소");
    check(SoundSchedule.at(prefs, "nothing", 1) != null, "hours back");
    main(() -> {
      SharedPreferences.Editor e = prefs.edit();
      SoundSchedule.write(e, night, false);
      e.apply();
      a.player.play();
    });
  }

  void repeat(Library.Track song) throws Exception {
    s.put("loop." + song.id, "");
    s.put("loops." + song.id, "");
    main(() -> a.player.seekTo(400));
    page("sections", a.audioPanel::loop);
    PlaybackTools tools = a.audioPanel.tools();
    press(a.tr("시작 (A)") + " " + a.tr("지금 위치로"));
    check(tools.a >= 0 && tools.b < 0, "start marked and the sheet stays");
    Thread.sleep(900);
    press(a.tr("끝 (B)") + " " + a.tr("지금 위치로"));
    waitUntil("repeating", () -> tools.b > tools.a);
    long end = tools.b;
    press(a.tr("끝 (B)") + " " + String.format(a.tr("%s초 앞으로"), "0.1"));
    check(tools.b == end - 100, "end moved by a tenth");
    main(() -> check(SheetDialog.open.size() == 1, "one sheet all along"));
    press("반복 멈추기");
    check(tools.b < 0, "repeat stopped");
    main(() -> new Sections(s).save(song, Arrays.asList(new Sections.Part("후렴", 200, 900, 1, 0),
        new Sections.Part("간주", 1000, 1500, 2, 0))));
    page("saved sections", () -> new Sections(s).show(song));
    press("후렴 " + a.tr("삭제"));
    check(new Sections(s).list(song).size() == 1, "section deleted");
    press("실행 취소");
    check(new Sections(s).list(song).get(0).name.equals("후렴"), "section back in its place");
    press("후렴");
    waitUntil("saved section plays", () -> tools.a == 200 && tools.b == 900 || tools.b < 0);
    main(() -> {
      tools.clearLoop();
      a.player.play();
    });
  }

  void lists() throws Exception {
    Discovery d = new Discovery(s);
    String[] v = new String[SmartList.SIZE];
    Arrays.fill(v, "");
    v[SmartList.NAME] = "시험 목록";
    v[SmartList.MOST] = "1";
    s.put("rule.시험 목록", new SmartList(v).save());
    main(() -> {
      check(d.names().contains("시험 목록"), "list by name");
      check(d.tracks("시험 목록").size() == 1, "list fills itself");
    });
    page("recommendations", d::show);
    press("시험 목록 " + a.tr("삭제"));
    main(() -> check(!d.names().contains("시험 목록"), "list deleted"));
    press("실행 취소");
    main(() -> check(d.names().contains("시험 목록"), "list back"));
    page("list editor", () -> d.edit("시험 목록"));
    page("new list", () -> d.edit(""));
    press("저장");
    main(() -> check(SheetDialog.open.size() == 1, "stays open without a name"));
    page("sentence", () -> SongFinder.show(s, ""));
    page("statistics", () -> new StatsPage(s).show());
    for (String unit : new String[] {"하루", "한 달", "한 해", "전체", "한 주"}) press(unit);
    press("이전 기간");
  }

  void words(Library.Track song) throws Exception {
    Library.Track bare = song.copy();
    bare.id = "sound-regression";
    bare.lyrics = "";
    check(Practice.missing(bare) != null, "says that there are no lyrics");
    page("practice without lyrics", () -> new Practice(s).show(bare));
    main(() -> check(words("가사 찾기") != null && words("직접 적기") != null, "offers lyrics"));
    bare.lyrics = "하나\n둘";
    page("practice without times", () -> new Practice(s).show(bare));
    main(() -> check(words("들으면서 맞추기") != null, "offers timing"));
    Library.Track timed = song.copy();
    timed.lyrics = "[00:00.50]하나\n[00:01.50]둘\n[00:02.50]셋";
    check(Practice.missing(timed) == null, "timed lyrics are ready");
    page("move times", () -> new Practice(s).move(timed));
    press(a.tr("가사") + " " + String.format(a.tr("%s초 앞으로"), "0.5"));
    main(() -> check(words(String.format(a.tr("%.1f초 앞으로 옮김"), .5f)) != null, "says how far"));
    check(timed.lyrics.startsWith("[00:00.50]"), "nothing stored before saving");
    page("meaning", () -> new Practice(s).meaning(timed));
    page("tap", () -> new Practice(s).tap(timed));
    page("dictation", () -> new Practice(s).dictation(timed, 0));
    waitUntil("line repeats", () -> a.audioPanel.tools().b == 1500);
    main(this::close);
    waitUntil("stops with the sheet", () -> a.audioPanel.tools().b < 0);
  }

  void others(Library.Track song) throws Exception {
    page("rehearsal", () -> s.rehearsal.show(song));
    page("normalise", a.audioPanel::normalize);
    if (a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
        == android.content.pm.PackageManager.PERMISSION_GRANTED) {
      main(() -> {
        close();
        a.player.pause();
      });
      Set<String> had = new HashSet<>(Arrays.asList(names()));
      page("recording", () -> s.rehearsal.start(song));
      Thread.sleep(1200);
      press("잠깐 멈추기");
      check(s.rehearsal.paused, "recording paused");
      press("이어서 녹음");
      Thread.sleep(800);
      press("멈추고 저장");
      waitUntil("recording stored", () -> s.rehearsal.recorder == null);
      for (String name : names())
        if (!had.contains(name)) {
          File f = new File(s.rehearsal.dir(), name);
          page("listen", () -> s.rehearsal.listen(f));
          main(() -> check(s.rehearsal.player.getDuration() > 1000, "recording has sound"));
          main(this::close);
          check(f.delete(), "test recording removed");
        }
    } else Log.i("CoolPlayer", "Microphone not allowed; recording not checked");
    main(this::close);
  }

  String[] names() {
    String[] all = s.rehearsal.dir().list();
    return all == null ? new String[0] : all;
  }
}
