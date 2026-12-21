package com.coolplayer.android;

import android.content.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.util.*;
import java.util.function.*;

final class Studio {
  final MainActivity a;
  final Rehearsal rehearsal;
  LiveParty party;
  Vault vault;
  UsbOutput usb;
  final Runnable linkTick =
      new Runnable() {
        public void run() {
          if (a.visibleScreen && !a.destroyed) {
            if (a.library != null && PlaylistLink.prefs(a).contains("pair"))
              PlaylistLink.run(a, () -> {});
            a.handler.postDelayed(this, 20000);
          }
        }
      };

  Studio(MainActivity a) {
    this.a = a;
    rehearsal = new Rehearsal(this);
  }

  SharedPreferences prefs() {
    return a.getSharedPreferences("settings", 0);
  }

  String get(String key) {
    return prefs().getString("studio." + key, "");
  }

  void put(String key, String value) {
    SharedPreferences.Editor e = prefs().edit();
    if (value.isEmpty()) e.remove("studio." + key);
    else e.putString("studio." + key, value);
    e.apply();
  }

  boolean on(String key) {
    return "1".equals(get(key));
  }

  void toggle(LinearLayout box, String title, String key) {
    a.settingSwitch(box, title, on(key), v -> put(key, v ? "1" : ""));
  }

  void menu(String title, String[] items, IntConsumer choose) {
    if (items.length == 0) {
      a.toast("항목이 없습니다");
      return;
    }

    new SheetDialog.Builder(a)
        .setTitle(title)
        .setItems(items, (d, i) -> choose.accept(i))
        .setNegativeButton("닫기", null)
        .show();
  }

  void confirm(String title, String message, Runnable yes) {
    new SheetDialog.Builder(a)
        .setTitle(title)
        .setMessage(message)
        .setPositiveButton(title.endsWith("삭제") ? "삭제" : "적용", (d, i) -> yes.run())
        .setNegativeButton("취소", null)
        .show();
  }

  void form(String title, String[] labels, String[] values, Consumer<String[]> save) {
    form(title, labels, values, v -> true, save);
  }

  void form(String title, String[] labels, String[] values,
      java.util.function.Predicate<String[]> validate, Consumer<String[]> save) {
    LinearLayout box = a.column();
    EditText[] inputs = new EditText[labels.length];
    for (int i = 0; i < labels.length; i++) {
      TextView label = a.text(labels[i], 14, a.muted);
      label.setPadding(0, a.dp(8), 0, a.dp(4));
      box.addView(label);
      EditText v = inputs[i] = new EditText(a);
      v.setId(View.generateViewId());
      label.setLabelFor(v.getId());
      if (i == labels.length - 1) KeyboardDismiss.done(v);
      v.setSingleLine();
      v.setTextColor(a.ink);
      v.setText(values[i]);
      box.addView(v);
    }
    String[] result = new String[inputs.length];
    new SheetDialog.Builder(a)
        .setTitle(title)
        .setView(box)
        .setNegativeButton("취소", null)
        .validate(() -> {
          for (int i = 0; i < inputs.length; i++) result[i] = inputs[i].getText().toString().trim();
          return validate.test(result);
        })
        .setPositiveButton("다음", (d, w) -> save.accept(result))
        .show();
  }

  static String[] parts(String s) {
    return s.split("\\|", -1);
  }

  void home() {
    a.pages.tools();
  }

  void humMenu() {
    menu(
        "허밍 검색",
        parts("지금 녹음 · 20초|기존 녹음 파일 선택"),
        op -> {
          if (op == 0) rehearsal.hum();
          else
            confirm(
                "허밍 파일 선택",
                "5초 이상 녹음한 짧은 선율을 선택하세요. 첫 검색은 곡당 앞부분 90초를 분석합니다. 연습실에서 녹음한 파일도 사용할 수"
                    + " 있습니다.",
                () ->
                    a.startActivityForResult(
                        new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .setType("audio/*")
                            .addCategory(Intent.CATEGORY_OPENABLE),
                        311));
        });
  }

