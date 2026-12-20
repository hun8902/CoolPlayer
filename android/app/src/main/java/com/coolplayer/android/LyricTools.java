package com.coolplayer.android;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.widget.*;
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
    LinkedHashMap<String, Track> unique = new LinkedHashMap<>();
    for (Track t : source) if (t != null) unique.put(t.id, t.copy());
    a.batchIo.execute(
        () -> {
          Audit scan = new Audit();
          scan.scan(new ArrayList<>(unique.values()));
          for (Track t : scan.missing)
            if (!t.lyricUri.isEmpty()) {
              try (InputStream in = a.getContentResolver().openInputStream(Uri.parse(t.lyricUri))) {
                if (in == null) throw new IOException();
                scan.group("연결된 가사 파일", t);
              } catch (Exception e) {
                scan.group("가사 파일 연결 끊김", t);
              }
            }
          ui(() -> dashboard(scope, scan));
        });
  }

  void dashboard(String scope, Audit scan) {
    ArrayList<String> labels = new ArrayList<>(), keys = new ArrayList<>();
    List<Runnable> actions = new ArrayList<>();
    java.util.function.BiConsumer<String, Runnable> add =
        (label, action) -> {
          labels.add(label);
          actions.add(action);
        };
    add.accept("없는 가사 한 번에 채우기 · " + scan.missing.size(), () -> offer(scan.missing, LyricJob.FILL));
    add.accept("시간 가사로 개선 · " + scan.upgrade.size(), () -> offer(scan.upgrade, LyricJob.UPGRADE));
    add.accept("잘못된 가사 검토 · " + scan.check.size(), () -> tracks("확인 필요", scan.check, scan.notes));
    add.accept("전체 다시 검색 · 교체 전 검토", () -> offer(scan.all, LyricJob.CHECK));
    add.accept("진행 상황 · 결과 · 실패 재시도", this::progress);
    add.accept("검색 범위 변경", this::scope);
    add.accept("설정 · 신규 음악 자동 검색", this::options);
    add.accept("최근 일괄 변경 되돌리기", this::undo);
    for (Map.Entry<String, List<Track>> e : scan.groups.entrySet()) {
      keys.add(e.getKey() + " " + e.getValue().size());
      add.accept(
          e.getKey() + " · " + e.getValue().size() + "곡",
          () -> tracks(e.getKey(), e.getValue(), scan.notes));
    }
    new SheetDialog.Builder(a)
        .setTitle("가사 관리 · " + scope + " " + scan.all.size() + "곡")
        .setMessage(String.join("   ", keys) + "\n" + LyricJob.status(a))
        .setItems(labels.toArray(new String[0]), (d, i) -> actions.get(i).run())
        .show();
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

  void tracks(String title, List<Track> list, Map<String, String> notes) {
    if (list.isEmpty()) {
      a.toast("대상 곡이 없습니다");
      return;
    }
    String[] labels =
        list.stream()
            .map(t -> Studio.label(t) + (notes.containsKey(t.id) ? "\n" + notes.get(t.id) : ""))
            .toArray(String[]::new);
    s.menu(
        title + " · " + list.size(),
        labels,
        i -> {
          Track t = a.library.find(list.get(i).id);
          if (t != null) track(t);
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
    new SheetDialog.Builder(a).setTitle("가사 설정").setView(box).show();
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

  void progress() {
    LinearLayout box = a.column();
    TextView text = a.text(LyricJob.status(a), 15, a.ink);
    box.addView(text);
    SheetDialog d =
        new SheetDialog.Builder(a)
            .setTitle("가사 일괄 가져오기")
            .setView(box)
            .setItems(
                Studio.parts("교체 후보 검토|곡별 결과와 실패 사유|실패한 곡만 재시도|일시 정지|이어서 실행|남은 작업 취소|가사 관리로 돌아가기"),
                (v, i) -> {
                  switch (i) {
                    case 0:
                      results(true);
                      break;
                    case 1:
                      results(false);
                      break;
                    case 2:
                      LyricJob.retry(a);
                      progress();
                      break;
                    case 3:
                      LyricJob.pause(a);
                      a.toast("가사 가져오기를 일시 정지했습니다");
                      break;
                    case 4:
                      LyricJob.schedule(a);
                      progress();
                      break;
                    case 5:
                      s.confirm("남은 작업 취소", "이미 저장한 가사와 검토 후보는 유지됩니다.", () -> LyricJob.cancel(a));
                      break;
                    default:
                      home();
                  }
                })
            .show();
    Runnable update =
        new Runnable() {
          public void run() {
            if (!a.destroyed && d.isShowing()) {
              text.setText(LyricJob.status(a));
              a.handler.postDelayed(this, 800);
            }
          }
        };
    d.setOnDismissListener(v -> a.handler.removeCallbacks(update));
    update.run();
  }

  void results(boolean reviews) {
    LyricFiles.io.execute(
        () -> {
          Map<String, String> notes = new LinkedHashMap<>();
          Set<String> candidates = new HashSet<>();
          try (LyricJob.Journal db = new LyricJob.Journal(a.getApplicationContext());
              Cursor rows =
                  db.getReadableDatabase()
                      .rawQuery(
                          "SELECT id,note,status FROM work "
                              + (reviews ? "WHERE status='review' " : "")
                              + "ORDER BY rowid DESC",
                          null)) {
            while (rows.moveToNext()) {
              notes.put(rows.getString(0), rows.getString(1));
              if (rows.getString(2).equals("review")) candidates.add(rows.getString(0));
            }
          } catch (Exception e) {
            a.toast("결과를 읽을 수 없습니다");
            return;
          }
          ui(
              () -> {
                List<Track> tracks = new ArrayList<>();
                for (String id : notes.keySet()) {
                  Track t = a.library.find(id);
                  if (t != null) tracks.add(t);
                }
                if (tracks.isEmpty()) {
                  a.toast("표시할 결과가 없습니다");
                  return;
                }
                String[] names =
                    tracks.stream()
                        .map(t -> Studio.label(t) + "\n" + notes.get(t.id))
                        .toArray(String[]::new);
                s.menu(
                    reviews ? "교체 후보 검토" : "최근 곡별 처리 결과",
                    names,
                    i -> {
                      Track t = tracks.get(i).copy();
                      if (!candidates.contains(t.id)) {
                        track(a.library.find(t.id));
                        return;
                      }
                      LyricFiles.io.execute(
                          () -> {
                            try {
                              Result r = LyricFiles.candidate(a, t);
                              ui(() -> compare(t, r, () -> {}));
                            } catch (Exception e) {
                              ui(
                                  () -> {
                                    a.toast("이전 검토 이후 곡 정보가 바뀌었습니다");
                                    track(a.library.find(t.id));
                                  });
                            }
                          });
                    });
              });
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
    new SheetDialog.Builder(a)
        .setTitle(t.title)
        .setMessage(
            LyricData.inspect(t.lyrics, t.duration).label()
                + " · "
                + (t.lyricSource.isEmpty() ? "기존 보관함" : t.lyricSource)
                + "\n"
                + t.lyricSearchTitle
                + "  "
                + t.lyricArtist)
        .setItems(
            optionsOnly ? java.util.Arrays.copyOfRange(actions, 2, 11) : actions,
            (d, row) -> {
              int i = optionsOnly ? row + 2 : row;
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
              a.toast("가사 설정을 저장했습니다");
            })
        .show();
  }
}
