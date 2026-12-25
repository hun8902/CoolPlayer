package com.coolplayer.android;

import java.util.*;

/** Adds listening history up by day, week, month and year. Weeks start on Monday. */
final class Stats {
  static final int DAY = 0, WEEK = 1, MONTH = 2, YEAR = 3, ALL = 4;

  /** One song on one day in one of eight three-hour parts. A day is year * 1000 + day of the year. */
  static final class Entry {
    final String song;
    final int day, slot, plays, complete, skips;
    final long ms;

    Entry(String song, int day, int slot, int plays, int complete, int skips, long ms) {
      this.song = song;
      this.day = day;
      this.slot = slot;
      this.plays = plays;
      this.complete = complete;
      this.skips = skips;
      this.ms = ms;
    }
  }

  static final class Tally {
    long ms;
    int plays, complete, skips;

    void add(Tally t) {
      ms += t.ms;
      plays += t.plays;
      complete += t.complete;
      skips += t.skips;
    }
  }

  static final class Sum {
    final Tally all = new Tally();
    /** Milliseconds; the week starts on Monday. */
    final long[] slots = new long[8], week = new long[7];
    final Map<String, Tally> songs = new HashMap<>();
  }

  static final class Span {
    final Calendar start;
    final int from, to;

    Span(Calendar start, int from, int to) {
      this.start = start;
      this.from = from;
      this.to = to;
    }
  }

  static int key(Calendar c) {
    return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR);
  }

  static Calendar date(int key) {
    Calendar c = Calendar.getInstance();
    c.clear();
    c.set(Calendar.YEAR, key / 1000);
    c.set(Calendar.DAY_OF_YEAR, key % 1000);
    c.getTimeInMillis(); // Works out the month now; setting a day of the month next would lose it.
    return c;
  }

  /** 0 for Monday to 6 for Sunday. */
  static int weekday(Calendar c) {
    return (c.get(Calendar.DAY_OF_WEEK) + 5) % 7;
  }

  static Calendar start(int unit, long now) {
    Calendar c = Calendar.getInstance();
    c.setTimeInMillis(now);
    c = date(key(c));
    if (unit == WEEK) c.add(Calendar.DATE, -weekday(c));
    if (unit == MONTH) c.set(Calendar.DAY_OF_MONTH, 1);
    if (unit == YEAR) c.set(Calendar.DAY_OF_YEAR, 1);
    return c;
  }

  /** The period {@code back} steps before the one that contains now. */
  static Span span(int unit, long now, int back) {
    if (unit == ALL) return new Span(start(DAY, now), 0, Integer.MAX_VALUE);
    Calendar from = start(unit, now);
    int field = unit == DAY ? Calendar.DATE : unit == WEEK ? Calendar.DATE : unit == MONTH ? Calendar.MONTH : Calendar.YEAR;
    int size = unit == WEEK ? 7 : 1;
    from.add(field, -back * size);
    Calendar end = (Calendar) from.clone();
    end.add(field, size);
    end.add(Calendar.DATE, -1);
    return new Span(from, key(from), key(end));
  }

  static Sum sum(List<Entry> all, int from, int to, int lastSlot) {
    Sum s = new Sum();
    Map<Integer, Integer> days = new HashMap<>();
    for (Entry e : all) {
      if (e.day < from || e.day > to || e.day == to && e.slot > lastSlot) continue;
      Tally t = s.songs.computeIfAbsent(e.song, k -> new Tally());
      for (Tally each : new Tally[] {t, s.all}) {
        each.ms += e.ms;
        each.plays += e.plays;
        each.complete += e.complete;
        each.skips += e.skips;
      }
      s.slots[Math.max(0, Math.min(7, e.slot))] += e.ms;
      s.week[days.computeIfAbsent(e.day, d -> weekday(date(d)))] += e.ms;
    }
    return s;
  }

  static Sum sum(List<Entry> all, Span span) {
    return sum(all, span.from, span.to, 7);
  }

  /**
   * The period before, cut at the same point when the chosen one is still running: half a week is
   * compared with half a week.
   */
  static Sum before(List<Entry> all, int unit, long now, int back) {
    Span previous = span(unit, now, back + 1);
    if (back > 0) return sum(all, previous);
    Calendar today = start(DAY, now), clock = Calendar.getInstance();
    clock.setTimeInMillis(now);
    int gone = Math.round((today.getTimeInMillis() - span(unit, now, 0).start.getTimeInMillis()) / 86400000f);
    Calendar same = (Calendar) previous.start.clone();
    same.add(Calendar.DATE, gone);
    int until = Math.min(previous.to, key(same));
    return sum(all, previous.from, until, until < key(same) ? 7 : clock.get(Calendar.HOUR_OF_DAY) / 3);
  }

  /** Names with the time they were heard, longest first. */
  static List<Map.Entry<String, Tally>> rank(Map<String, Tally> of) {
    List<Map.Entry<String, Tally>> out = new ArrayList<>(of.entrySet());
    out.removeIf(e -> e.getValue().ms <= 0 && e.getValue().plays <= 0);
    out.sort(Comparator.comparingLong((Map.Entry<String, Tally> e) -> -e.getValue().ms)
        .thenComparing(Map.Entry::getKey));
    return out;
  }

  static Map<String, Tally> group(Sum s, java.util.function.Function<String, String> name) {
    Map<String, Tally> out = new HashMap<>();
    for (Map.Entry<String, Tally> e : s.songs.entrySet()) {
      String key = name.apply(e.getKey());
      if (key != null && !key.isEmpty()) out.computeIfAbsent(key, k -> new Tally()).add(e.getValue());
    }
    return out;
  }
}