  void appearance() {
    LinearLayout box = a.column();
    toggle(box, "OLED 블랙", "black");
    toggle(box, "표지 색상으로 배경 꾸미기", "artback");
    toggle(box, "원형 앨범 표지", "disc");
    a.space(box, 12);
    LinearLayout colors = a.pages.card();
    box.addView(colors);
    a.settingRow(colors, "palette", "강조색", "", () ->
                menu(
                    "강조색",
                    parts("기본|민트|바이올렛|코랄|골드|직접 입력"),
                    i -> {
                      if (i == 5)
                        a.prompt(
                            "HEX 색상 #RRGGBB",
                            get("accent"),
                            v -> {
                              if (v.matches("#[A-Fa-f0-9]{6}")) {
                                put("accent", v);
                                a.render();
                              } else a.toast("색상 형식을 확인하세요");
                            });
                      else {
                        put(
                            "accent",
                            new String[] {"", "#149B81", "#9969DD", "#DC6852", "#BB862C"}[i]);
                        a.render();
                      }
                    }));
    a.settingRow(colors, "history", "꾸미기 초기화", "", () ->
        confirm("화면 설정을 초기화할까요?", "배경, 앨범 표지 모양, 강조색을 기본값으로 되돌립니다.", () -> {
          for (String k : parts("black|artback|disc|accent")) put(k, "");
          for (int i = 0; i < box.getChildCount(); i++) {
            View child = box.getChildAt(i);
            if (child instanceof LinearLayout) {
              LinearLayout row = (LinearLayout) child;
              View last = row.getChildAt(row.getChildCount() - 1);
              if (last instanceof Switch) ((Switch) last).setChecked(false);
            }
          }
          a.render();
          a.toast("초기화했습니다");
        }));
    a.space(box, 8);
    TestPurchases.add(this, box);
    SheetDialog dialog =
        new SheetDialog.Builder(a)
            .setTitle("화면 꾸미기")
            .setView(box)
            .setPositiveButton("완료", null)
            .show();
    dialog.setOnDismissListener(d -> a.render());
  }

  void track(Track t) {
    menu(
        t.title,
        parts(
            "태그와 별점 편집|앨범 정보 편집|현재 위치에 북마크 추가|앨범 전체에 표지 적용|버전 비교|가사 연습|구간 편집|녹음 ·"
                + " 악기 연습실|Mac AI 분석 결과 열기|음원 품질 분석|USB DAC 직접 재생|AI 장르 · 악기 분석"),
        i -> {
          if (i == 0)
            form(
                t.title,
                parts("분류 태그 (쉼표로 구분)|별점 0~5|메모|아티스트 별칭|버전 그룹"),
                new String[] {t.tags, t.rating + "", t.note, t.alias, t.group},
                v -> {
                  if (!v[1].matches("[0-5]")) {
                    a.toast("별점은 0~5로 입력하세요");
                    return;
                  }
                  t.tags = v[0];
                  t.rating = Integer.parseInt(v[1]);
                  t.note = v[2];
                  t.alias = v[3];
                  t.group = v[4];
                  t.invalidate();
                  a.library.save(t);
                  a.render();
                });
          if (i == 1)
            form(
                t.title,
                parts("제목|아티스트|앨범|앨범 아티스트|연도|디스크|트랙 번호|장르|작곡가"),
                new String[] {
                  t.title,
                  t.artist,
                  t.album,
                  t.albumArtist,
                  t.year,
                  t.disc,
                  t.number,
                  t.genre,
                  t.composer
                },
                v -> {
                  if (v[0].isEmpty()) {
                    a.toast("제목을 입력하세요");
                    return;
                  }
                  confirm(
                      "보관함에 적용",
                      String.join("\n", v),
                      () -> {
                        String[] before = {
                          t.title,
                          t.artist,
                          t.album,
                          t.albumArtist,
                          t.year,
                          t.disc,
                          t.number,
                          t.genre,
                          t.composer
                        };
                        for (int field = 0; field < before.length; field++)
                          if (!v[field].equals(before[field])) t.editedFields |= 1 << field;
                        t.title = v[0];
                        t.artist = v[1];
                        t.album = v[2];
                        t.albumArtist = v[3];
                        t.year = v[4];
                        t.disc = v[5];
                        t.number = v[6];
                        t.genre = v[7];
                        t.composer = v[8];
                        t.invalidate();
                        a.library.save(t);
                        a.render();
                      });
                });
          if (i == 2) {
            if (a.player == null || a.current() == null || !a.current().id.equals(t.id)) {
              a.toast("재생 중인 곡에서 추가하세요");
              return;
            }
            long pos = a.player.getCurrentPosition();
            a.prompt("북마크 이름", t.title, name -> put("mark." + t.id + "." + pos, name));
          }
          if (i == 3) {
            if (t.art.isEmpty() || t.album.isEmpty() || t.album.equals("앨범 없음")) {
              a.toast("앨범과 표지를 지정하세요");
              return;
            }
            confirm(
                "표지 통일",
                t.albumLabel(),
                () -> {
                  for (Track s : a.library.tracks)
                    if (s.albumLabel().equals(t.albumLabel())) {
                      s.art = t.art;
                      s.syncArt = "";
                    }
                  changed();
                });
          }
          if (i == 4) versions(t);
          if (i == 5) new Practice(this).show(t);
          if (i == 6) Concert.show(this, t);
          if (i == 7) rehearsal.show(t);
          if (i == 8) readText(raw -> StudioResult.open(this, t, raw));
          if (i == 9) Quality.show(this, t);
          if (i == 11) SoundTags.show(this, t);
          if (i == 10) {
            if (android.os.Build.VERSION.SDK_INT >= 34) UsbOutput.show(this, t);
            else a.toast("Android 14 이상에서 사용할 수 있습니다");
          }
        });
  }

