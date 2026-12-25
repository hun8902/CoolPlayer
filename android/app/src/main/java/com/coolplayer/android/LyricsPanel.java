package com.coolplayer.android;

import android.animation.*;
import android.graphics.*;
import android.os.Build;
import android.text.*;
import android.text.style.*;
import android.view.*;
import android.widget.*;
import java.util.*;

final class LyricsPanel {
  private final MainActivity host;
  private final ScrollView lyricScroll;
  final LinearLayout lyricContent;
  private int activeLine = -1;
  private long lyricTouchUntil;
  private ArrayList<Lyrics.Line> lines = new ArrayList<>();
  private final ArrayList<TextView> lyricViews = new ArrayList<>();
  private ObjectAnimator glide;
  /** Once the finger has been away for a while, the song takes the lines back. */
  private final Runnable settle = () -> focus(true);

  LyricsPanel(MainActivity host, LinearLayout pane) {
    this.host = host;
    pane.setTag("no-player-dismiss");
    pane.setPadding(host.dp(8), 0, host.dp(8), 0);
    lyricScroll =
        new ScrollView(host) {
          @Override
          public boolean dispatchTouchEvent(MotionEvent event) {
            lyricTouchUntil = System.currentTimeMillis() + 4000;
            if (glide != null) glide.cancel();
            // Under a finger every line is there to be read.
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) focus(true);
            host.handler.removeCallbacks(settle);
            host.handler.postDelayed(settle, 4100);
            return super.dispatchTouchEvent(event);
          }
        };
    lyricScroll.setVerticalScrollBarEnabled(false);
    lyricScroll.setFillViewport(true);
    // Lines come out of the dark at the top and sink back into it at the bottom.
    lyricScroll.setVerticalFadingEdgeEnabled(true);
    lyricScroll.setFadingEdgeLength(host.dp(56));
    // On a low screen the fade must not take the lines themselves.
    lyricScroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
        lyricScroll.setFadingEdgeLength(Math.min(host.dp(56), (b - t) / 8)));
    lyricContent = host.column();
    lyricContent.setPadding(0, host.dp(44), 0, host.dp(140));
    lyricScroll.addView(lyricContent);
    pane.addView(lyricScroll, new LinearLayout.LayoutParams(-1, 0, 1));
  }

  void loadLyrics(Library.Track t) {

    lyricTouchUntil = 0;
    host.handler.removeCallbacks(settle);
    if (glide != null) glide.cancel();
    lyricScroll.scrollTo(0, 0);
    lyricContent.removeAllViews();
    lyricViews.clear();
    lines = Lyrics.parse(t == null ? "" : t.lyrics);
    activeLine = -1;

    lyricContent.setGravity(Gravity.TOP);
    lyricContent.setPadding(host.dp(8), host.dp(44), host.dp(8), host.dp(140));
    if (t == null || t.lyrics.trim().isEmpty()) {

      lyricContent.setGravity(Gravity.CENTER);
      TextView empty = host.text(host.tr("저장된 가사가 없습니다"), 18, host.muted);
      empty.setGravity(Gravity.CENTER);
      lyricContent.addView(empty);
      host.space(lyricContent, 20);
      if (t != null) {
        TextView fetch = host.button("가사 찾기", () -> host.findLyrics(t));
        fetch.setTag("guide-fetch-lyrics");
        PlayerGlyph glyph = new PlayerGlyph("search", host.accent, host.dp(18));
        glyph.setBounds(0, 0, host.dp(18), host.dp(18));
        fetch.setCompoundDrawablesRelative(glyph, null, null, null);
        fetch.setCompoundDrawablePadding(host.dp(8));
        LinearLayout.LayoutParams placement = new LinearLayout.LayoutParams(-2, -2);
        placement.gravity = Gravity.CENTER_HORIZONTAL;
        lyricContent.addView(fetch, placement);
        host.space(lyricContent, 8);
        lyricContent.addView(host.pages.link("edit", "직접 입력", () -> host.editLyrics(t)));
        inside(t);
      }
      return;
    }
    if (lines.isEmpty()) {
      TextView note = host.text("이 가사는 재생에 맞춰 움직이지 않습니다.", 13, host.muted);
      note.setGravity(Gravity.CENTER);
      lyricContent.addView(note);
      lyricContent.addView(host.pages.link("search", "싱크 가사 찾기", () -> host.findLyrics(t)));
      host.space(lyricContent, 12);
      TextView plain = host.text(t.lyrics,
          host.lyricFontSize(), host.ink);
      plain.setLineSpacing(host.dp(8), 1.1f);
      lyricContent.addView(plain);

      return;
    }

    lines = Lyrics.parse(t.lyrics, true);
    // The lines bring their own margin: a softened line needs room around it.
    lyricContent.setPadding(0, host.dp(44), 0, host.dp(140));
    boolean times = LyricFiles.settings(host).getBoolean("lyricTimes", false);
    Map<String, String> meanings = LyricTranslate.saved(host, t.lyrics);
    List<String> foreign = new ArrayList<>();
    for (Lyrics.Line line : lines) {
      String own = line.text.split("\n", 2)[0];
      // A line that already carries its own translation needs no second one.
      String under = own.length() < line.text.length() ? "" : String.join("\n", Arrays.asList(
          LyricTranslate.sound(host, own), meanings.getOrDefault(own, ""))).trim();
      if (own.length() == line.text.length()) foreign.add(own);
      TextView v =
          host.text(
              (times ? Library.time(line.time) + "   " : "")
                  + (line.text.trim().isEmpty() ? "♪" : line.text) + (under.isEmpty() ? "" : "\n" + under),
              host.lyricFontSize(),
              host.ink);
      v.setTypeface(null, Typeface.BOLD);
      if (!under.isEmpty()) {
        SpannableString words = new SpannableString(v.getText());
        words.setSpan(new RelativeSizeSpan(.68f), words.length() - under.length(), words.length(), 0);
        v.setText(words, TextView.BufferType.SPANNABLE);
      }
      if (line.wordTimes != null) v.setText(v.getText(), TextView.BufferType.SPANNABLE);
      v.setAlpha(.6f);
      v.setPadding(host.dp(8), host.dp(12), host.dp(8), host.dp(12));
      v.setOnClickListener(
          view -> {
            if (host.player != null)
              host.player.seekTo(
                  Math.max(
                      0,
                      line.time
                          + host.getSharedPreferences("settings", 0).getLong("offset:" + t.id, 0)));
          });
      lyricViews.add(v);
      lyricContent.addView(v);
    }
    prefix = times;
    LyricTranslate.want(host, t, foreign);
  }

  private static final Set<String> looked = Collections.synchronizedSet(new HashSet<>());

  /** Words stored with the song appear by themselves; nothing is asked of the internet. */
  private void inside(Library.Track t) {
    if (LyricData.protectedSong(t) || !looked.add(t.id + t.fileStamp + t.lyricRejected.length())) return;
    host.io.execute(() -> {
      String found = LyricsAuto.local(host, t.copy());
      if (found == null) return;
      host.organizer.ui(() -> {
        if (!t.lyrics.trim().isEmpty() || host.library.find(t.id) != t) return;
        t.lyrics = found;
        t.invalidate();
        host.library.save(t);
        if (host.current() == t) host.loadLyrics(t);
      });
    });
  }

  private boolean prefix;
  private ForegroundColorSpan rest;
  private final Runnable word = this::nextWord;

  private void nextWord() {
    Library.Track t = host.current();
    if (host.player != null && t != null && host.lyricsPanel == this && host.visibleScreen) highlight(t, host.player.getCurrentPosition());
  }

  /** Lights the words of the line one after another. */
  private void words(int index, long at) {
    if (index < 0 || index >= lines.size() || lines.get(index).wordTimes == null) return;
    Lyrics.Line line = lines.get(index);
    TextView v = lyricViews.get(index);
    if (!(v.getText() instanceof Spannable)) return;
    Spannable text = (Spannable) v.getText();
    int before = prefix ? Library.time(line.time).length() + 3 : 0;
    int from = Math.min(text.length(), before + Lyrics.sung(line, at)), to = Math.min(text.length(), before + line.text.split("\n", 2)[0].length());
    if (rest != null) text.removeSpan(rest);
    if (from < to) text.setSpan(rest = new ForegroundColorSpan((host.ink & 0xffffff) | 0x66000000), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    host.handler.removeCallbacks(word);
    long next = Lyrics.nextWord(line, at);
    if (next > 0 && host.player != null && host.player.isPlaying())
      host.handler.postDelayed(word, Math.max(16, (long) ((next - at) / host.player.getPlaybackParameters().speed)));
  }

  void highlight(Library.Track t, long pos) {
    if (lines.isEmpty()) return;
    long at = pos - host.getSharedPreferences("settings", 0).getLong("offset:" + t.id, 0);
    int current = Lyrics.active(lines, at);
    if (current != activeLine && rest != null && activeLine >= 0 && activeLine < lyricViews.size()
        && lyricViews.get(activeLine).getText() instanceof Spannable) ((Spannable) lyricViews.get(activeLine).getText()).removeSpan(rest);
    words(current, at);
    if (current != activeLine) {
      boolean first = activeLine == -1 && lyricViews.size() > 0 && lyricViews.get(0).getTag() == null;
      activeLine = current;
      focus(!first);
      if (current >= 0 && follows() && System.currentTimeMillis() > lyricTouchUntil) {
        TextView line = lyricViews.get(current);
        lyricScroll.post(() -> glide(Math.max(0, line.getTop() - lyricScroll.getHeight() / 3), !first));
      }
    }
  }

  private boolean follows() { return host.getSharedPreferences("settings", 0).getBoolean("follow", true); }

  /** The line being sung is clear; the others step back the further away they are, until a finger asks for them. */
  private void focus(boolean animate) {
    boolean reading = activeLine < 0 || !follows() || System.currentTimeMillis() <= lyricTouchUntil;
    animate &= ValueAnimator.areAnimatorsEnabled();
    for (int i = 0; i < lyricViews.size(); i++) {
      TextView line = lyricViews.get(i);
      int away = Math.abs(i - activeLine);
      float alpha = i == activeLine ? 1 : reading ? .6f : Math.max(.3f, .56f - .08f * (away - 1));
      // The lines next to this one stay sharp, for those who sing along.
      int soft = reading || away < 2 ? 0 : Math.min(3, away - 1);
      boolean near = away < 9;
      line.animate().cancel();
      if (animate && near && line.getAlpha() != alpha) line.animate().alpha(alpha).setDuration(320).start();
      else line.setAlpha(alpha);
      if (!Integer.valueOf(soft).equals(line.getTag())) {
        line.setTag(soft);
        if (Build.VERSION.SDK_INT >= 31)
          line.setRenderEffect(soft == 0 ? null
              : RenderEffect.createBlurEffect(host.dp(1) * soft * .85f, host.dp(1) * soft * .85f, Shader.TileMode.DECAL));
      }
    }
  }

  private void glide(int to, boolean animate) {
    if (glide != null) glide.cancel();
    if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
      lyricScroll.scrollTo(0, to);
      return;
    }
    glide = ObjectAnimator.ofInt(lyricScroll, "scrollY", lyricScroll.getScrollY(), to);
    glide.setDuration(640);
    glide.setInterpolator(new android.view.animation.PathInterpolator(.22f, .9f, .16f, 1f));
    glide.start();
  }
}
