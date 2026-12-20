package com.coolplayer.android;

import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import com.coolplayer.android.Library.Track;
import java.util.*;

/** All operations here modify library references only, never the source documents. */
final class LibraryCleanup {
  final MainActivity a;

  LibraryCleanup(MainActivity a) { this.a = a; }

  void menu() {
    new SheetDialog.Builder(a).setTitle("보관함 정리")
        .setNavigationItems(new String[]{"폴더별로 제거", "연결 끊긴 파일 찾기", "앨범별로 제거", "폴더 자동 동기화"},
            (d,w) -> {
              if (w == 0) folders();
              if (w == 1) a.organizer.check();
              if (w == 2) albums();
              if (w == 3) a.organizer.folders();
            }).show();
  }

  void albums() {
    Map<String,Integer> counts = new TreeMap<>();
    for (Track t : a.library.tracks) counts.merge(t.albumLabel(), 1, Integer::sum);
    List<String> names = new ArrayList<>(counts.keySet());
    String[] labels = names.stream().map(name -> name + " · " + counts.get(name) + "곡").toArray(String[]::new);
    a.studio.menu("제거할 앨범 선택", labels, i -> album(names.get(i)));
  }

  void album(String name) {
    ArrayList<Track> tracks = new ArrayList<>();
    for (Track t : a.library.tracks) if (t.albumLabel().equals(name)) tracks.add(t);
    confirm("앨범 제거", name, tracks);
  }

  static String folder(Track t) {
    Uri uri = Uri.parse(t.uri);
    if (!"content".equals(uri.getScheme())) return "";
    String label = Studio.folder(t);
    if (label.isEmpty()) return "";
    if (label.startsWith("content://")) {
      try { label = DocumentsContract.getTreeDocumentId(Uri.parse(t.tree)); }
      catch (RuntimeException unavailable) { return ""; }
    }
    if (t.mediaDocument.isEmpty() && !"com.android.externalstorage.documents".equals(uri.getAuthority()))
      return uri.getAuthority() + " · " + label;
    return label;
  }

  static Map<String,List<Track>> groups(List<Track> tracks) {
    Map<String,List<Track>> map = new TreeMap<>();
    for (Track t : tracks) {
      String name = folder(t);
      if (name.isEmpty()) continue;
      while (true) {
        map.computeIfAbsent(name, k -> new ArrayList<>()).add(t);
        int end = name.lastIndexOf('/');
        if (end <= 0 || name.substring(0, end).endsWith(":")) break;
        name = name.substring(0, end);
      }
    }
    return map;
  }

  void folders() {
    Map<String,List<Track>> groups = groups(a.library.tracks);
    if (groups.isEmpty()) { a.toast("경로를 확인할 수 있는 폴더가 없습니다"); return; }
    List<String> names = new ArrayList<>(groups.keySet());
    String[] options = names.stream()
        .map(n -> n.replaceFirst("^primary:", "내장 저장공간 / ") + " · " + groups.get(n).size() + "개")
        .toArray(String[]::new);
    new SheetDialog.Builder(a).setTitle("폴더별로 제거")
        .setMessage("하위 폴더를 포함한 개수입니다. 기기의 파일과 폴더는 그대로 둡니다.")
        .setNavigationItems(options, (d,w) -> {
          String name = names.get(w);
          confirm("폴더에서 가져온 곡 제거", name.replaceFirst("^primary:", "내장 저장공간 / "), groups.get(name));
        }).show();
  }

  void confirm(String title, String name, List<Track> selected) {
    if (selected.isEmpty()) { a.toast("제거할 항목이 없습니다"); return; }
    Map<String,String> keys = new LinkedHashMap<>();
    for (Track t : selected) keys.put(t.id, t.uri);
    int playlists = 0;
    for (List<String> ids : a.library.playlists.values())
      if (!Collections.disjoint(ids, keys.keySet())) playlists++;
    String message = name + "\n\n보관함과 재생 대기열에서 " + keys.size() + "개를 제거합니다."
        + (playlists == 0 ? "" : " 재생목록 " + playlists + "개에서도 빠집니다.")
        + "\n원본 파일과 폴더는 삭제하지 않습니다.";
    new SheetDialog.Builder(a).setTitle(title).setMessage(message)
        .setNegativeButton("돌아가기", null)
        .setPositiveButton("보관함에서 제거", (d,w) -> remove(keys)).show();
  }

  static Set<String> detach(Library lib, Map<String,String> expected) {
    Set<String> removed = new HashSet<>();
    for (Track t : lib.tracks) if (t.uri.equals(expected.get(t.id))) removed.add(t.id);
    lib.tracks.removeIf(t -> removed.contains(t.id));
    for (List<String> list : lib.playlists.values()) list.removeAll(removed);
    lib.reindex();
    return removed;
  }

  void remove(Map<String,String> expected) {
    if (LibraryStore.get(a).failure != null) { a.showRecovery(); return; }
    List<Track> originals = new ArrayList<>();
    for (Track t : a.library.tracks)
      if (!t.clip() && t.uri.equals(expected.get(t.id))) originals.add(t);
    Set<String> removed = detach(a.library, expected);
    if (removed.isEmpty()) { a.toast("목록이 변경되었습니다. 다시 확인해 주세요."); return; }
    SharedPreferences.Editor editor = FolderSync.prefs(a).edit();
    for (Track t : originals) {
      editor.putBoolean("skip:" + MusicFiles.key(t.uri), true);
      if (!t.mediaDocument.isEmpty()) editor.putBoolean("skip:" + t.documentKey(), true);
    }
    editor.apply();
    PlaybackService.removeDeleted(removed);
    a.library.save(null, ok -> {
      if (!a.destroyed) a.toast(ok ? removed.size() + "개 제거 · 설정에서 되돌릴 수 있습니다" : "보관함 저장 실패");
    });
    a.albumFilter = a.query = "";
    a.render();
  }
}