  static String version(Track t) {
    return !t.group.isEmpty()
        ? "g" + t.group
        : "t"
            + compact(
                t.title.replaceAll(
                    "(?i)\\s*[\\[(](live|remaster|instrumental|acoustic|mv)[^\\])]*[\\])]", ""))
            + "\n"
            + compact(t.artist);
  }

  void versions(Track t) {
    List<Track> songs = new ArrayList<>();
    for (Track s : a.library.tracks) if (version(s).equals(version(t))) songs.add(s);
    songs.sort(Comparator.comparingLong((Track s) -> (long) s.bitDepth * s.sampleRate).reversed());
    menu(
        "다른 버전으로 전환",
        songs.stream()
            .map(s -> s.format + " · " + s.sampleRate + " Hz · " + s.title + " · " + s.album)
            .toArray(String[]::new),
        i ->
            menu(
                songs.get(i).title,
                parts("같은 위치에서 전환|대표 버전 지정|대표 버전 자동 선택"),
                n -> {
                  if (n == 0)
                    jump(
                        songs.get(i),
                        a.current() != null && a.player != null && a.current().id.equals(t.id)
                            ? a.player.getCurrentPosition()
                            : 0);
                  else {
                    put("preferred." + version(t), n == 1 ? songs.get(i).id : "");
                    a.toast("대표 버전 목록에 적용했습니다");
                  }
                }));
  }

  void jump(Track t, long pos) {
    if (a.player == null) return;
    a.play(Collections.singletonList(t), 0);
    a.player.seekTo(Math.max(0, pos));
  }

  void bookmarks() {
    Map<String, String> names = new TreeMap<>();
    for (String k : prefs().getAll().keySet())
      if (k.startsWith("studio.mark.")) names.put(k.substring(7), get(k.substring(7)));
    String[] keys = names.keySet().toArray(new String[0]);
    menu(
        "북마크",
        names.values().toArray(new String[0]),
        i -> {
          String k = keys[i];
          menu(
              names.get(k),
              parts("이동|이름 변경|삭제"),
              j -> {
                if (j == 1) a.prompt("이름 변경", names.get(k), v -> put(k, v));
                else if (j == 2) put(k, "");
                else {
                  int n = k.lastIndexOf('.');
                  try {
                    Track t = a.library.find(k.substring(5, n));
                    if (t != null) {
                      jump(t, Long.parseLong(k.substring(n + 1)));
                      return;
                    }
                  } catch (RuntimeException ignored) {
                  }
                  a.toast("연결된 곡이 없습니다");
                }
              });
        });
  }

  static String compact(String s) {
    if (s == null) return "";
    StringBuilder b = new StringBuilder();
    for (int i = 0; i < s.length(); i++)
      if (!Character.isWhitespace(s.charAt(i))) b.append(Character.toLowerCase(s.charAt(i)));
    return b.toString();
  }

  static String initials(String s) {
    StringBuilder out = new StringBuilder();
    for (char c : s.toCharArray())
      out.append(c >= '가' && c <= '힣' ? "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ".charAt((c - '가') / 588) : c);
    return out.toString();
  }

  static String directoryKey(Uri u) {
    String part = u.getLastPathSegment();
    if (part == null || !part.contains("/") || !"content".equals(u.getScheme())) return "";
    return u.getAuthority() + " · " + part.substring(0, part.lastIndexOf('/'));
  }

