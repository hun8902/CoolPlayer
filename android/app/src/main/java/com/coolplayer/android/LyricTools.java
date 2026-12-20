package com.coolplayer.android;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.widget.*;
import android.view.View;
import com.coolplayer.android.Library.Track;
import com.coolplayer.android.Lyrics.Result;
import java.io.*;
import java.util.*;
import org.json.*;

/** Library-wide audit is local. Online work starts only on request or opt-in. */
final class LyricTools {
  final MainActivity a;
  final Studio s;

  LyricTools(MainActivity host) {
    a = host;
    s = a.studio;
  }

  void ui(Runnable r) {
    a.runOnUiThread(
        () -> {
          if (!a.destroyed && !a.isFinishing()) r.run();
        });
  }

  void home() {
    audit("보관함 전체", a.library.tracks);
  }

  static final class Audit {
    final LinkedHashMap<String, List<Track>> groups = new LinkedHashMap<>();
    final List<Track> upgrade = new ArrayList<>(),
        missing = new ArrayList<>(),
        check = new ArrayList<>(),
        all = new ArrayList<>();
    final Map<String, String> notes = new HashMap<>();

    void group(String key, Track t) {
      groups.computeIfAbsent(key, k -> new ArrayList<>()).add(t);
    }

    void warn(Track t, String why) {
      if (!notes.containsKey(t.id)) check.add(t);
      notes.merge(t.id, why, (x, y) -> x + " · " + y);
    }

    void scan(List<Track> tracks) {
      HashMap<String, Track> bodies = new HashMap<>();
      for (Track t : tracks) {
        if (Thread.currentThread().isInterrupted()) return;
        all.add(t);
        LyricData.Quality quality = LyricData.inspect(t.lyrics, t.duration);
        String state = LyricData.instrumental(t) ? LyricData.INST : quality.type;
        group(state, t);
        if (LyricData.locked(t)) group("잠금", t);
        if (t.missing) group("음원 연결 끊김", t);
        if (LyricData.missing(t) && !LyricData.protectedSong(t)) missing.add(t);
        if (!LyricData.protectedSong(t)
            && Arrays.asList(LyricData.PLAIN, LyricData.PART, LyricData.BAD).contains(state))
          upgrade.add(t);
        if (LyricData.flagged(t, "wrong")) warn(t, "직접 신고");
        if (!quality.reason.isEmpty()) warn(t, quality.reason);
        if (!t.lyricSearchTitle.isEmpty() && LyricData.differentVersion(t, t.lyricSearchTitle, ""))
          warn(t, "버전 차이");
        if (!t.lyrics.isEmpty()) {
          String body = LyricData.body(t.lyrics);
          if (body.length() < 20) warn(t, "짧은 본문");
          if (body.length() >= 100) {
            Track peer = bodies.putIfAbsent(FolderSync.signature(body), t);
            if (peer != null && !LyricsAuto.sameTitle(peer.title, t.title, t.artist)) {
              if (!notes.getOrDefault(peer.id, "").contains("본문 중복")) warn(peer, "본문 중복");
              warn(t, "본문 중복");
            }
          }
        }
      }
      if (!check.isEmpty()) groups.put("확인 필요", check);
    }
  }

  void audit(String scope, List<Track> source) {
    a.pages.manage(scope, source, false);
  }

  Audit inspect(List<Track> snapshot) {
    Audit scan = new Audit();
    scan.scan(snapshot);
    for (Track t : scan.missing) {
      if (Thread.currentThread().isInterrupted()) break;
      if (t.lyricUri.isEmpty()) continue;
      try (InputStream in = a.getContentResolver().openInputStream(Uri.parse(t.lyricUri))) {
        if (in == null) throw new IOException();
        scan.group("연결된 가사 파일", t);
      } catch (Exception e) {
        scan.group("가사 파일 연결 끊김", t);
      }
    }
    return scan;
  }

