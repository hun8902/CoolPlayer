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
    Map<String, String> fill = Collections.emptyMap(), sync = Collections.emptyMap();

    Map<String, String> settled(int op) {
      return op == LyricJob.FILL ? fill : op == LyricJob.UPGRADE ? sync : Collections.emptyMap();
    }

    /** Songs an earlier search already answered are shown as such, not offered as new work. */
    void remember(Map<String, String> fill, Map<String, String> sync) {
      this.fill = fill;
      this.sync = sync;
      for (Map<String, String> settled : Arrays.asList(fill, sync))
        for (Map.Entry<String, String> e : settled.entrySet()) {
          String note = e.getValue().equals("review") ? "비교할 가사 있음" : "최근에 찾지 못함";
          if (!notes.getOrDefault(e.getKey(), "").contains(note)) notes.merge(e.getKey(), note, (x, y) -> x + " · " + y);
        }
    }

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
    scan.remember(LyricJob.settled(a, scan.missing, LyricJob.FILL),
        LyricJob.settled(a, scan.upgrade, LyricJob.UPGRADE));
    scan.notes.replaceAll((id, note) -> LyricJob.shown(a, note));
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
          a.library.shelve();
          Map<String, List<Track>> groups = new TreeMap<>();
          for (Track t : a.library.tracks)
            groups
                .computeIfAbsent(i == 1 ? Studio.folder(t) : t.albumLabel(), k -> new ArrayList<>())
                .add(t);
          String[] names = groups.keySet().toArray(new String[0]);
          String[] shown = new String[names.length];
          for (int n = 0; n < names.length; n++) shown[n] = i == 1 ? names[n] : SongOrder.shown(a, names[n]);
          s.menu(i == 1 ? "폴더" : "앨범", shown, n -> audit(names[n], groups.get(names[n])));
        });
  }

  void options() {
    LinearLayout box = a.column();
    SharedPreferences p = LyricJob.prefs(a);
    box.addView(
        a.text(
            "자동 검색을 켜면 새로 추가한 곡 중 가사가 없는 곡만 자동으로 찾습니다.\n\n"
                + "곡명, 가수, 앨범명과 녹음 ID를 LRCLIB, 벅스, MusicBrainz에 보냅니다. 음원 파일은 보내지 않습니다.",
            14,
            a.muted));
    a.settingSwitch(
        box,
        "새 곡 가사 자동 검색",
        p.getBoolean("auto", false),
        b -> p.edit().putBoolean("auto", b).apply());
    a.settingSwitch(
        box,
        "Wi-Fi에서만 여러 곡 검색",
        p.getBoolean("wifi", false),
        b -> {
          p.edit().putBoolean("wifi", b).apply();
          if (a.getSystemService(android.app.job.JobScheduler.class).getPendingJob(LyricJob.ID)
              != null) LyricJob.schedule(a);
        });
    a.settingSwitch(
        box,
        "가사 앞에 시간 표시",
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
      if (LyricJob.eligible(t, op))
        byId.put(t.id, t.copy());
    if (byId.isEmpty()) {
      a.toast("검색할 곡이 없습니다");
      return;
    }
    if (op == LyricJob.CHECK) {
      ask(byId, op, false);
      return;
    }
    LyricFiles.io.execute(() -> {
      Map<String, String> settled = LyricJob.settled(a, new ArrayList<>(byId.values()), op);
      ui(() -> {
        LinkedHashMap<String, Track> unknown = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : settled.entrySet()) {
          Track t = byId.remove(e.getKey());
          if (e.getValue().equals("none")) unknown.put(e.getKey(), t);
        }
        if (!byId.isEmpty()) ask(byId, op, false);
        else nothingNew(unknown, settled.size() - unknown.size(), op);
      });
    });
  }

  private void nothingNew(LinkedHashMap<String, Track> unknown, int waiting, int op) {
    String message = a.tr("모두 이미 검색한 곡입니다. 같은 요청을 되풀이하면 가사 서비스가 검색을 막을 수 있어 다시 보내지 않습니다.");
    if (waiting > 0) message += "\n\n" + String.format(a.tr("찾은 가사를 비교해 주세요: %d곡"), waiting);
    if (!unknown.isEmpty()) message += "\n\n" + String.format(a.tr("최근에 찾지 못한 곡: %d곡"), unknown.size());
    SheetDialog.Builder sheet = new SheetDialog.Builder(a).setTitle("새로 검색할 곡이 없습니다").setMessage(message)
        .setNegativeButton("닫기", null);
    if (waiting > 0) sheet.setPositiveButton("찾은 가사 비교", (d, w) -> compareFound());
    if (!unknown.isEmpty()) {
      android.content.DialogInterface.OnClickListener again = (d, w) -> ask(unknown, op, true);
      if (waiting > 0) sheet.setNeutralButton("못 찾은 곡 다시 검색", again);
      else sheet.setPositiveButton("못 찾은 곡 다시 검색", again);
    }
    sheet.show();
  }

  private String firstFilter = "";

  void compareFound() {
    firstFilter = "review";
    progress();
  }

  void ask(Map<String, Track> byId, int op, boolean again) {
    String detail =
        op == LyricJob.FILL
            ? "가사가 없는 곡만 찾습니다."
            : op == LyricJob.UPGRADE
                ? "앱이 자동으로 저장한 가사와 내용이 같으면 시간만 추가합니다. 나머지는 직접 비교한 뒤 바꿀 수 있습니다."
                : "가사가 있는 곡도 다시 검색합니다. 직접 비교하고 선택하기 전까지 기존 가사는 그대로입니다.";
    new SheetDialog.Builder(a)
        .setTitle("가사를 검색할까요?")
        .setMessage(
            String.format(a.tr("%d곡"), byId.size())
                + " · "
                + a.tr(detail)
                + "\n"
                + a.tr("잠근 곡과 연주곡은 건너뜁니다. 검색에 필요한 곡명, 가수, 앨범명과 녹음 ID를 온라인 서비스에 보냅니다."))
        .setPositiveButton(
            op == LyricJob.CHECK ? "검색 시작" : "가사 가져오기",
            (d, w) -> {
              LyricJob.enqueue(a, new ArrayList<>(byId.values()), op, false, again);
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
    link.setPadding(a.dp(12), a.dp(4), a.dp(12), a.dp(4));
    link.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
    link.setSingleLine();
    link.setEllipsize(android.text.TextUtils.TruncateAt.END);
    link.setCompoundDrawablesRelativeWithIntrinsicBounds(
        new PlayerGlyph("lyrics", a.accent, a.dp(18)), null,
        new PlayerGlyph("right", a.accent, a.dp(18)), null);
    link.setCompoundDrawablePadding(a.dp(8));
    Runnable refresh = () -> {
      boolean show = LyricJob.running && prefs.getBoolean("showProgress", false)
          && !prefs.getBoolean("paused", false);
      link.setVisibility(show ? View.VISIBLE : View.GONE);
      if (!show) return;
      String label = a.tr("가사 검색 중") + "  " + prefs.getInt("checking", 0)
          + " / " + prefs.getInt("batchSize", 0);
      if (!label.contentEquals(link.getText())) link.setText(label);
    };
    SharedPreferences.OnSharedPreferenceChangeListener listener = (p, key) -> {
      if (key == null || "showProgress".equals(key) || "checking".equals(key)
          || "batchSize".equals(key) || "paused".equals(key)) refresh.run();
    };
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
    TextView providers = a.text("", 13, a.muted);
    providers.setPadding(0, a.dp(6), 0, 0);
    providers.setVisibility(View.GONE);
    box.addView(providers);
    ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    bar.setIndeterminate(true);
    box.addView(bar, new LinearLayout.LayoutParams(-1, a.dp(24)));
    LinearLayout actions = a.row();
    box.addView(actions);
    class Monitor implements Runnable {
      String last;
      long next;
      boolean scheduled;
      TextView action(String label, Runnable run) {
        TextView b = a.pages.link(label.startsWith("남은") ? "close" : label.startsWith("일시") ? "pause" :
            label.startsWith("못") ? "history" : "play", label, run);
        PlayerGlyph.centerStartIcon(b);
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
        text.setText(a.tr("남은 작업을 취소하고 있습니다"));
      }
      final TextView retry = action("못 찾은 곡 다시 검색", () -> {
        LyricJob.retry(a);
        retryStarted();
      });
      String filter = firstFilter;
      final LinearLayout choices = a.row();
      Map<String,String> notes = new LinkedHashMap<>(), states = new HashMap<>();

      void select(String key, String label, int count) {
        TextView v = a.button(a.tr(label) + " " + count, () -> { filter = key; rows(); });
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
        } else if (!states.containsValue("review") && !states.containsValue("failed") && !states.containsValue("none")
            && !states.containsValue("waiting")) {
          filter = "";
          TextView caption = a.text(String.format(a.tr("곡별 결과 · %d곡"), notes.size()), 14, a.muted);
          caption.setPadding(a.dp(4), a.dp(10), 0, a.dp(6));
          choices.addView(caption);
        } else {
          if (!states.containsValue(filter)) filter = "";
          select("", "전체", notes.size());
          for (String key : new String[]{"waiting", "review", "none", "failed"}) {
            int count = Collections.frequency(states.values(), key);
            if (count > 0) select(key, key.equals("waiting") ? "대기" : key.equals("review") ? "비교" : key.equals("none") ? "못 찾음" : "오류", count);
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
        text.setText(a.tr("재시도를 준비하고 있습니다"));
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
        boolean live = active && LyricJob.running && prefs.getBoolean("showProgress", false)
            && !prefs.getBoolean("paused", false);
        boolean paused = prefs.getBoolean("paused", false) || (!scheduled && !live);
        int total = prefs.getInt("total", 0);
        int done = prefs.getInt("done", 0);
        String status = LyricJob.displayStatus(a, waiting, next, scheduled);
        text.setText(preparing ? a.tr("검색할 곡을 확인하고 있습니다") : LyricJob.shown(a, status));
        String availability = active && !paused ? LyricJob.providerStatus(a) : "";
        providers.setText(LyricJob.shown(a, availability));
        providers.setVisibility(availability.isEmpty() ? View.GONE : View.VISIBLE);
        bar.setVisibility(preparing || live ? View.VISIBLE : View.GONE);
        bar.setIndeterminate(preparing || total == 0);
        bar.setMax(Math.max(1, total));
        bar.setProgress(done);
        visible(pause, active && !paused && !preparing);
        visible(resume, active && paused && !preparing);
        visible(cancel, active && !preparing);
        visible(retry, waiting == 0 && failed > 0 && !preparing);
        a.handler.postDelayed(this, 850);
      }

      String state() {
        return LyricJob.status(a) + "/" + LyricJob.providerStatus(a) + "/" + LyricJob.preparing.get() + "/" + prefs.getBoolean("paused", false)
            + "/" + prefs.getLong("reviewChanged", 0) + "/" + LyricJob.revision.get()
            + "/" + LyricJob.running + "/" + prefs.getBoolean("showProgress", false)
            + "/" + scheduled + "/" + (next > System.currentTimeMillis())
            + "/" + (prefs.getBoolean("wifi", false) && !LyricJob.wifi(a));
      }

      public void run() {
        if (a.destroyed || a.body != host || !a.pages.lyrics.visible() || !a.pages.lyrics.progress) return;
        if (!a.visibleScreen) {
          a.handler.postDelayed(this, 850);
          return;
        }
        scheduled = a.getSystemService(android.app.job.JobScheduler.class).getPendingJob(LyricJob.ID) != null;
        String state = state();
        if (state.equals(last)) {
          a.handler.postDelayed(this, 850);
          return;
        }
        last = state;
        LyricFiles.io.execute(() -> {
          long due = 0;
          Map<String,String> details = new LinkedHashMap<>(), statuses = new HashMap<>();
          int waiting = 0, failed = 0;
          try (LyricJob.Journal h = new LyricJob.Journal(a);
              Cursor rows = h.getReadableDatabase().rawQuery("SELECT id,note,status,retryAt FROM work ORDER BY rowid DESC", null)) {
            while (rows.moveToNext()) {
              String id = rows.getString(0), key = rows.getString(2);
              if ("waiting".equals(key)) {
                if (waiting == 0 || rows.getLong(3) < due) due = rows.getLong(3);
                waiting++;
              }
              if ("failed".equals(key) || "none".equals(key)) failed++;
              details.put(id, LyricJob.shown(a, rows.getString(1)));
              statuses.put(id, key);
            }
          } catch (RuntimeException error) {
            waiting = -1;
          }
          int w = waiting, f = failed;
          long earliest = due;
          ui(() -> {
            next = earliest;
            display(w, f, details, statuses);
          });
        });
      }
    }
    Monitor monitor = new Monitor();
    firstFilter = "";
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
          a.toast("곡 정보가 바뀌었습니다. 다시 검색해 주세요.");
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
        String.format(a.tr("%d곡을 확인합니다. 이후 편집한 곡은 유지됩니다."), list.size()),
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
            ? String.format(Locale.ROOT, a.tr(" · 길이 차이 %+.2f초"), r.seconds - before.duration / 1000d)
            : "";
    box.addView(
        a.text(
            r.title
                + " · "
                + r.artist
                + "\n"
                + r.album
                + "\n"
                + LyricJob.shown(a, r.detail())
                + diff
                + "\n"
                + LyricJob.shown(a, r.reason),
            14,
            a.muted));
    boolean same = LyricData.body(before.lyrics).equals(LyricData.body(r.text));
    if (!before.lyrics.isEmpty())
      box.addView(a.text(same ? "가사는 같습니다. 시간이 맞는지 확인하세요." : "가사 내용이 다릅니다. 저장하기 전에 확인하세요.", 14, a.accent));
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
      "자동으로 찾기",
      "직접 검색",
      "검색할 곡 정보",
      "저장한 검색 정보 지우기",
      LyricData.locked(t) ? "가사 잠금 해제" : "가사 잠금",
      LyricData.instrumental(t) ? "연주곡 해제" : "연주곡으로 지정",
      "잘못된 가사 다시 찾기",
      "제외한 가사 다시 표시",
      "이전 가사 복원",
      "싱크 자동 맞춤",
      "가사 연습",
      "가사 설정",
      "보관함 전체 가사 관리"
    };
    LinearLayout box = a.column();
    SheetDialog dialog = new SheetDialog.Builder(a).setTitle(t.title)
        .setMessage(LyricJob.shown(a, LyricData.inspect(t.lyrics, t.duration).label() + " · "
            + (t.lyricSource.isEmpty() ? "기존 보관함" : t.lyricSource))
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
              "검색할 곡 정보",
              Studio.parts("검색할 원제|가수 이름|ISRC 또는 MusicBrainz 녹음 ID"),
              new String[] {t.lyricSearchTitle, t.lyricArtist, t.lyricRecording},
              v -> {
                if (v[0].length() > 250
                    || v[1].length() > 250
                    || !v[2].matches(
                        "(?i)(?:[a-z]{2}[a-z0-9]{3}[0-9]{7}|[a-f0-9-]{36})?")) {
                  a.toast("원제·가수 또는 녹음 ID 형식을 확인하세요");
                  return false;
                }
                return true;
              },
              v -> {
                if (!LyricData.same(a.library.find(t.id), before)) { a.toast("곡이 변경되었습니다"); return; }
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
    LinearLayout search = a.fold(box, "검색 설정", optionsOnly);
    row.accept(search, 2);
    if (!t.lyricSearchTitle.isEmpty() || !t.lyricArtist.isEmpty() || !t.lyricRecording.isEmpty() || !t.lyricSource.isEmpty())
      row.accept(search, 3);
    if (!t.lyricRejected.isEmpty()) row.accept(search, 7);
    if (optionsOnly) row.accept(search, 6);
    LinearLayout editing = a.fold(box, "가사 편집", false);
    a.settingRow(editing, "edit", "가사 편집", "", () -> { dialog.dismiss(); a.editLyrics(t); });
    row.accept(editing, 9);
    row.accept(editing, 10);
    LinearLayout protect = a.fold(box, "저장된 가사", false);
    for (int i : new int[]{4, 5, 8}) row.accept(protect, i);
    if (!optionsOnly) {
      LinearLayout settings = a.fold(box, "가사 관리", false);
      row.accept(settings, 11);
      if (!a.pages.inLyrics) row.accept(settings, 12);
    }
    dialog.show();
  }
}