  void excluded() {
    Set<String> keys = new TreeSet<>();
    SharedPreferences pref = FolderSync.prefs(a);
    Set<String> ignored =
        new HashSet<>(pref.getStringSet("excludedFolders", Collections.emptySet()));
    keys.addAll(ignored);
    for (Track t : a.library.tracks)
      if (!t.tree.isEmpty()) {
        String name = directoryKey(Uri.parse(t.uri));
        if (!name.isEmpty()) keys.add(name);
      }
    String[] ids = keys.toArray(new String[0]);
    menu(
        "자동 동기화 제외 · 기존 음악 유지",
        keys.stream()
            .map(k -> (ignored.contains(k) ? "제외 중 · " : "동기화 · ") + k)
            .toArray(String[]::new),
        i -> {
          if (!ignored.remove(ids[i])) ignored.add(ids[i]);
          pref.edit().putStringSet("excludedFolders", ignored).apply();
          a.toast("다음 자동 동기화에 적용됩니다");
        });
  }

  List<Track> representatives(List<Track> input) {
    Map<String, Track> map = new LinkedHashMap<>();
    for (Track t : input) {
      String group = version(t);
      Track prior = map.get(group);
      String preferred = get("preferred." + group);
      if (prior == null
          || prior.missing && !t.missing
          || !t.missing
              && (preferred.equals(t.id)
                  || !preferred.equals(prior.id)
                      && (long) t.sampleRate * t.bitDepth
                          > (long) prior.sampleRate * prior.bitDepth)) map.put(group, t);
    }
    return new ArrayList<>(map.values());
  }

  static String folder(Track t) {
    if (t.mediaDocument.contains("/")) return t.mediaDocument.substring(0, t.mediaDocument.lastIndexOf('/'));
    String path = Uri.parse(t.uri).getLastPathSegment();
    if (path != null && path.contains("/")) return path.substring(0, path.lastIndexOf('/'));
    return Uri.decode(t.tree);
  }

  void browse() {
    String[] items =
        parts(
            "폴더|가수|앨범 아티스트|장르|작곡가|연도|태그|별점|최근 추가|최근 재생|즐겨찾기|가사 없음|표지 없음|가사 본문 검색|연결 끊김|파일 형식|등록한"
                + " 보관함|대표 버전만|자동 동기화 제외 폴더");
    menu(
        "보관함 탐색",
        items,
        i -> {
          List<Track> all = new ArrayList<>(a.library.tracks);
          if (i == 17) {
            preview("대표 버전", representatives(all));
            return;
          }
          if (i == 18) {
            excluded();
            return;
          }
          if (i == 9) {
            report(
                all,
                r -> {
                  all.removeIf(t -> r.get(t.id).last == 0);
                  all.sort(Comparator.comparingLong((Track t) -> r.get(t.id).last).reversed());
                  preview(items[i], all);
                });
            return;
          }
          if (i == 13) {
            a.prompt(
                items[i],
                "",
                v -> {
                  String q = compact(v);
                  if (q.isEmpty()) return;
                  a.searchIo.execute(
                      () -> {
                        all.removeIf(t -> !compact(t.lyrics).contains(q));
                        a.organizer.ui(() -> preview(v, all));
                      });
                });
            return;
          }
          if (i >= 8 && i <= 14) {
            if (i == 8) Collections.reverse(all);
            else
              all.removeIf(
                  t ->
                      switch (i) {
                        case 10 -> !t.favorite;
                        case 11 -> !LyricData.missing(t);
                        case 12 -> !t.art.isEmpty();
                        default -> !t.missing;
                      });
            preview(items[i], all);
            return;
          }
          Map<String, List<Track>> groups = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
          for (Track t : all) {
            String value =
                switch (i) {
                  case 0 -> folder(t);
                  case 1 -> t.artist;
                  case 2 -> t.albumArtist;
                  case 3 -> t.genre;
                  case 4 -> t.composer;
                  case 5 -> t.year;
                  case 6 -> t.tags;
                  case 7 -> "★ " + t.rating;
                  case 15 -> t.format;
                  default -> Uri.decode(t.tree);
                };
            for (String key :
                new LinkedHashSet<>(
                    Arrays.asList(i == 6 ? value.split(",") : new String[] {value})))
              groups
                  .computeIfAbsent(
                      key.trim().isEmpty() ? "미분류" : key.trim(), k -> new ArrayList<>())
                  .add(t);
          }
          String[] keys = groups.keySet().toArray(new String[0]);
          menu(items[i], keys, j -> preview(keys[j], groups.get(keys[j])));
        });
  }

