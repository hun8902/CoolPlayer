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
    confirm(title, message, title.endsWith("삭제") ? "삭제" : "적용", yes);
  }

  /** The button says what will happen, not just that something will. */
  void confirm(String title, String message, String button, Runnable yes) {
    new SheetDialog.Builder(a)
        .setTitle(title)
        .setMessage(message)
        .setPositiveButton(button, (d, i) -> yes.run())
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
        .setPositiveButton("저장", (d, w) -> save.accept(result))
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
                "5초 이상 흥얼거린 녹음을 고르세요. 처음 찾을 때는 곡마다 앞부분을 들어 봐야 해서 오래 걸리고, 다음부터는 금방 끝납니다.",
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
          for (String k : parts("artback|disc|accent")) put(k, "");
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
    SheetDialog dialog =
        new SheetDialog.Builder(a)
            .setTitle("화면 꾸미기")
            .setView(box)
            .setPositiveButton("완료", null)
            .show();
    dialog.setOnDismissListener(d -> a.render());
  }

  void track(Track t) { SongTools.show(this, t); }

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
    if (a.player == null || PlayQueue.player() == null) return;
    PlayQueue.jump(PlayQueue.player(), t.media(), pos);
  }

  /** Remembers this moment of the song being heard. */
  void mark(Track t) {
    if (a.player == null || a.current() != t) return;
    long pos = Math.max(0, a.player.getCurrentPosition());
    a.prompt("북마크 이름", t.title + " · " + Library.time(pos), name -> {
      put("mark." + t.id + "." + pos, name.isEmpty() ? t.title : name);
      a.toast("북마크를 저장했습니다. 도구 모음에서 다시 들을 수 있습니다.");
    });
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
            .map(k -> a.tr(ignored.contains(k) ? "제외 중" : "동기화") + " · " + k)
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
            .setTitle(a.tr(name) + " · " + songs.size())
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

  /** Picks songs in the list itself. A list that is not on screen is shown first. */
  void select(List<Track> source) {
    if (source.isEmpty()) {
      a.toast("선택할 곡이 없습니다");
      return;
    }
    if (source == a.library.tracks) {
      a.now = a.fullLyrics = a.pages.inTools = a.pages.inLyrics = false;
      a.tab = "곡";
      a.query = a.albumFilter = a.playlistFilter = "";
      a.browser.kind = SongBrowser.SONGS;
      a.selection.begin(null);
    } else if (source == a.visible && a.list != null) {
      a.now = a.fullLyrics = a.pages.inTools = a.pages.inLyrics = false;
      a.selection.begin(null);
    } else selectForPlaylist(source, null);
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
        .setTitle(target == null ? "여러 곡 선택" : target + " · " + a.tr("곡 선택"))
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
              act(picks, "");
            })
        .setNegativeButton("취소", null)
        .show();
  }

  /** What can be done to several songs at once. */
  void act(List<Track> picks, String fromList) {
    Runnable done = a.selection::end;
    MainActivity.Actions menu = a.new Actions();
    menu.section("재생");
    menu.item("play", "선택한 곡 재생", () -> { done.run(); a.play(picks, 0); });
    menu.item("shuffle", "섞어서 재생", () -> { done.run(); a.queuePanel.shuffle(picks); });
    menu.section("분류");
    boolean every = true;
    for (Track t : picks) every &= t.favorite;
    boolean favorite = !every;
    menu.item("heart", favorite ? "즐겨찾기에 추가" : "즐겨찾기에서 빼기", () -> {
      List<Track> changed = new ArrayList<>();
      for (Track t : picks) if (t.favorite != favorite) { t.favorite = favorite; changed.add(t); }
      a.library.save();
      done.run();
      a.render();
      a.undo.show(String.format(a.tr("%d곡"), changed.size()) + " · " + a.tr(favorite ? "즐겨찾기에 추가했습니다" : "즐겨찾기에서 뺐습니다"), () -> {
        for (Track t : changed) t.favorite = !favorite;
        a.library.save();
        a.render();
      });
    });
    menu.item("playlist", "새 재생목록으로 저장", () -> saveList(picks));
    menu.item("bookmark", "분류 태그 추가", () -> tag(picks));
    menu.section("정보와 가사");
    menu.item("edit", "곡 정보 한꺼번에 바꾸기", () -> editMany(picks));
    menu.item("lyrics", "빠진 가사 찾기", () -> { done.run(); a.lyricTools.offer(picks, LyricJob.FILL); });
    menu.item("lyrics", "선택한 곡의 가사 관리", () -> { done.run(); a.lyricTools.audit("선택한 곡", picks); });
    menu.item("music", "빠진 장르 채우기", () -> { done.run(); SoundTags.fill(this, picks); });
    menu.section("파일과 보관함");
    menu.item("export", "음악 파일 공유", () -> { done.run(); ShareFiles.songs(a, picks); });
    menu.item("edit", "원본 파일에 정보 저장", () -> { done.run(); TagEditor.open(a, picks); });
    menu.item("download", "파일로 변환해 저장", () -> { done.run(); a.media.export(picks); });
    if (android.os.Build.VERSION.SDK_INT >= 28) menu.item("lock", "비공개 보관함에 넣기", () -> { done.run(); Vault.add(this, picks); });
    if (!fromList.isEmpty()) menu.item("remove", "이 재생목록에서 빼기", () -> {
      Set<String> ids = new HashSet<>(ids(picks));
      LibraryUndo.run(a, String.format(a.tr("%d곡을 목록에서 뺐습니다"), picks.size()), () -> {
        List<String> list = a.library.playlists.get(fromList);
        if (list != null) list.removeIf(ids::contains);
      });
      done.run();
    });
    menu.item("remove", "보관함에서 제거", () -> { LibraryUndo.remove(a, picks); done.run(); });
    menu.grid(String.format(a.tr("%d곡"), picks.size()));
  }

  private void tag(List<Track> picks) {
    Panel panel = new Panel(a, "분류 태그 추가");
    panel.note("‘운동’, ‘비 오는 날’처럼 직접 정한 이름을 곡에 붙입니다. 여러 개는 쉼표로 나눕니다.");
    Panel.Field name = panel.text("태그", "").rule(v -> v.isEmpty() ? "태그를 입력해 주세요" : null);
    panel.show("추가", () -> {
      for (Track t : picks) {
        LinkedHashSet<String> tags = new LinkedHashSet<>();
        for (String old : (t.tags + "," + name.text()).split(",")) if (!old.trim().isEmpty()) tags.add(old.trim());
        t.tags = String.join(",", tags);
        t.invalidate();
      }
      a.selection.end();
      changed();
      return null;
    });
  }

  private static final String[] SHARED = {"가수", "앨범", "앨범 가수", "연도", "장르", "작곡가"};
  private static final int[] SHARED_BITS = {2, 4, 8, 16, 128, 256};

  static String shared(Track t, int field) {
    return field == 0 ? t.artist : field == 1 ? t.album : field == 2 ? t.albumArtist : field == 3 ? t.year
        : field == 4 ? t.genre : t.composer;
  }

  static void shared(Track t, int field, String value) {
    if (field == 0) t.artist = value;
    else if (field == 1) t.album = value;
    else if (field == 2) t.albumArtist = value;
    else if (field == 3) t.year = value;
    else if (field == 4) t.genre = value;
    else t.composer = value;
    t.editedFields |= SHARED_BITS[field];
    t.invalidate();
  }

  private void editMany(List<Track> picks) {
    Panel panel = new Panel(a, String.format(a.tr("%d곡의 정보 바꾸기"), picks.size()));
    panel.note("바꿀 칸만 고치세요. 곡마다 다른 항목은 비어 있으며, 비워 두면 그대로 둡니다.");
    Panel.Field[] fields = new Panel.Field[SHARED.length];
    String[] before = new String[SHARED.length];
    for (int i = 0; i < fields.length; i++) {
      int field = i;
      String value = shared(picks.get(0), i);
      boolean same = picks.stream().allMatch(t -> shared(t, field).equals(value));
      before[i] = same ? value : "";
      fields[i] = panel.text(SHARED[i], before[i]);
      if (!same) fields[i].hint("곡마다 다름");
    }
    boolean[] file = {false};
    panel.space(8);
    panel.toggle("원본 파일에도 저장", false, on -> file[0] = on);
    panel.show("저장", () -> {
      List<Track> old = new ArrayList<>();
      for (Track t : picks) old.add(t.copy());
      int changes = 0;
      for (int i = 0; i < fields.length; i++) {
        String value = fields[i].text();
        if (value.isEmpty() || value.equals(before[i])) continue;
        changes++;
        for (Track t : picks) shared(t, i, value);
      }
      if (changes == 0) return "바꾼 내용이 없습니다";
      a.library.save();
      a.selection.end();
      a.render();
      a.undo.show(String.format(a.tr("%d곡의 정보를 바꿨습니다"), picks.size()), () -> {
        for (Track o : old) {
          Track t = a.library.find(o.id);
          if (t == null) continue;
          for (int i = 0; i < SHARED.length; i++) shared(t, i, shared(o, i));
          t.editedFields = o.editedFields;
        }
        a.library.save();
        a.render();
      });
      if (file[0]) TagEditor.open(a, picks);
      return null;
    });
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
        rename == null ? "새 재생목록 이름" : "재생목록 이름 변경",
        rename == null ? "" : rename,
        name -> {
          if (name.equals(rename)) return;
          if (name.isEmpty() || a.library.playlists.containsKey(name)) {
            a.toast(name.isEmpty() ? "이름을 입력해 주세요" : "같은 이름의 재생목록이 이미 있습니다");
            return;
          }
          if (rename != null) {
            a.library.rename(rename, name);
            if (a.playlistFilter.equals(rename)) a.playlistFilter = name;
          } else a.library.playlists.put(name, songs);
          changed();
        });
  }

  void queue() {
    List<Track> songs = a.queuePanel.songs();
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
    ReorderList list = new ReorderList(a);
    BaseAdapter rows = new BaseAdapter() {
      public int getCount() { return songs.size(); }
      public Track getItem(int i) { return songs.get(i); }
      public long getItemId(int i) { return i; }
      public android.view.View getView(int i, android.view.View old, android.view.ViewGroup parent) {
        Track t = songs.get(i);
        LinearLayout row = a.row();
        row.setPadding(a.dp(8), a.dp(4), 0, a.dp(4));
        ImageView art = new ImageView(a);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackground(a.shape(a.card, 9));
        art.setClipToOutline(true);
        a.artwork(art, t);
        row.addView(art, new LinearLayout.LayoutParams(a.dp(42), a.dp(42)));
        LinearLayout labels = a.column();
        labels.setPadding(a.dp(12), 0, a.dp(4), 0);
        for (String line : new String[] {t.title, t.artist}) {
          TextView v = a.text(line, labels.getChildCount() == 0 ? 15 : 12, labels.getChildCount() == 0 ? a.ink : a.muted);
          v.setSingleLine();
          v.setEllipsize(android.text.TextUtils.TruncateAt.END);
          labels.addView(v);
        }
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        row.setFocusable(true);
        list.handle(row, i, songs.size(), t.title);
        return row;
      }
    };
    list.setAdapter(rows);
    list.moves = new ReorderList.Moves() {
      public void swap(int from, int to) {
        songs.add(to, songs.remove(from));
        rows.notifyDataSetChanged();
      }
      public void drop(int from, int to) {}
    };
    new SheetDialog.Builder(a)
        .setTitle("순서 변경")
        .setMessage("오른쪽 손잡이를 끌어 옮기세요.")
        .setFlexibleView(list)
        .setPositiveButton("저장", (d, w) ->
            LibraryUndo.run(a, "순서를 바꿨습니다", () -> a.library.playlists.put(name, ids(songs))))
        .setNegativeButton("취소", null)
        .show();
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

  File exportOffline;

  boolean result(int request, Uri uri, int flags) {
    if (request == 311) {
      if (uri != null) Melody.search(this, uri);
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
                  String value = TagFile.words(Library.readBytes(in, 2000000));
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

    if (request == BackupPanel.FOLDER) {
      try {
        a.backup.picked(uri);
      } catch (SecurityException e) {
        a.toast("이 폴더에는 저장할 수 없습니다. 다른 폴더를 골라 주세요.");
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
