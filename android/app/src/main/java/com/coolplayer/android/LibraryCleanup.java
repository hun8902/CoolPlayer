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
    new SheetDialog.Builder(a).setTitle("보관함 정리").setIcons("search", "repeat", "folder", "album")
        .setNavigationItems(new String[]{"연결 끊긴 파일 찾기", "폴더 자동 동기화", "폴더별로 제거", "앨범별로 제거"},
            (d,w) -> {
              if (w == 0) a.organizer.check();
              if (w == 1) a.organizer.folders();
              if (w == 2) folders();
              if (w == 3) albums();
            }).show();
  }

  void albums() {
    Map<String,List<Track>> albums = a.library.albums();
    List<String> names = new ArrayList<>(albums.keySet());
    String[] labels = names.stream().map(name -> name + " · " + String.format(a.tr("%d곡"), albums.get(name).size())).toArray(String[]::new);
    a.studio.menu("제거할 앨범 선택", labels, i -> album(names.get(i)));
  }

  void album(String name) {
    ArrayList<Track> tracks = new ArrayList<>();
    a.library.shelve();
    for (Track t : a.library.tracks) if (t.albumLabel().equals(name)) tracks.add(t);
    confirm("앨범 제거", SongOrder.shown(a, name), tracks);
  }

  static String folder(Track t) {
    Uri uri = Uri.parse(t.uri);
    if (!"content".equals(uri.getScheme())) return t.mediaDocument.isEmpty() ? "" : Studio.folder(t);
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
        .map(n -> n.replaceFirst("^primary:", a.tr("내장 저장공간 / ")) + " · " + String.format(a.tr("%d개"), groups.get(n).size()))
        .toArray(String[]::new);
    new SheetDialog.Builder(a).setTitle("폴더별로 제거")
        .setMessage("하위 폴더의 곡도 포함됩니다. 보관함에서만 빠지고 원본은 남습니다.")
        .setNavigationItems(options, (d,w) -> {
          String name = names.get(w);
          confirm("폴더에서 가져온 곡 제거", name.replaceFirst("^primary:", a.tr("내장 저장공간 / ")), groups.get(name));
        }).show();
  }

  void confirm(String title, String name, List<Track> selected) {
    if (selected.isEmpty()) { a.toast("제거할 항목이 없습니다"); return; }
    Map<String,String> keys = new LinkedHashMap<>();
    for (Track t : selected) keys.put(t.id, t.uri);
    int playlists = 0;
    for (List<String> ids : a.library.playlists.values())
      if (!Collections.disjoint(ids, keys.keySet())) playlists++;
    String message = name + "\n\n" + String.format(a.tr("보관함과 대기열에서 %d개를 제거합니다."), keys.size())
        + (playlists == 0 ? "" : " " + String.format(a.tr("재생목록 %d개에서도 빠집니다."), playlists))
        + "\n" + a.tr("원본 파일과 폴더는 삭제하지 않습니다.");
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
    List<Track> songs = new ArrayList<>();
    for (Track t : a.library.tracks) if (t.uri.equals(expected.get(t.id))) songs.add(t);
    if (songs.isEmpty()) { a.toast("목록이 변경되었습니다. 다시 확인해 주세요."); return; }
    a.albumFilter = a.query = "";
    LibraryUndo.remove(a, songs);
  }
}