  void report(List<Track> songs, Consumer<Listening.Report> done) {
    Listening.io.execute(
        () -> {
          try {
            Listening.Report r = Listening.read(a, songs, System.currentTimeMillis());
            a.organizer.ui(() -> done.accept(r));
          } catch (Exception e) {
            a.toast("청취 기록을 읽을 수 없습니다");
          }
        });
  }

  static String label(Track t) {
    return t.title + " · " + t.artist;
  }

  void preview(String name, List<Track> songs) {
    if (songs.isEmpty()) {
      a.toast("조건에 맞는 곡이 없습니다");
      return;
    }
    ListView list = new ListView(a);
    list.setAdapter(
        new ArrayAdapter<String>(
            a,
            android.R.layout.simple_list_item_1,
            songs.stream().map(Studio::label).toArray(String[]::new)));
    SheetDialog dialog =
        new SheetDialog.Builder(a)
            .setTitle(name + " · " + songs.size())
            .setFlexibleView(list)
            .setPositiveButton("전체 재생", (d, i) -> a.play(songs, 0))
            .setNeutralButton("목록 저장", (d, i) -> saveList(songs))
            .setNegativeButton("선택 편집", (d, i) -> select(songs))
            .show();
    list.setOnItemClickListener(
        (v, row, i, id) -> {
          dialog.dismiss();
          a.play(songs, i);
        });
  }

  void select(List<Track> source) {
    selectForPlaylist(source, null);
  }

  void selectForPlaylist(List<Track> source, String target) {
    List<Track> songs = new ArrayList<>(source);
    if (songs.isEmpty()) {
      a.toast("선택할 곡이 없습니다");
      return;
    }
    ListView list = new ListView(a);
    list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
    LinearLayout box = a.column();
    List<Integer> shown = new ArrayList<>();
    Set<Integer> picked = new HashSet<>();
    ArrayAdapter<String> adapter = new ArrayAdapter<>(a, android.R.layout.simple_list_item_multiple_choice);
    list.setAdapter(adapter);
    EditText filter = new EditText(a);
    filter.setHint(a.tr("곡, 가수, 앨범 검색"));
    filter.setSingleLine();
    KeyboardDismiss.done(filter);
    box.addView(filter);
    TextView bulk = a.button("", () -> {});
    box.addView(bulk);
    Runnable update = () -> bulk.setText(String.format(Locale.getDefault(), "%s  ·  %d / %d",
        a.tr(shown.isEmpty() ? "검색 결과 없음" : picked.containsAll(shown) ? "표시된 곡 선택 해제" : "표시된 곡 전체 선택"),
        picked.size(), songs.size()));
    Runnable refresh = () -> {
      String q = compact(filter.getText().toString());
      list.clearChoices();
      shown.clear();
      adapter.setNotifyOnChange(false);
      adapter.clear();
      for (int i = 0; i < songs.size(); i++) {
        Track song = songs.get(i);
        if (!q.isEmpty() && !song.searchText().contains(q)) continue;
        shown.add(i);
        adapter.add(label(song));
      }
      adapter.notifyDataSetChanged();
      bulk.setEnabled(!shown.isEmpty());
      bulk.setAlpha(shown.isEmpty() ? .6f : 1f);
      for (int i = 0; i < shown.size(); i++) if (picked.contains(shown.get(i))) list.setItemChecked(i, true);
      list.setSelection(0);
      update.run();
    };
    filter.addTextChangedListener(new android.text.TextWatcher() {
      public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      public void onTextChanged(CharSequence s, int start, int before, int count) { refresh.run(); }
      public void afterTextChanged(android.text.Editable s) {}
    });
    list.setOnItemClickListener((v, row, i, id) -> {
      if (list.isItemChecked(i)) picked.add(shown.get(i)); else picked.remove(shown.get(i));
      update.run();
    });
    bulk.setOnClickListener(v -> {
      boolean add = !picked.containsAll(shown);
      if (add) picked.addAll(shown); else picked.removeAll(shown);
      for (int i = 0; i < shown.size(); i++) list.setItemChecked(i, add);
      update.run();
    });
    refresh.run();
    box.setFocusableInTouchMode(true);
    box.requestFocus();
    box.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    new SheetDialog.Builder(a)
        .setTitle(target == null ? "여러 곡 선택" : target + " · 곡 선택")
        .setFlexibleView(box)
        .validate(() -> {
          if (!picked.isEmpty()) return true;
          a.toast("선택한 곡이 없습니다");
          return false;
        })
        .setPositiveButton(
            target == null ? "편집" : "선택한 곡 추가",
            (d, w) -> {
              List<Track> picks = new ArrayList<>();
              for (int i = 0; i < songs.size(); i++)
                if (picked.contains(i)) picks.add(songs.get(i));
              if (picks.isEmpty()) { a.toast("선택한 곡이 없습니다"); return; }
              if (target != null) {
                a.appendTracks(target, picks);
                return;
              }
              menu(
                  picks.size() + "곡",
                  parts(
                      "재생|새 목록 저장|목록 추가|목록에서 이 곡들 모두 제거|즐겨찾기|즐겨찾기 해제|태그 추가|공통 메타데이터 변경|한 곡에 한 버전만"
                          + " 목록 저장|선택한 곡의 가사 관리"),
                  j -> {
                    if(j==9){a.lyricTools.audit("선택 곡",picks);return;}
                    if (j == 7) {
                      form(
                          "빈 칸은 유지",
                          parts("아티스트|앨범|앨범 아티스트|연도|장르|작곡가"),
                          new String[] {"", "", "", "", "", ""},
                          v ->
                              confirm(
                                  "선택한 " + picks.size() + "곡에 적용",
                                  String.join(" · ", v),
                                  () -> {
                                    for (Track t : picks) {
                                      if (!v[0].isEmpty()) {
                                        t.artist = v[0];
                                        t.editedFields |= 2;
                                      }
                                      if (!v[1].isEmpty()) {
                                        t.album = v[1];
                                        t.editedFields |= 4;
                                      }
                                      if (!v[2].isEmpty()) {
                                        t.albumArtist = v[2];
                                        t.editedFields |= 8;
                                      }
                                      if (!v[3].isEmpty()) {
                                        t.year = v[3];
                                        t.editedFields |= 16;
                                      }
                                      if (!v[4].isEmpty()) {
                                        t.genre = v[4];
                                        t.editedFields |= 128;
                                      }
                                      if (!v[5].isEmpty()) {
                                        t.composer = v[5];
                                        t.editedFields |= 256;
                                      }
                                      t.invalidate();
                                    }
                                    changed();
                                  }));
                      return;
                    }
                    if (j == 8) {
                      saveList(representatives(picks));
                      return;
                    }
                    if (j == 0) a.play(picks, 0);
                    else if (j == 1) saveList(picks);
                    else if (j < 4)
                      pickList(
                          n -> {
                            List<String> ids = a.library.playlists.get(n);
                            if (j == 2) ids.addAll(ids(picks));
                            else ids.removeAll(new HashSet<>(ids(picks)));
                            changed();
                          });
                    else if (j < 6) {
                      for (Track t : picks) t.favorite = j == 4;
                      changed();
                    } else
                      a.prompt(
                          "분류 태그",
                          "",
                          v -> {
                            if (!v.isEmpty()) {
                              for (Track t : picks) {
                                t.tags = t.tags.isEmpty() ? v : t.tags + "," + v;
                                t.invalidate();
                              }
                              changed();
                            }
                          });
                  });
            })
        .setNegativeButton("취소", null)
        .show();
  }

