package com.coolplayer.android;

import android.graphics.*;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.util.*;
import org.json.*;

final class StudioResult {
  final Studio s;
  final MainActivity a;
  final Track t;
  final JSONObject data;
  final long start;

  StudioResult(Studio studio, Track track, JSONObject root) {
    s = studio;
    a = s.a;
    t = track;
    data = root;
    start = Math.max(0, Math.min(t.duration, data.optLong("startMs", 0)));
  }

  static void open(Studio s, Track song, String raw) {
    if (song == null) {
      s.a.toast("먼저 분석한 곡을 재생하세요");
      return;
    }
    try {
      JSONObject root = new JSONObject(raw);
      if (!"coolplayer.studio.1".equals(root.getString("schema")))
        throw new JSONException("schema");
      StudioResult result = new StudioResult(s, song, root);
      String title = root.getString("title");
      long duration = root.getLong("durationMs");
      if (duration <= 0
          || Math.abs(duration - song.duration) > 2500
          || !Studio.compact(title).equals(Studio.compact(song.title)))
        s.confirm("다른 음원일 수 있습니다", title + "\n→ " + song.title + "\n" + s.a.tr("시간이 일치하는지 확인하세요"), result::show);
      else result.show();
    } catch (Exception e) {
      s.a.toast("Studio.json 형식을 확인하세요");
    }
  }

  void show() {
    s.menu(
        t.title + " · " + a.tr("Mac 분석 결과"),
        Studio.parts("받아 적은 가사 보기|영어 번역 보기|단어별 따라 부르기|노래 음역 보기|코드 진행 보기|하이라이트 듣기|하이라이트 저장"),
        Studio.parts("lyrics|language|heart|wave|music|play|bookmark"),
        i -> {
          if (i < 2) {
            ArrayList<Lyrics.Line> lines =
                Lyrics.parse(data.optString(i == 0 ? "lyrics" : "translation", ""));
            if (lines.isEmpty()) {
              a.toast("분석 결과에 이 항목이 없습니다");
              return;
            }
            for (Lyrics.Line l : lines) l.time += start;
            Practice p = new Practice(s);
            p.editor("가사 초안 편집", Practice.format(lines), v -> p.commit(t, v));
          }
          if (i == 2) karaoke();
          if (i == 3) spectrum();
          if (i == 4) {
            JSONArray chords = data.optJSONArray("chords");
            if (chords == null || chords.length() > 2000) return;
            String[] names = new String[chords.length()];
            for (int j = 0; j < names.length; j++) {
              JSONObject chord = chords.optJSONObject(j);
              if (chord == null) return;
              names[j] = Chapters.time(at(chord, "ms")) + "   " + chord.optString("name");
            }
            s.menu("코드 후보 · 원음과 대조하세요", names, n -> s.jump(t, at(chords.optJSONObject(n), "ms")));
          }
          if (i >= 5) {
            long pos = at(data, "highlightMs");
            if (i == 5) s.jump(t, pos);
            else {
              if (t.duration - pos < 250) {
                a.toast("구간이 너무 짧습니다");
                return;
              }
              Track clip = Chapters.parse(t, Chapters.time(pos) + " " + t.title).get(0);
              clip.duration = Math.min(15000, clip.duration);
              clip.endMs = clip.startMs + clip.duration;
              for (Track existing : a.library.tracks)
                if (existing.mediaKey().equals(clip.mediaKey())) {
                  clip = existing;
                  break;
                }
              if (a.library.find(clip.id) == null) a.library.append(clip);
              List<String> ids =
                  a.library.playlists.computeIfAbsent(Concert.highlights(a), k -> new ArrayList<>());
              if (!ids.contains(clip.id)) ids.add(clip.id);
              s.changed();
            }
          }
        });
  }

  long at(JSONObject value, String field) {
    return Math.min(t.duration, start + Math.min(86400000L, Math.max(0, value.optLong(field, 0))));
  }

  void spectrum() {
    JSONArray rows = data.optJSONArray("spectrum");
    if (rows == null || rows.length() == 0 || rows.length() > 1000) {
      a.toast("스펙트럼이 없습니다");
      return;
    }
    int w = rows.length();
    Bitmap map = Bitmap.createBitmap(w, 48, Bitmap.Config.ARGB_8888);
    for (int i = 0; i < w; i++) {
      JSONArray row = rows.optJSONArray(i);
      if (row == null) continue;
      for (int j = 0; j < 48; j++) {
        float v = Math.max(0, Math.min(255, row.optInt(j))) / 255f;
        map.setPixel(
            i, 47 - j, Color.HSVToColor(new float[] {250 - 230 * v, .85f, .12f + .88f * v}));
      }
    }
    LinearLayout box = a.column();
    ImageView image = new ImageView(a);
    image.setScaleType(ImageView.ScaleType.FIT_XY);
    image.setImageBitmap(map);
    box.addView(image, new LinearLayout.LayoutParams(-1, a.dp(180)));
    box.addView(
        a.text(
            a.tr("30 Hz ~ 10.5 kHz · 위쪽이 고역") + "\n"
                + String.format(a.tr("%d ms 간격 · 밝을수록 강한 신호"), data.optInt("spectrumStepMs")),
            14,
            a.muted));
    new SheetDialog.Builder(a)
        .setTitle(a.tr("조성 후보") + " · " + data.optString("keyCandidate", "—"))
        .setView(box)
        .setPositiveButton("닫기", null)
        .show();
  }

  void karaoke() {
    JSONArray words = data.optJSONArray("words");
    if (words == null || words.length() == 0 || words.length() > 10000 || a.player == null) {
      a.toast("단어별 시간 정보가 없습니다");
      return;
    }
    long[] times = new long[words.length()];
    String[] text = new String[times.length];
    for (int i = 0; i < times.length; i++) {
      JSONObject w = words.optJSONObject(i);
      if (w == null) return;
      times[i] = at(w, "ms");
      text[i] = w.optString("text");
      if (i > 0 && times[i] < times[i - 1]) {
        a.toast("단어 순서를 확인하세요");
        return;
      }
    }
    if (a.current() != t) s.jump(t, start);
    TextView caption = a.text("", 23, a.ink);
    caption.setMinLines(3);
    LinearLayout box = a.column();
    box.addView(caption);
    box.addView(a.button("재생 / 일시정지", a::toggle));
    SheetDialog dialog =
        new SheetDialog.Builder(a)
            .setTitle("따라 부르기")
            .setView(box)
            .setPositiveButton("닫기", null)
            .show();
    caption.post(
        new Runnable() {
          int previous = -2;

          public void run() {
            if (!dialog.isShowing()) return;
            if (a.player == null || a.current() != t) {
              dialog.dismiss();
              return;
            }
            int n = Arrays.binarySearch(times, a.player.getCurrentPosition());
            if (n < 0) n = -n - 2;
            if (n != previous) {
              previous = n;
              SpannableStringBuilder line = new SpannableStringBuilder();
              for (int i = Math.max(0, n - 4); i < Math.min(n + 8, text.length); i++) {
                int off = line.length();
                line.append(text[i]);
                if (i == n)
                  line.setSpan(
                      new ForegroundColorSpan(a.accent),
                      off,
                      line.length(),
                      Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
              }
              caption.setText(line);
            }
            caption.postDelayed(this, 60);
          }
        });
  }
}
