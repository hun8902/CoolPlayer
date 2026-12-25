package com.coolplayer.android;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor.AudioFormat;
import java.nio.*;
import java.util.*;

/** Sound, list and statistics arithmetic. Needs no screen or player, so it also runs on a desktop JVM. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class SoundChecks {
  int count;

  public static void main(String[] args) throws Exception {
    System.out.println("PASS " + new SoundChecks().all() + " sound checks");
  }

  int all() throws Exception {
    transparency();
    precision();
    dither();
    equalizer();
    bass();
    silence();
    effects();
    crossfade();
    schedule();
    smartLists();
    statistics();
    timing();
    sections();
    verdicts();
    return count;
  }

  void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
    count++;
  }

  static ToneProcessor tone(int rate, int channels, int encoding, boolean floatOutput) throws Exception {
    ToneProcessor t = new ToneProcessor();
    t.floatOutput = floatOutput;
    t.configure(new AudioFormat(rate, channels, encoding));
    t.flush();
    return t;
  }

  static ByteBuffer buffer(int bytes) {
    return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
  }

  static double[] sine(double hz, int rate, int frames, double level) {
    double[] v = new double[frames];
    for (int i = 0; i < frames; i++) v[i] = level * Math.sin(2 * Math.PI * hz * i / rate);
    return v;
  }

  static ByteBuffer floats(double[] mono) {
    ByteBuffer b = buffer(mono.length * 8);
    for (double v : mono) b.putFloat((float) v).putFloat((float) v);
    b.flip();
    return b;
  }

  static double rms(double[] v, int from) {
    double e = 0;
    for (int i = from; i < v.length; i++) e += v[i] * v[i];
    return Math.sqrt(e / (v.length - from));
  }

  static double[] left(ByteBuffer out) {
    double[] v = new double[out.remaining() / 8];
    for (int i = 0; i < v.length; i++) {
      v[i] = out.getFloat();
      out.getFloat();
    }
    return v;
  }

  void transparency() throws Exception {
    Random r = new Random(5);
    ByteBuffer in = buffer(4 * 5000);
    for (int i = 0; i < 10000; i++) in.putShort((short) r.nextInt());
    in.flip();
    ToneProcessor plain = tone(44100, 2, C.ENCODING_PCM_16BIT, true);
    plain.queueInput(in.duplicate().order(ByteOrder.nativeOrder()));
    check(plain.getOutput().equals(in), "16-bit untouched");
    plain.meter = new SoundLab.Meter();
    plain.spectrum = true;
    plain.queueInput(in.duplicate().order(ByteOrder.nativeOrder()));
    check(plain.getOutput().equals(in), "16-bit untouched while measured");
    // The same music decoded to float and played on a device without float output.
    ByteBuffer wide = buffer(40000);
    for (int i = 0; i < 10000; i++) wide.putFloat(in.getShort(i * 2) / 32768f);
    wide.flip();
    ToneProcessor back = tone(44100, 2, C.ENCODING_PCM_FLOAT, false);
    back.queueInput(wide.duplicate().order(ByteOrder.nativeOrder()));
    check(back.getOutput().equals(in), "float to 16-bit keeps exact values");
    ToneProcessor same = tone(44100, 2, C.ENCODING_PCM_FLOAT, true);
    same.queueInput(wide.duplicate().order(ByteOrder.nativeOrder()));
    check(same.getOutput().equals(wide), "float untouched");
    // As the sink hands it over: halves of floats counted as twice the channels.
    ToneProcessor packed = new ToneProcessor();
    packed.packed = true;
    AudioFormat out = packed.configure(new AudioFormat(44100, 4, C.ENCODING_PCM_16BIT));
    check(out.channelCount == 2 && out.encoding == C.ENCODING_PCM_FLOAT, "halves rejoined");
    packed.flush();
    packed.queueInput(wide.duplicate().order(ByteOrder.nativeOrder()));
    check(packed.getOutput().equals(wide), "halves untouched");
  }

  /** Bits that survive: signal over error, for a 24-bit tone changed by exactly 6 dB and compared in double. */
  void precision() throws Exception {
    int frames = 48000;
    byte[] raw = new byte[frames * 3];
    double[] exact = new double[frames];
    for (int i = 0; i < frames; i++) {
      int v = (int) Math.round(.3 * 8388607 * Math.sin(2 * Math.PI * 997 * i / 96000.));
      exact[i] = v / 8388608.;
      raw[i * 3] = (byte) v;
      raw[i * 3 + 1] = (byte) (v >> 8);
      raw[i * 3 + 2] = (byte) (v >> 16);
    }
    ByteBuffer wide = buffer(frames * 4);
    SoundPath.widen(ByteBuffer.wrap(raw), C.ENCODING_PCM_24BIT, frames, wide);
    wide.flip();
    for (int i = 0; i < frames; i++)
      if (wide.getFloat(i * 4) != (float) exact[i] || wide.getFloat(i * 4) != exact[i])
        throw new AssertionError("24-bit to float at " + i);
    count++;
    ToneProcessor t = tone(96000, 1, C.ENCODING_PCM_FLOAT, true);
    t.next = new ToneProcessor.Settings(new ToneProcessor.Profile(), -6);
    t.queueInput(wide);
    ByteBuffer out = t.getOutput();
    double error = 0, signal = 0, factor = Math.pow(10, -6 / 20.);
    for (int i = 0; i < frames; i++) {
      double want = exact[i] * factor, d = out.getFloat() - want;
      error += d * d;
      signal += want * want;
    }
    double bits = (10 * Math.log10(signal / Math.max(1e-300, error)) - 1.76) / 6.02;
    check(bits > 20, "precision " + bits);
    int[][] ints = {{C.ENCODING_PCM_32BIT, 0x12345600}, {C.ENCODING_PCM_32BIT_BIG_ENDIAN, 0x00563412}};
    for (int[] c : ints) {
      ByteBuffer one = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(c[1]);
      one.flip();
      ByteBuffer f = buffer(4);
      SoundPath.widen(one, c[0], 1, f);
      check(f.getFloat(0) == 0x12345600 / 2147483648f, "32-bit order");
    }
    ByteBuffer f = buffer(4);
    SoundPath.widen(ByteBuffer.wrap(new byte[] {(byte) 0x80, 0, 1}), C.ENCODING_PCM_24BIT_BIG_ENDIAN, 1, f);
    check(f.getFloat(0) == -8388607 / 8388608f, "24-bit big endian");
  }

  /** A tone below one 16-bit step disappears when rounded, and survives when dithered. */
  void dither() throws Exception {
    int frames = 96000;
    double[] v = sine(1000, 48000, frames, .4 / 32768);
    ToneProcessor t = tone(48000, 2, C.ENCODING_PCM_FLOAT, false);
    t.queueInput(floats(v));
    ByteBuffer out = t.getOutput();
    double found = 0, worst = 0;
    for (int i = 0; i < frames; i++) {
      double x = out.getShort();
      out.getShort();
      found += x * Math.sin(2 * Math.PI * 1000 * i / 48000);
      worst = Math.max(worst, Math.abs(x));
    }
    check(Math.abs(found * 2 / frames - .4) < .03, "quiet tone " + found * 2 / frames);
    check(worst <= 2, "dither size " + worst);
    ToneProcessor silent = tone(48000, 2, C.ENCODING_PCM_FLOAT, false);
    silent.queueInput(floats(new double[1000]));
    ByteBuffer zero = silent.getOutput();
    boolean quiet = true;
    while (zero.hasRemaining()) quiet &= zero.getShort() == 0;
    check(quiet, "silence stays silent");
  }

  static double response(ToneProcessor.Settings s, String config, double hz) throws Exception {
    ToneProcessor t = tone(48000, 2, C.ENCODING_PCM_FLOAT, true);
    t.next = s;
    t.config = config;
    double[] in = sine(hz, 48000, 48000, .05);
    t.queueInput(floats(in));
    return 20 * Math.log10(rms(left(t.getOutput()), 24000) / rms(in, 24000));
  }

  void equalizer() throws Exception {
    for (int k = 0; k < 10; k++)
      for (int gain : new int[] {-12, -5, 6, 12}) {
        ToneProcessor.Profile p = new ToneProcessor.Profile();
        p.db[k] = gain;
        double got = response(new ToneProcessor.Settings(p, 0), "", ToneProcessor.HZ[k]);
        check(Math.abs(got - gain) < .1, ToneProcessor.HZ[k] + " Hz " + gain + " got " + got);
      }
    for (int k = 4; k < 31; k += 3) {
      int[] v = SoundLab.parse("");
      v[4 + k] = 7;
      double got = response(new ToneProcessor.Settings(new ToneProcessor.Profile(), 0),
          SoundLab.encode(v), SoundLab.HZ[k]);
      check(Math.abs(got - 7) < .15, "fine band " + SoundLab.HZ[k] + " got " + got);
    }
    ToneProcessor.Profile p = new ToneProcessor.Profile();
    p.db = SoundLab.TEN[1].clone();
    p.preamp = -5;
    p.balance = 40;
    ToneProcessor.Profile again = new ToneProcessor.Profile(p.save());
    check(again.save().equals(p.save()) && Arrays.equals(again.db, p.db), "preset round trip");
    check(new ToneProcessor.Profile("rubbish").flat(), "damaged preset is flat");
    int[] low = SoundLab.spread(SoundLab.TEN[1]);
    check(low[0] == 5 && low[2] == 5 && low[17] == 0 && low[30] == 0, "curve spread low");
    check(SoundLab.spread(SoundLab.TEN[3])[30] == 5, "curve spread high");
    // Moving a slider in the middle of a song must not click.
    ToneProcessor live = tone(48000, 2, C.ENCODING_PCM_FLOAT, true);
    int[] v = SoundLab.parse("");
    v[4 + 17] = v[35 + 17] = 6;
    live.config = SoundLab.encode(v);
    double[] all = sine(1000, 48000, 9600, .2);
    live.queueInput(floats(Arrays.copyOfRange(all, 0, 4800)));
    double[] first = left(live.getOutput());
    v[4 + 17] = v[35 + 17] = 7;
    live.config = SoundLab.encode(v);
    live.queueInput(floats(Arrays.copyOfRange(all, 4800, 9600)));
    double[] second = left(live.getOutput());
    double jump = Math.abs(second[0] - first[4799]), step = 0;
    for (int i = 4000; i < 4799; i++) step = Math.max(step, Math.abs(first[i + 1] - first[i]));
    check(jump < step * 1.3, "no click " + jump + " against " + step);
  }

  void bass() throws Exception {
    ToneProcessor.Settings s = new ToneProcessor.Settings(new ToneProcessor.Profile(), 0, 8);
    double low = response(s, "", 30), high = response(s, "", 4000);
    check(Math.abs(low - high - 8) < .6, "bass lift " + (low - high));
    check(Math.abs(high + 4) < .1, "headroom " + high);
  }

  static QuietTrim trim(int encoding) throws Exception {
    QuietTrim q = new QuietTrim();
    q.setEnabled(true);
    q.configure(new AudioFormat(48000, 2, encoding));
    q.flush();
    return q;
  }

  void silence() throws Exception {
    double[] v = sine(500, 48000, 48000 * 4, .3);
    for (int i = 48000; i < 48000 * 3; i++) v[i] = 0;
    for (int encoding : new int[] {C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT}) {
      QuietTrim q = trim(encoding);
      long out = 0;
      int bytes = encoding == C.ENCODING_PCM_FLOAT ? 8 : 4;
      for (int at = 0; at < v.length; at += 1000) {
        ByteBuffer b = buffer(bytes * 1000);
        for (int i = at; i < at + 1000; i++)
          if (bytes == 8) b.putFloat((float) v[i]).putFloat((float) v[i]);
          else b.putShort((short) (v[i] * 32767)).putShort((short) (v[i] * 32767));
        b.flip();
        q.queueInput(b);
        check(!b.hasRemaining(), "input taken");
        out += q.getOutput().remaining() / bytes;
      }
      q.queueEndOfStream();
      out += q.getOutput().remaining() / bytes;
      check(q.isEnded() && out + q.skipped() == v.length, "every frame accounted for");
      check(q.skipped() > 48000 * 1.4 && q.skipped() < 48000 * 1.65, "two seconds shortened " + q.skipped());
    }
    QuietTrim brief = trim(C.ENCODING_PCM_FLOAT);
    double[] gap = sine(500, 48000, 9600, .3);
    for (int i = 3000; i < 6000; i++) gap[i] = 0;
    ByteBuffer in = floats(gap);
    brief.queueInput(in.duplicate().order(ByteOrder.nativeOrder()));
    ByteBuffer out = brief.getOutput();
    check(brief.skipped() == 0 && in.limit() - out.remaining() < 8 * 200, "short pause kept");
  }

  /** Speed, pitch and silence skipping behind the tone processor, all in float. */
  void effects() throws Exception {
    ToneProcessor tone = new ToneProcessor();
    tone.packed = true;
    SoundPath.Chain chain = new SoundPath.Chain(tone);
    chain.applySkipSilenceEnabled(true);
    chain.applyPlaybackParameters(new androidx.media3.common.PlaybackParameters(1.5f, SoundLab.ratio(12)));
    androidx.media3.common.audio.AudioProcessingPipeline line =
        new androidx.media3.common.audio.AudioProcessingPipeline(
            com.google.common.collect.ImmutableList.copyOf(chain.getAudioProcessors()));
    AudioFormat out = line.configure(new AudioFormat(48000, 4, C.ENCODING_PCM_16BIT));
    line.flush();
    check(out.encoding == C.ENCODING_PCM_FLOAT && out.channelCount == 2, "float all the way");
    ByteBuffer in = floats(sine(440, 48000, 96000, .3));
    java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
    boolean told = false;
    while (!line.isEnded()) {
      line.queueInput(in);
      if (!in.hasRemaining() && !told) {
        line.queueEndOfStream();
        told = true;
      }
      ByteBuffer b = line.getOutput();
      byte[] part = new byte[b.remaining()];
      b.get(part);
      all.write(part);
    }
    double[] v = left(ByteBuffer.wrap(all.toByteArray()).order(ByteOrder.nativeOrder()));
    check(Math.abs(v.length - 64000) < 1500, "speed 1.5 gives " + v.length);
    int turns = 0;
    for (int i = 10001; i < 58000; i++) if (v[i - 1] < 0 && v[i] >= 0) turns++;
    check(Math.abs(turns - 880) < 12, "an octave up gives " + turns);
    check(SoundLab.semitones(SoundLab.ratio(-7)) == -7, "semitones");
    check(SoundLab.pace(Float.NaN, 9).speed == 1 && SoundLab.pace(1.25f, 1).speed == 1.25f, "stored pace");
  }

  void crossfade() {
    check(Overlap.seconds("1") == 1 && Overlap.seconds("12") == 12, "crossfade range");
    check(Overlap.seconds("13") == 0 && Overlap.seconds("0") == 0 && Overlap.seconds("") == 0, "crossfade off");
    for (float f = 0; f <= 1; f += .1f) {
      float a = Overlap.level(f, false), b = Overlap.level(f, true);
      check(Math.abs(a * a + b * b - 1) < 1e-5, "equal power");
    }
  }

  void schedule() {
    String night = SoundLab.encode(SoundLab.parse("0,100,70," + zeros(63))), other = SoundLab.encode(SoundLab.parse(""));
    Map<String, Object> all = new HashMap<>();
    for (int h : new int[] {22, 23, 0, 1}) all.put("studio.route.8:AA:BB.x." + h, night);
    for (int h = 0; h < 24; h++) all.put("studio.route.default." + h, other);
    all.put("studio.route.label.8:AA.5", "name");
    List<SoundSchedule.Entry> list = SoundSchedule.list(all);
    check(list.size() == 2, "entries " + list.size());
    check(list.get(0).device.equals("8:AA:BB.x") && list.get(0).from == 22 && list.get(0).to == 2, "past midnight");
    check(list.get(1).length() == 24, "whole day");
  }

  static Library.Track song(String id, String title, String artist, String genre, int stars, int seconds) {
    Library.Track t = new Library.Track();
    t.id = id;
    t.uri = "file:///" + id;
    t.title = title;
    t.artist = artist;
    t.album = "앨범";
    t.genre = genre;
    t.rating = stars;
    t.duration = seconds * 1000L;
    return t;
  }

  static String ids(List<Library.Track> songs) {
    StringBuilder b = new StringBuilder();
    for (Library.Track t : songs) b.append(t.id);
    return b.toString();
  }

  static SmartList rule(int field, String value, int second, String other) {
    String[] v = new String[SmartList.SIZE];
    Arrays.fill(v, "");
    v[field] = value;
    v[second] = other;
    return new SmartList(v);
  }

  void smartLists() {
    long day = 86400000L, now = 1000 * day;
    List<Library.Track> all = new ArrayList<>(Arrays.asList(
        song("a", "다", "아이유", "발라드", 5, 200), song("b", "가", "Nell", "Rock", 3, 100),
        song("c", "나", "IU", "발라드,가요", 0, 400), song("d", "라", "Nell", "rock", 4, 300)));
    Listening.Report r = new Listening.Report();
    r.get("a").last = now - 2 * day;
    r.get("a").plays = 9;
    r.get("a").bpm = 80;
    r.get("b").last = now - 20 * day;
    r.get("b").plays = 1;
    r.get("b").bpm = 130;
    r.get("d").bpm = 100;
    check(ids(new SmartList().select(all, r, now)).equals("bcad"), "title order");
    check(ids(rule(SmartList.ARTIST, "아이유, iu", 0, "").select(all, r, now)).equals("ca"), "several artists");
    check(ids(rule(SmartList.GENRE, "ROCK", 0, "").select(all, r, now)).equals("bd"), "genre ignores case");
    check(ids(rule(SmartList.STARS, "4", 0, "").select(all, r, now)).equals("ad"), "stars");
    check(ids(rule(SmartList.BPM_MIN, "90", SmartList.BPM_MAX, "120").select(all, r, now)).equals("d"), "tempo");
    check(ids(rule(SmartList.BPM_MAX, "120", 0, "").select(all, r, now)).equals("ad"), "unknown tempo left out");
    check(ids(rule(SmartList.SHORTEST, "150", SmartList.LONGEST, "300").select(all, r, now)).equals("ad"), "length");
    check(ids(rule(SmartList.REST_DAYS, "7", 0, "").select(all, r, now)).equals("bcd"), "recently heard left out");
    check(ids(rule(SmartList.SORT, "1", SmartList.MOST, "2").select(all, r, now)).equals("dc"), "newest two");
    check(ids(rule(SmartList.SORT, "2", SmartList.MOST, "1").select(all, r, now)).equals("a"), "most played");
    check(ids(rule(SmartList.SORT, "3", 0, "").select(all, r, now)).equals("cdba"), "longest unheard");
    check(ids(rule(SmartList.SORT, "4", 0, "").select(all, r, now)).equals("adbc"), "best rated");
    SmartList mixed = rule(SmartList.SORT, "5", 0, "");
    check(ids(mixed.select(all, r, now)).equals(ids(mixed.select(all, r, now + 1000))), "same shuffle all day");
    all.get(1).favorite = true;
    all.get(0).missing = true;
    check(ids(rule(SmartList.HEARTS, "1", 0, "").select(all, r, now)).equals("b"), "favourites");
    check(ids(new SmartList().select(all, r, now)).equals("bcd"), "missing file left out");
    SmartList old = SmartList.parse("[\"이름\",\"nell\",\"\",\"\",\"\",\"4\",\"\",\"\",\"\",\"\"]");
    check(old != null && ids(old.select(all, r, now)).equals("d"), "list from an older version");
    check(SmartList.parse(old.save()).save().equals(old.save()), "rule round trip");
    check(SmartList.parse("{broken") == null, "damaged rule");
  }

  static int day(int year, int month, int date) {
    Calendar c = Calendar.getInstance();
    c.clear();
    c.set(year, month - 1, date);
    return Stats.key(c);
  }

  static long at(int year, int month, int date, int hour) {
    Calendar c = Calendar.getInstance();
    c.clear();
    c.set(year, month - 1, date, hour, 30);
    return c.getTimeInMillis();
  }

  void statistics() {
    long now = at(2026, 1, 1, 13); // A Thursday.
    Stats.Span week = Stats.span(Stats.WEEK, now, 0);
    check(week.from == day(2025, 12, 29) && week.to == day(2026, 1, 4), "week over new year");
    check(Stats.span(Stats.WEEK, now, 1).to == day(2025, 12, 28), "week before");
    check(Stats.span(Stats.MONTH, now, 1).from == day(2025, 12, 1)
        && Stats.span(Stats.MONTH, now, 1).to == day(2025, 12, 31), "month before");
    check(Stats.span(Stats.YEAR, now, 2).from == 2024001 && Stats.span(Stats.YEAR, now, 2).to == 2024366, "leap year");
    check(Stats.span(Stats.DAY, now, 1).from == day(2025, 12, 31), "yesterday");
    long minute = 60000;
    List<Stats.Entry> all = Arrays.asList(
        new Stats.Entry("a", day(2025, 12, 29), 7, 2, 1, 0, 10 * minute),
        new Stats.Entry("a", day(2026, 1, 1), 4, 1, 1, 0, 5 * minute),
        new Stats.Entry("b", day(2026, 1, 1), 4, 1, 0, 1, 20 * minute),
        new Stats.Entry("b", day(2025, 12, 22), 0, 3, 0, 0, 7 * minute),
        new Stats.Entry("b", day(2025, 12, 25), 7, 3, 0, 0, 9 * minute),
        new Stats.Entry("b", day(2025, 12, 28), 0, 3, 0, 0, 50 * minute));
    Stats.Sum s = Stats.sum(all, week);
    check(s.all.ms == 35 * minute && s.all.plays == 4 && s.all.complete == 2 && s.all.skips == 1, "week total");
    check(s.week[0] == 10 * minute && s.week[3] == 25 * minute, "weekdays");
    check(s.slots[4] == 25 * minute && s.slots[7] == 10 * minute, "hours");
    check(Stats.sum(all, Stats.span(Stats.MONTH, now, 0)).all.ms == 25 * minute, "month total");
    check(Stats.sum(all, Stats.span(Stats.ALL, now, 0)).all.ms == 101 * minute, "all time");
    // Thursday 13:30 against last week up to Thursday 15:00: the late evening and Sunday do not count.
    check(Stats.before(all, Stats.WEEK, now, 0).all.ms == 7 * minute, "fair comparison");
    check(Stats.before(all, Stats.WEEK, now, 1).all.ms == 0, "whole week before last");
    List<Map.Entry<String, Stats.Tally>> top = Stats.rank(s.songs);
    check(top.get(0).getKey().equals("b") && top.get(1).getValue().ms == 15 * minute, "order");
    Map<String, Stats.Tally> one = Stats.group(s, id -> "singer");
    check(one.size() == 1 && one.get("singer").ms == 35 * minute, "grouped by singer");
    long end = at(2026, 3, 31, 9);
    check(Stats.span(Stats.MONTH, end, 1).to == day(2026, 2, 28), "short month");
    check(Stats.span(Stats.MONTH, end, 0).from == day(2026, 3, 1) && Stats.span(Stats.YEAR, end, 0).from == 2026001,
        "start of month and year");
    check(Stats.span(Stats.WEEK, end, 0).from == day(2026, 3, 30), "week from a Tuesday");
  }

  static List<Lyrics.Line> lines(long... times) {
    List<Lyrics.Line> out = new ArrayList<>();
    for (long t : times) out.add(new Lyrics.Line(t, "줄" + t));
    return out;
  }

  static String times(List<Lyrics.Line> lines) {
    StringJoiner j = new StringJoiner(",");
    for (Lyrics.Line l : lines) j.add("" + l.time);
    return j.toString();
  }

  void timing() {
    List<Lyrics.Line> l = lines(300, 2000, 5000);
    check(Practice.shift(l, null, Practice.ALL, -500, 10000) == -300 && times(l).equals("0,1700,4700"), "stops at zero, keeps gaps");
    check(Practice.shift(l, l.get(1), Practice.ONWARD, 500, 10000) == 500 && times(l).equals("0,2200,5200"), "onward");
    Lyrics.Line last = l.get(2);
    check(Practice.shift(l, last, Practice.ONE, -100, 10000) == -100 && last.time == 5100, "one line");
    check(Practice.shift(l, last, Practice.ONE, 9000, 6000) == 900 && last.time == 6000, "stops at the end");
    check(Practice.shift(l, last, Practice.ONE, -5000, 6000) == -5000 && l.get(1) == last, "order follows time");
    List<Lyrics.Line> again = Lyrics.parse(Practice.format(lines(12340, 65432)));
    check(times(again).equals("12340,65432"), "stored to the millisecond");
    List<Lyrics.Line> two = Lyrics.parse("[00:01.00]하나\n둘째 줄\n[00:02.00]셋", true);
    Practice.shift(two, null, Practice.ALL, 100, 0);
    check(Practice.format(two).equals("[00:01.100]하나\n둘째 줄\n[00:02.100]셋\n"), "lines without a time stay");
  }

  void sections() {
    List<Sections.Part> old = Sections.parse("", "00:10.000|00:20.500|3|5");
    check(old.size() == 1 && old.get(0).b == 20500 && old.get(0).step == 5, "single section carried over");
    old.add(new Sections.Part("후렴 \"2\"", 60000, 90000, 0, 0));
    List<Sections.Part> back = Sections.parse(Sections.format(old), "ignored");
    check(back.size() == 2 && back.get(1).name.equals("후렴 \"2\"") && back.get(1).a == 60000, "sections round trip");
    check(Sections.parse("[]", "00:10.000|00:20.500|3|5").isEmpty(), "deleted stays deleted");
    check(Sections.parse("oops", "").isEmpty(), "damaged sections");
    check(Arrays.equals(Sections.move(1000, 2000, true, 5000, 9000), new long[] {1750, 2000}), "start before end");
    check(Arrays.equals(Sections.move(1000, 2000, false, 9000, 9000), new long[] {1000, 9000}), "end inside the song");
    check(Sections.clock(83450).equals("1:23.4"), "clock");
  }

  static Quality listen(double level, double right) {
    Quality q = new Quality();
    q.open(48000, 2);
    ByteBuffer b = ByteBuffer.allocate(48000 * 4 * 2).order(ByteOrder.LITTLE_ENDIAN);
    Random r = new Random(2);
    for (int i = 0; i < 96000; i++) {
      double v = Math.max(-1, Math.min(1, r.nextGaussian() * level));
      b.putShort((short) (v * 32767)).putShort((short) (v * right * 32767));
    }
    b.flip();
    q.samples(b);
    q.finish();
    return q;
  }

  void verdicts() {
    check(listen(0, 1).verdict(16, 44100).contains("거의 들어 있지"), "silent file");
    check(listen(.1, 0).verdict(16, 44100).contains("한쪽"), "one-sided file");
    check(listen(.8, 1).verdict(16, 44100).contains("찌그러져"), "overloaded file");
    check(listen(.1, -1).verdict(16, 44100).contains("스피커 하나"), "reversed side");
    check(listen(.08, .9).verdict(16, 44100).contains("그대로"), "good file");
    check(listen(.08, .9).verdict(24, 96000).contains("고음질"), "good detailed file");
    check(Mixdown.distance("a,b,c,cents\n0,1,1,10\n0,1,1,-1190\n0,1,1,\n")[1] == 10, "octaves do not count");
    check(Mixdown.verdict(new double[] {50, 10}).contains("아주 잘"), "in tune");
  }

  static String zeros(int n) {
    return String.join(",", Collections.nCopies(n, "0"));
  }
}