  void changed() {
    a.library.save();
    a.render();
    a.toast("저장했습니다");
  }

  static ArrayList<String> ids(List<Track> songs) {
    ArrayList<String> ids = new ArrayList<>();
    for (Track t : songs) ids.add(t.id);
    return ids;
  }

  void pickList(Consumer<String> action) {
    String[] keys = a.library.playlists.keySet().toArray(new String[0]);
    menu("재생목록", keys, i -> action.accept(keys[i]));
  }

  void saveList(List<Track> songs) {
    if (songs.isEmpty()) {
      a.toast("저장할 곡이 없습니다");
      return;
    }
    newList(ids(songs), null);
  }

  void newList(ArrayList<String> songs, String rename) {
    a.prompt(
        "새 재생목록 이름",
        "",
        name -> {
          if (name.isEmpty() || a.library.playlists.containsKey(name)) {
            a.toast("다른 이름을 입력하세요");
            return;
          }
          if (rename != null) {
            a.library.playlists.remove(rename);
            if (a.playlistFilter.equals(rename)) a.playlistFilter = name;
          }
          a.library.playlists.put(name, songs);
          changed();
        });
  }

  void queue() {
    List<Track> songs = new ArrayList<>();
    if (a.player != null)
      for (int i = 0; i < a.player.getMediaItemCount(); i++) {
        Track t = a.library.find(a.player.getMediaItemAt(i).mediaId);
        if (t != null) songs.add(t);
      }
    if (songs.isEmpty()) { a.toast("대기열이 비어 있습니다"); return; }
    saveList(songs);
  }