  void scope() {
    s.menu(
        "가사 검색 범위",
        Studio.parts("보관함 전체|폴더|앨범|재생목록|여러 곡 직접 선택"),
        i -> {
          if (i == 0) {
            home();
            return;
          }
          if (i == 4) {
            s.select(a.library.tracks);
            return;
          }
          if (i == 3) {
            s.pickList(name -> audit(name, a.library.playlist(name)));
            return;
          }
          Map<String, List<Track>> groups = new TreeMap<>();
          for (Track t : a.library.tracks)
            groups
                .computeIfAbsent(i == 1 ? Studio.folder(t) : t.albumLabel(), k -> new ArrayList<>())
                .add(t);
          String[] names = groups.keySet().toArray(new String[0]);
          s.menu(i == 1 ? "폴더" : "앨범", names, n -> audit(names[n], groups.get(names[n])));
        });
  }

  void options() {
    LinearLayout box = a.column();
    SharedPreferences p = LyricJob.prefs(a);
    box.addView(
        a.text(
            "가사 검색 시 곡명·가수·앨범 및 확인 가능한 녹음 ID를 LRCLIB, 벅스, MusicBrainz에 조회합니다. 음원은 전송하지 않습니다. 자동 검색은"
                + " 새 곡의 빈 가사만 채웁니다.",
            14,
            a.muted));
    a.settingSwitch(
        box,
        "새 곡 가사 자동 검색",
        p.getBoolean("auto", false),
        b -> p.edit().putBoolean("auto", b).apply());
    a.settingSwitch(
        box,
        "일괄 검색은 Wi-Fi에서만",
        p.getBoolean("wifi", false),
        b -> {
          p.edit().putBoolean("wifi", b).apply();
          if (a.getSystemService(android.app.job.JobScheduler.class).getPendingJob(LyricJob.ID)
              != null) LyricJob.schedule(a);
        });
    a.settingSwitch(
        box,
        "줄마다 재생 시각 표시",
        LyricFiles.settings(a).getBoolean("lyricTimes", false),
        b -> {
          LyricFiles.settings(a).edit().putBoolean("lyricTimes", b).apply();
          if (a.now && a.current() != null) a.loadLyrics(a.current());
        });
    String last = p.getString("last", "");
    if (!last.isEmpty() && a.library.tracks.stream().anyMatch(t -> last.equals(t.lyricBatch) && !LyricData.locked(t))) {
      SheetDialog d = new SheetDialog.Builder(a).setTitle("가사 설정").setView(box).create();
      a.settingRow(box, "history", "최근 가사 변경 되돌리기", "", () -> { d.dismiss(); undo(); });
      d.show();
    } else new SheetDialog.Builder(a).setTitle("가사 설정").setView(box).show();
  }

  void offer(List<Track> list, int op) {
    LinkedHashMap<String, Track> byId = new LinkedHashMap<>();
    for (Track t : list)
      if (!LyricData.protectedSong(t) && (op != LyricJob.FILL || LyricData.missing(t)))
        byId.put(t.id, t);
    if (byId.isEmpty()) {
      a.toast("검색 가능한 곡이 없습니다");
      return;
    }
    String detail =
        op == LyricJob.FILL
            ? "빈 가사만 채웁니다."
            : op == LyricJob.UPGRADE
                ? "이 앱이 자동 저장한 동일 본문만 시간 가사로 바꿉니다. 그 외에는 비교 후 선택하세요."
                : "새 후보를 모읍니다. 직접 선택하기 전에는 교체하지 않습니다.";
    new SheetDialog.Builder(a)
        .setTitle("가사를 한 번에 가져올까요?")
        .setMessage(
            byId.size()
                + "곡 · "
                + detail
                + "\n잠금·연주곡은 제외합니다. 온라인 검색 시 곡명·가수·앨범과 녹음 ID를 가사 및 음악 정보 서비스에 조회합니다.")
        .setPositiveButton(
            "가사 가져오기",
            (d, w) -> {
              LyricJob.enqueue(a, new ArrayList<>(byId.values()), op);
              progress();
            })
        .setNegativeButton("취소", null)
        .show();
  }