  void manage(String name) {
    ArrayList<Track> songs = a.library.playlist(name);
    menu(
        name,
        parts("곡 목록 보기|이름 변경|복제|재생목록 합치기|순서 변경|중복 곡 제거"),
        i -> {
          switch (i) {
            case 0:
              preview(name, songs);
              break;
            case 1:
            case 2:
              newList(ids(songs), i == 1 ? name : null);
              break;
            case 3:
              pickList(
                  other -> {
                    songs.addAll(a.library.playlist(other));
                    saveList(songs);
                  });
              break;
            case 4:
              reorder(name, songs);
              break;
            case 5:
              confirm(
                  "중복 곡 제거",
                  "각 곡의 첫 번째 위치만 남깁니다",
                  () -> {
                    a.library.playlists.put(name, new ArrayList<>(new LinkedHashSet<>(ids(songs))));
                    changed();
                  });
              break;
          }
        });
  }

  void reorder(String name, ArrayList<Track> songs) {
    ListView list = new ListView(a);
    ArrayList<String> labels = new ArrayList<>();
    for (Track t : songs) labels.add("☰   " + label(t));
    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(a, android.R.layout.simple_list_item_1, labels);
    list.setAdapter(adapter);
    list.setOnItemLongClickListener(
        (v, row, i, id) ->
            row.startDragAndDrop(
                ClipData.newPlainText("order", ""), new View.DragShadowBuilder(row), i, 0));
    list.setOnDragListener(
        (v, e) -> {
          if (!(e.getLocalState() instanceof Integer)) return false;
          if (e.getAction() == DragEvent.ACTION_DRAG_LOCATION) {
            if (e.getY() < a.dp(40)) list.smoothScrollBy(-a.dp(60), 100);
            else if (e.getY() > v.getHeight() - a.dp(40)) list.smoothScrollBy(a.dp(60), 100);
          }
          if (e.getAction() == DragEvent.ACTION_DROP) {
            int from = (int) e.getLocalState(),
                to = list.pointToPosition((int) e.getX(), (int) e.getY());
            if (to >= 0 && from >= 0 && from < songs.size()) {
              songs.add(to, songs.remove(from));
              labels.add(to, labels.remove(from));
              adapter.notifyDataSetChanged();
            }
          }
          return true;
        });
    new SheetDialog.Builder(a)
        .setTitle("길게 눌러 순서 변경")
        .setFlexibleView(list)
        .setPositiveButton(
            "저장",
            (d, w) -> {
              a.library.playlists.put(name, ids(songs));
              changed();
            })
        .setNegativeButton("취소", null)
        .show();
  }

  void options() {
    LinearLayout box = a.column();
    toggle(box, "비공개 청취 · 통계 기록 중단", "private");
    toggle(box, "오류가 난 곡 자동 건너뛰기", "skipError");
    toggle(box, "취침 타이머 마지막 15초 페이드", "fade");
    box.addView(
        a.button(
            "곡 · 앨범 종료 시 정지",
            () ->
                menu(
                    "자동 정지",
                    parts("해제|곡 끝|앨범 끝"),
                    i -> {
                      put("stop", i == 0 ? "" : "" + i);
                      a.toast("적용했습니다");
                    })));
    new SheetDialog.Builder(a).setTitle("재생 설정").setView(box).setPositiveButton("닫기", null).show();
  }