  // Remain reachable from the library after closing the sheet, even without notifications.
  void banner(LinearLayout parent) {
    SharedPreferences prefs = LyricJob.prefs(a);
    TextView link = a.button("", this::progress);
    link.setTextSize(13);
    link.setMaxLines(2);
    link.setEllipsize(android.text.TextUtils.TruncateAt.END);
    Runnable refresh = () -> {
      String status = LyricJob.status(a);
      // Old versions kept a cancellation message pinned until the results page reopened.
      boolean show = prefs.getBoolean("showProgress", false) && !status.startsWith("대기 중인 작업 취소");
      link.setVisibility(show ? View.VISIBLE : View.GONE);
      if (!show) return;
      int total = prefs.getInt("total", 0);
      boolean finished = total > 0 && prefs.getInt("done", 0) >= total;
      link.setCompoundDrawablesRelativeWithIntrinsicBounds(
          new PlayerGlyph(finished ? "history" : "lyrics", a.accent, a.dp(18)), null,
          new PlayerGlyph("right", a.accent, a.dp(18)), null);
      link.setCompoundDrawablePadding(a.dp(6));
      link.setText(finished ? a.tr("가사 검색 결과 보기") : a.tr("가사") + " · " + status);
    };
    SharedPreferences.OnSharedPreferenceChangeListener listener = (p, key) -> refresh.run();
    link.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
      public void onViewAttachedToWindow(View v) {
        prefs.registerOnSharedPreferenceChangeListener(listener);
        refresh.run();
      }
      public void onViewDetachedFromWindow(View v) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener);
      }
    });
    // The library root may already be attached when render() builds this button.
    parent.addView(link);
    refresh.run();
  }

  void progress() {
    a.pages.manage("보관함 전체", null, true);
  }

  void renderProgress(LinearLayout box, LyricsLibraryPage.TrackList results) {
    SharedPreferences prefs = LyricJob.prefs(a);
    LinearLayout host = a.body;
    a.space(box, 8);
    TextView text = a.text("작업을 확인하고 있습니다", 15, a.ink);
    text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    box.addView(text);
    ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    bar.setIndeterminate(true);
    box.addView(bar, new LinearLayout.LayoutParams(-1, a.dp(24)));
    LinearLayout actions = a.row();
    box.addView(actions);
    class Monitor implements Runnable {
      String last;
      TextView action(String label, Runnable run) {
        TextView b = a.pages.link(label.startsWith("남은") ? "close" : label.startsWith("일시") ? "pause" :
            label.startsWith("실패") ? "history" : "play", label, run);
        b.setVisibility(View.GONE);
        actions.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
        return b;
      }
      final TextView pause = action("일시 정지", () -> LyricJob.pause(a));
      final TextView resume = action("이어서 실행", () -> LyricJob.schedule(a));
      final TextView cancel = action("남은 작업 취소", () ->
          new SheetDialog.Builder(a).setTitle("남은 가사 검색을 중단할까요?")
              .setMessage("이미 저장한 가사와 검토 후보는 유지됩니다.")
              .setPositiveButton("남은 작업 중단", (dialog, index) -> cancelRemaining())
              .setNegativeButton("돌아가기", null).show());
      void cancelRemaining() {
        LyricJob.cancel(a);
        visible(cancel, false);
        visible(pause, false);
        visible(resume, false);
        text.setText("남은 작업을 취소하고 있습니다");
      }
      final TextView retry = action("실패한 곡만 재시도", () -> {
        LyricJob.retry(a);
        retryStarted();
      });
      String filter = "";
      final LinearLayout choices = a.row();
      Map<String,String> notes = new LinkedHashMap<>(), states = new HashMap<>();

      void select(String key, String label, int count) {
        TextView v = a.button(label + " " + count, () -> { filter = key; rows(); });
        v.setTextSize(13);
        v.setPadding(a.dp(3), 0, a.dp(3), 0);
        if (key.equals(filter)) {
          v.setTextColor(a.bg);
          v.setBackground(a.shape(a.accent, 17));
        }
        choices.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
      }

      void rows() {
        choices.removeAllViews();
        if (notes.isEmpty()) {
          choices.addView(a.text("아직 검색한 곡이 없습니다", 14, a.muted));
        } else if (!states.containsValue("review") && !states.containsValue("failed")) {
          filter = "";
          TextView caption = a.text("곡별 결과 · " + notes.size() + "곡", 14, a.muted);
          caption.setPadding(a.dp(4), a.dp(10), 0, a.dp(6));
          choices.addView(caption);
        } else {
          if (!states.containsValue(filter)) filter = "";
          select("", "전체", notes.size());
          for (String key : new String[]{"review", "failed"}) {
            int count = Collections.frequency(states.values(), key);
            if (count > 0) select(key, key.equals("review") ? "교체 검토" : "실패", count);
          }
        }
        List<Track> tracks = new ArrayList<>();
        Set<String> candidates = new HashSet<>();
        for (String id : notes.keySet()) {
          if (!filter.isEmpty() && !filter.equals(states.get(id))) continue;
          Track t = a.library.find(id);
          if (t != null) tracks.add(t);
          if ("review".equals(states.get(id))) candidates.add(id);
        }
        results.set(tracks, notes, candidates, true);
      }

      void retryStarted() {
        retry.setVisibility(View.GONE);
        last = null;
        text.setText("재시도를 준비하고 있습니다");
        bar.setVisibility(View.VISIBLE);
        bar.setIndeterminate(true);
      }

      void visible(TextView key, boolean show) {
        key.setVisibility(show ? View.VISIBLE : View.GONE);
      }

      void display(int waiting, int failed, Map<String,String> details, Map<String,String> statuses) {
        if (host != a.body || !a.pages.lyrics.visible() || !a.pages.lyrics.progress) return;
        if (last == null || choices.getChildCount() == 0 || !notes.equals(details) || !states.equals(statuses)) {
          notes = details;
          states = statuses;
          rows();
        }
        boolean preparing = LyricJob.preparing.get() > 0;
        boolean active = waiting > 0;
        boolean paused = prefs.getBoolean("paused", false);
        int total = prefs.getInt("total", 0);
        int done = prefs.getInt("done", 0);
        String status = LyricJob.status(a);
        text.setText(waiting < 0 ? "작업 기록을 읽지 못했습니다"
            : preparing ? "검색 목록을 준비하고 있습니다" : status);
        bar.setVisibility(preparing || active || (total > 0 && done == total) ? View.VISIBLE : View.GONE);
        bar.setIndeterminate(preparing || total == 0 && !paused);
        bar.setMax(Math.max(1, total));
        bar.setProgress(done);
        visible(pause, active && !paused);
        visible(resume, active && paused);
        visible(cancel, active);
        visible(retry, !active && failed > 0 && !preparing);
        if (!active && !preparing && waiting >= 0 && prefs.getBoolean("showProgress", false)
            && state().equals(last))
          prefs.edit().putBoolean("showProgress", false).apply();
        a.handler.postDelayed(this, 850);
      }

      String state() {
        return LyricJob.status(a) + "/" + LyricJob.preparing.get() + "/" + prefs.getBoolean("paused", false)
            + "/" + prefs.getLong("reviewChanged", 0);
      }

      public void run() {
        if (a.destroyed || a.body != host || !a.pages.lyrics.visible() || !a.pages.lyrics.progress) return;
        String state = state();
        if (!a.visibleScreen || state.equals(last)) {
          a.handler.postDelayed(this, 850);
          return;
        }
        last = state;
        LyricFiles.io.execute(() -> {
          Map<String,String> details = new LinkedHashMap<>(), statuses = new HashMap<>();
          int waiting = 0, failed = 0;
          try (LyricJob.Journal h = new LyricJob.Journal(a);
              Cursor rows = h.getReadableDatabase().rawQuery("SELECT id,note,status FROM work ORDER BY rowid DESC", null)) {
            while (rows.moveToNext()) {
              String id = rows.getString(0), key = rows.getString(2);
              if ("waiting".equals(key)) waiting++;
              if ("failed".equals(key)) failed++;
              details.put(id, rows.getString(1));
              statuses.put(id, key);
            }
          } catch (RuntimeException error) {
            waiting = -1;
          }
          int w = waiting, f = failed;
          ui(() -> display(w, f, details, statuses));
        });
      }
    }
    Monitor monitor = new Monitor();
    a.space(box, 8);
    box.addView(monitor.choices);
    monitor.run();
  }

  void review(Track t) {
    Track copy = t.copy();
    SheetDialog loading = SheetDialog.loading(a, "교체 후보 확인", "가사를 불러오는 중");
    LyricFiles.io.execute(() -> {
      try {
        Result r = LyricFiles.candidate(a, copy);
        ui(() -> {
          if (!loading.isShowing()) return;
          loading.dismiss();
          compare(copy, r, () -> {});
        });
      } catch (Exception e) {
        ui(() -> {
          if (!loading.isShowing()) return;
          loading.dismiss();
          a.toast("이전 검토 이후 곡 정보가 바뀌었습니다");
          track(a.library.find(t.id));
        });
      }
    });
  }

  void undo() {
    String run = LyricJob.prefs(a).getString("last", "");
    List<Track> list = new ArrayList<>();
    for (Track t : a.library.tracks)
      if (!run.isEmpty() && run.equals(t.lyricBatch) && !LyricData.locked(t)) list.add(t);
    if (list.isEmpty()) {
      a.toast("되돌릴 일괄 변경이 없습니다");
      return;
    }
    s.confirm(
        "가사 변경 되돌리기",
        list.size() + "곡을 확인합니다. 이후 편집한 곡은 유지됩니다.",
        () -> {
          LyricJob.enqueue(a, list, LyricJob.UNDO);
          progress();
        });
  }

  void history(Track snapshot) {
    LyricFiles.io.execute(
        () -> {
          File[] files = LyricFiles.history(a, snapshot);
          String[] names = new String[files.length];
          for (int i = 0; i < files.length; i++)
            names[i] =
                android.text.format.DateFormat.format(
                        "yyyy-MM-dd HH:mm:ss", files[i].lastModified())
                    .toString();
          ui(
              () ->
                  s.menu(
                      "이전 가사 복원",
                      names,
                      i ->
                          LyricFiles.io.execute(
                              () -> {
                                try {
                                  JSONObject j = LyricFiles.read(files[i]);
                                  Track old = Track.from(j.getJSONObject("old"));
                                  if (!snapshot.id.equals(old.id)
                                      || !snapshot.mediaKey().equals(old.mediaKey()))
                                    throw new IOException();
                                  Track after = snapshot.copy();
                                  LyricFiles.replace(after, old);
                                  long value = j.getLong("offset");
                                  ui(
                                      () ->
                                          s.confirm(
                                              "가사와 시간 보정값 복원",
                                              old.lyrics.isEmpty()
                                                  ? "가사가 없던 상태로 돌아갑니다"
                                                  : old.lyrics.substring(
                                                      0, Math.min(old.lyrics.length(), 600)),
                                              () ->
                                                  LyricFiles.userSave(a, snapshot, after, value)));
                                } catch (Exception e) {
                                  a.toast("현재 음원에 복원할 수 없습니다");
                                }
                              })));
        });
  }

  void compare(Track before, Result r, Runnable close) {
    if (!LyricData.same(a.library.find(before.id), before)) {
      a.toast("곡 정보가 변경되었습니다. 다시 검색해 주세요");
      return;
    }
    if (r.text == null || r.text.trim().isEmpty() || r.text.length() > 500000) {
      a.toast("사용할 수 없는 가사입니다");
      return;
    }
    LinearLayout box = a.column();
    String diff =
        r.seconds > 0
            ? String.format(Locale.ROOT, " · 길이 차이 %+.2f초", r.seconds - before.duration / 1000d)
            : "";
    box.addView(
        a.text(
            r.title
                + " · "
                + r.artist
                + "\n"
                + r.album
                + "\n"
                + r.detail()
                + diff
                + "\n"
                + r.reason,
            14,
            a.muted));
    boolean same = LyricData.body(before.lyrics).equals(LyricData.body(r.text));
    if (!before.lyrics.isEmpty())
      box.addView(a.text(same ? "본문 일치 · 시간 정보 비교" : "본문이 달라집니다. 번역·발음과 버전을 확인하세요.", 14, a.accent));
    LinearLayout columns = a.expanded() ? a.row() : a.column();
    for (int i = 0; i < 2; i++) {
      if (i == 0 && before.lyrics.isEmpty()) continue;
      String raw = i == 0 ? before.lyrics : r.text;
      TextView words = a.text((i == 0 ? "기존 가사" : "새 가사") + "\n\n" + raw, 14, a.ink);
      words.setPadding(a.dp(8), a.dp(12), a.dp(8), a.dp(12));
      words.setTextIsSelectable(true);
      columns.addView(
          words,
          a.expanded()
              ? new LinearLayout.LayoutParams(0, -2, 1)
              : new LinearLayout.LayoutParams(-1, -2));
    }
    box.addView(columns);
    ScrollView scroll = new ScrollView(a);
    scroll.addView(box);
    new SheetDialog.Builder(a)
        .setTitle("가사 비교")
        .setFlexibleView(scroll)
        .setPositiveButton(
            "이 가사 사용",
            (d, i) -> {
              close.run();
              save(before, r, true, "");
            })
        .setNeutralButton(
            "이 후보 제외",
            (d, i) -> {
              Track live = a.library.find(before.id);
              if (!LyricData.same(live, before)) return;
              LyricData.reject(live, r.key());
              LyricData.reject(live, LyricData.key(r.text));
              a.library.save(live);
              resolveReview(before.id);
              close.run();
            })
        .setNegativeButton("취소", null)
        .show();
  }

  void resolveReview(String id) {
    LyricFiles.io.execute(
        () -> {
          try (LyricJob.Journal db = new LyricJob.Journal(a.getApplicationContext())) {
            db.getWritableDatabase()
                .execSQL("DELETE FROM work WHERE id=? AND status='review'", new Object[] {id});
            new File(LyricFiles.folder(a, id), "review.json").delete();
            LyricJob.prefs(a).edit().putLong("reviewChanged", System.currentTimeMillis()).apply();
          } catch (Exception ignored) {
          }
        });
  }

  void save(Track before, Result r, boolean manual, String uri) {
    if (r.text.trim().isEmpty()) {
      a.toast("빈 가사는 저장하지 않았습니다");
      return;
    }
    Track after = before.copy();
    LyricFiles.assign(after, r, manual, "", uri);
    LyricFiles.userSave(a, before, after, LyricFiles.offset(a, before));
  }

  void edit(Track t, String raw, String uri) {
    if (a.library.find(t.id) != t) return;
    save(
        t.copy(),
        Result.of(
            uri.isEmpty() ? "직접 편집" : "파일",
            "",
            t.title,
            t.artist,
            t.album,
            t.duration / 1000d,
            raw),
        true,
        uri);
  }

  void track(Track t) {
    track(t, false);
  }

  void trackOptions(Track t) {
    track(t, true);
  }

  private void track(Track t, boolean optionsOnly) {
    if (t == null) return;
    Track before = t.copy();
    String[] actions = {
      "가사 자동 검색 · 비교",
      "곡명·가수 직접 검색",
      "검색용 원제 · 가수 · 녹음 ID",
      "기억한 연결 해제",
      LyricData.locked(t) ? "가사 잠금 해제" : "가사 잠금",
      LyricData.instrumental(t) ? "연주곡 해제" : "연주곡으로 지정",
      "잘못된 가사 신고 · 다시 찾기",
      "제외한 후보 초기화",
      "이전 가사 복원",
      "시간 자동 추정 · 초안",
      "가사 편집 · 연습",
      "가사 설정",
      "보관함 전체 가사 관리"
    };
    LinearLayout box = a.column();
    SheetDialog dialog = new SheetDialog.Builder(a).setTitle(t.title)
        .setMessage(LyricData.inspect(t.lyrics, t.duration).label() + " · "
            + (t.lyricSource.isEmpty() ? "기존 보관함" : t.lyricSource)
            + (t.lyricSearchTitle.isEmpty() ? "" : "\n" + t.lyricSearchTitle + "  " + t.lyricArtist))
        .setView(box).create();
    java.util.function.IntConsumer choose = i -> {
      dialog.dismiss();
      if (!LyricData.same(a.library.find(t.id), before)) {
        a.toast("곡이 변경되었습니다");
        return;
      }
      switch (i) {
        case 0:
          a.autoLyrics(t);
          return;
        case 1:
          a.searchLyrics(t);
          return;
        case 2:
          s.form(
              "표시 이름은 유지됩니다",
              Studio.parts("검색할 원제|가수 이름|ISRC 또는 MusicBrainz 녹음 ID"),
              new String[] {t.lyricSearchTitle, t.lyricArtist, t.lyricRecording},
              v -> {
                if (!LyricData.same(a.library.find(t.id), before)) return;
                if (v[0].length() > 250
                    || v[1].length() > 250
                    || !v[2].matches(
                        "(?i)(?:[a-z]{2}[a-z0-9]{3}[0-9]{7}|[a-f0-9-]{36})?")) {
                  a.toast("원제·가수 또는 녹음 ID 형식을 확인하세요");
                  return;
                }
                t.lyricSearchTitle = v[0];
                t.lyricArtist = v[1];
                t.lyricRecording = v[2];
                t.lyricSource = "";
                a.library.save(t);
                a.searchLyrics(t);
              });
          return;
        case 3:
          t.lyricSearchTitle = t.lyricArtist = t.lyricRecording = t.lyricSource = "";
          break;
        case 4:
          LyricData.flag(t, "lock", !LyricData.locked(t));
          break;
        case 5:
          boolean inst = !LyricData.instrumental(t);
          LyricData.flag(t, "inst", inst);
          LyricData.flag(t, "vocal", !inst);
          break;
        case 6:
          LyricData.flag(t, "wrong", true);
          LyricData.reject(t, t.lyricSource);
          if (!t.lyrics.trim().isEmpty()) LyricData.reject(t, LyricData.key(t.lyrics));
          t.lyricSource = t.lyricSearchTitle = t.lyricArtist = "";
          a.library.save(t);
          a.searchLyrics(t);
          return;
        case 7:
          t.lyricRejected = "";
          break;
        case 8:
          history(before);
          return;
        case 9:
          LyricTiming.draft(a, before);
          return;
        case 10:
          new Practice(s).show(t);
          return;
        case 11:
          options();
          return;
        case 12:
          home();
          return;
      }
      a.library.save(t);
      a.pages.lyrics.changed();
      a.toast("가사 설정을 저장했습니다");
    };
    java.util.function.BiConsumer<LinearLayout, Integer> row = (group, i) ->
        a.settingRow(group, SheetDialog.menuIcon(actions[i]), actions[i], "", () -> choose.accept(i));
    if (!optionsOnly) {
      row.accept(box, 0);
      row.accept(box, 1);
      row.accept(box, 6);
    }
    LinearLayout search = a.fold(box, "검색 이름과 제외 목록", optionsOnly);
    row.accept(search, 2);
    if (!t.lyricSearchTitle.isEmpty() || !t.lyricArtist.isEmpty() || !t.lyricRecording.isEmpty() || !t.lyricSource.isEmpty())
      row.accept(search, 3);
    if (!t.lyricRejected.isEmpty()) row.accept(search, 7);
    if (optionsOnly) row.accept(search, 6);
    LinearLayout editing = a.fold(box, "가사 수정과 시간 맞추기", false);
    a.settingRow(editing, "edit", "가사 편집", "", () -> { dialog.dismiss(); a.editLyrics(t); });
    row.accept(editing, 9);
    row.accept(editing, 10);
    LinearLayout protect = a.fold(box, "가사 잠금과 복원", false);
    for (int i : new int[]{4, 5, 8}) row.accept(protect, i);
    if (!optionsOnly) {
      LinearLayout settings = a.fold(box, "보관함과 설정", false);
      row.accept(settings, 11);
      if (!a.pages.inLyrics) row.accept(settings, 12);
    }
    dialog.show();
  }
}