  void backup() {
    menu(
        "앱 실행 시 하루 한 번 백업",
        parts("백업 폴더 지정|해제|지금 백업"),
        i -> {
          if (i == 0) a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 301);
          else if (i == 1) a.getSharedPreferences("backupTarget", 0).edit().clear().apply();
          else autoBackup(true);
        });
  }

  void autoBackup(boolean manual) {
    SharedPreferences target = a.getSharedPreferences("backupTarget", 0);
    String path = target.getString("uri", "");
    if (path.isEmpty()) {
      if (manual) a.toast("먼저 폴더를 지정하세요");
      return;
    }
    long now = System.currentTimeMillis();
    if (!manual && now - target.getLong("last", 0) < 86400000L) return;
    Library snap = a.library.snapshot();
    a.io.execute(
        () -> {
          try {
            Uri tree = Uri.parse(path);
            ContentResolver cr = a.getContentResolver();
            Uri root =
                android.provider.DocumentsContract.buildDocumentUriUsingTree(
                    tree, android.provider.DocumentsContract.getTreeDocumentId(tree));
            Uri dest =
                android.provider.DocumentsContract.createDocument(
                    cr, root, "application/zip", "CoolPlayer-" + now + ".zip");
            if (dest == null) throw new IOException();
            try (OutputStream out = cr.openOutputStream(dest)) {
              LibraryArchive.capture(a, snap).write(out);
            } catch (Exception e) {
              android.provider.DocumentsContract.deleteDocument(cr, dest);
              throw e;
            }
            if (path.equals(target.getString("uri", "")))
              target.edit().putLong("last", now).apply();
            if (manual) a.toast("백업을 저장했습니다");
          } catch (Exception e) {
            a.toast("백업 실패 · 폴더 권한과 여유 공간을 확인하세요");
          }
        });
  }

  Consumer<String> read;
  String output;

  void readText(Consumer<String> action) {
    read = action;
    a.startActivityForResult(
        new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*"),
        302);
  }

  void writeText(String name, String raw) {
    output = raw;
    a.startActivityForResult(
        new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(name.endsWith(".json") ? "application/json" : "text/plain")
            .putExtra(Intent.EXTRA_TITLE, name),
        303);
  }

  String batchIds, batchMode;

  File exportOffline;

  boolean result(int request, Uri uri, int flags) {
    if (request == 311) {
      if (uri != null) Melody.search(this, uri);
      return true;
    }
    if (request == 310 && android.os.Build.VERSION.SDK_INT >= 28) {
      if (uri != null) Vault.open(this, uri);
      return true;
    }
    if (request == 309) {
      File f = exportOffline;
      exportOffline = null;
      if (f == null || uri == null) {
        a.toast("저장할 파일을 다시 선택하세요");
        return true;
      }
      a.io.execute(
          () -> {
            try {
              if (!"content".equals(uri.getScheme())
                  || Library.catalog(a).byDocument(uri.toString()) != null) throw new IOException();
              MediaPanel.transfer(a, f, uri);
              a.organizer.ui(() -> a.handleFile(10, new Intent().setData(uri).setFlags(flags)));
            } catch (Exception e) {
              a.toast("음악 파일을 저장할 수 없습니다");
            }
          });
      return true;
    }
    if (request == 307 || request == 308) {
      rehearsal.result(request, uri);
      return true;
    }
    if (request == 304 && uri != null) {
      Concert.begin(this, uri, flags);
      return true;
    }
    if (request == 302 || request == 303) {
      String raw = output;
      Consumer<String> callback = read;
      output = null;
      read = null;
      if (uri == null) return true;
      if (request == 302 && callback == null || request == 303 && raw == null) {
        a.toast("파일을 다시 선택하세요");
        return true;
      }
      a.io.execute(
          () -> {
            try {
              if (request == 302) {
                try (InputStream in = a.getContentResolver().openInputStream(uri)) {
                  String value =
                      new String(
                          Library.readBytes(in, 2000000), java.nio.charset.StandardCharsets.UTF_8);
                  a.organizer.ui(() -> callback.accept(value));
                }
              } else {
                try (OutputStream out = a.getContentResolver().openOutputStream(uri, "wt")) {
                  out.write(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                a.toast("파일을 저장했습니다");
              }
            } catch (Exception e) {
              a.toast("파일을 처리할 수 없습니다");
            }
          });
      return true;
    }

    if (request == 301 && uri != null) {
      try {
        a.getContentResolver()
            .takePersistableUriPermission(
                uri,
                flags
                    & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
        a.getSharedPreferences("backupTarget", 0).edit().putString("uri", uri.toString()).apply();
        autoBackup(true);
      } catch (Exception e) {
        a.toast("폴더에 쓸 수 없습니다");
      }
      return true;
    }
    return false;
  }

  void swipe(View view) {
    GestureDetector detector =
        new GestureDetector(
            a,
            new GestureDetector.SimpleOnGestureListener() {
              public boolean onFling(
                  android.view.MotionEvent e1, android.view.MotionEvent e2, float vx, float vy) {
                if (e1 == null
                    || a.player == null
                    || Math.abs(vx) < Math.abs(vy)
                    || Math.abs(e1.getX() - e2.getX()) < a.dp(60)) return false;
                if (vx < 0) a.player.seekToNextMediaItem();
                else a.player.seekToPreviousMediaItem();
                return true;
              }
            });
    view.setOnTouchListener(
        (v, e) -> {
          if (detector.onTouchEvent(e)) {
            v.setPressed(false);
            v.cancelLongPress();
            return true;
          }
          return false;
        });
  }
}
