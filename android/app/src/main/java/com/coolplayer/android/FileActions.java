package com.coolplayer.android;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.session.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

final class FileActions {
  final MainActivity host;

  FileActions(MainActivity host) {
    this.host = host;
  }

  void confirmDeleteFile(Library.Track t) {
    confirmFiles(Collections.singleton(t.id), null);
  }

  void deletePlaylistFiles(String name) {
    confirmFiles(new HashSet<>(host.library.playlists.getOrDefault(name, new ArrayList<>())), name);
  }

  void confirmFiles(Set<String> ids, String playlist) {
    if (LibraryStore.get(host).failure != null) {
      host.showRecovery();
      return;
    }
    MusicFiles.Plan plan = new MusicFiles.Plan(host.library.tracks, ids);
    if (plan.targets.isEmpty()) {
      if (ids.isEmpty()) {
        host.toast("음악을 선택하세요");
        return;
      }
      host.toast("가상 곡이 연결된 원본은 삭제할 수 없습니다. 먼저 가상 곡을 보관함에서 제거하세요.");
      return;
    }
    host.io.execute(
        () -> {
          plan.describe(host);
          host.runOnUiThread(
              () -> {
                if (host.destroyed) return;
                SheetDialog.Builder confirm =
                    new SheetDialog.Builder(host)
                        .setTitle("원본 파일 삭제")
                        .setMessage(
                            (playlist == null ? "" : playlist + "\n")
                                + (plan.blocked > 0 ? host.tr("가상 곡과 연결된 원본은 제외됩니다.") + "\n" : "")
                                + String.join("\n\n", plan.labels)
                                + "\n\n"
                                + host.tr("음악 파일을 기기에서 삭제합니다. 앱에서 복구할 수 없습니다.")
                                + "\n"
                                + host.tr("다른 곡이 사용하는 가사 파일은 유지합니다."))
                        .setNegativeButton("취소", null)
                        .setPositiveButton(
                            "음악 파일만 삭제", (d, w) -> deleteFiles(plan, playlist, false));
                if (!plan.lyrics.isEmpty())
                  confirm.setNeutralButton(
                      "가사 파일도 삭제",
                      (d, w) -> {
                        ArrayList<String> files = new ArrayList<>();
                        for (String uri : plan.lyrics.values()) files.add(Uri.decode(uri));
                        new SheetDialog.Builder(host)
                            .setTitle("가사 파일도 삭제")
                            .setMessage(
                                host.tr("다음 가사 파일도 기기에서 삭제합니다. 앱에서 복구할 수 없습니다.")
                                    + "\n\n"
                                    + String.join("\n", files))
                            .setNegativeButton("취소", null)
                            .setPositiveButton(
                                "파일까지 삭제", (a, b) -> deleteFiles(plan, playlist, true))
                            .show();
                      });
                confirm.show();
              });
        });
  }

  void deleteFiles(MusicFiles.Plan plan, String playlist, boolean lyrics) {
    Context app = host.getApplicationContext();
    LibraryStore.writer.execute(
        () -> {
          MusicFiles.Outcome out = MusicFiles.delete(app, plan, lyrics);
          host.runOnUiThread(
              () -> {
                if (out.removed.isEmpty()) {
                  host.toast("파일을 삭제하지 못했습니다. 폴더를 다시 선택해 쓰기 권한을 허용해 주세요.");
                  return;
                }
                Library target = LibraryStore.get(app).editing();
                HashSet<String> removed = new HashSet<>();
                for (Library.Track t : target.tracks)
                  if (out.removed.contains(MusicFiles.key(t.uri))) removed.add(t.id);
                target.tracks.removeIf(t -> removed.contains(t.id));
                for (ArrayList<String> list : target.playlists.values()) list.removeAll(removed);
                if (playlist != null
                    && out.failed == 0
                    && target.playlists.getOrDefault(playlist, new ArrayList<>()).isEmpty())
                  target.playlists.remove(playlist);
                PlaybackService.removeDeleted(removed);
                LibraryStore.get(app).irreversible();
                target.save(
                    null,
                    ok -> {
                      if (!ok || host.destroyed) return;
                      host.toast(
                          out.failed == 0 ? "선택한 파일을 삭제했습니다" : "일부 파일을 삭제하지 못했습니다. 재생목록을 유지합니다.");
                    });
                if (!host.destroyed) {
                  if (playlist != null
                      && playlist.equals(host.playlistFilter)
                      && !target.playlists.containsKey(playlist)) host.playlistFilter = "";
                  host.render();
                }
              });
        });
  }

  void scanDuplicates() {
    new SheetDialog.Builder(host)
        .setTitle("곡 중복 정리")
        .setItems(new String[] {"파일 내용 일치 · SHA-256", "곡명 · 아티스트 · 길이 유사"}, (d, w) -> scan(w == 0))
        .show();
  }

  static String metadata(Library.Track t) {
    return (t.title.trim() + "\n" + t.artist.trim()).toLowerCase(Locale.ROOT)
        + "\n"
        + Math.round(t.duration / 1000.);
  }

  static void combine(Library lib, Library.Track keep, List<Library.Track> group) {
    Set<String> remove = new HashSet<>();
    for (Library.Track t : group) {
      if (t.id.equals(keep.id)) continue;
      remove.add(t.id);
      keep.favorite |= t.favorite;
      keep.merged += "," + t.id + t.merged;
      if (keep.art.isEmpty()) keep.art = t.art;
      if (keep.lyrics.isEmpty()) {
        keep.lyrics = t.lyrics;
        keep.lyricUri = t.lyricUri;
        LyricData.copyInfo(t, keep);
        keep.lyricSearchTitle = t.lyricSearchTitle;
      }
    }
    for (ArrayList<String> list : lib.playlists.values()) {
      boolean present = list.contains(keep.id);
      for (ListIterator<String> it = list.listIterator(); it.hasNext(); ) {
        if (!remove.contains(it.next())) continue;
        if (present) it.remove();
        else {
          it.set(keep.id);
          present = true;
        }
      }
    }
    lib.tracks.removeIf(t -> remove.contains(t.id));
    lib.reindex();
  }

  void choose(List<Library.Track> group, boolean exact) {
    String[] labels = new String[group.size()];
    for (int i = 0; i < labels.length; i++) {
      Library.Track t = group.get(i);
      labels[i] =
          t.title + " · " + t.format + " · " + Library.time(t.duration) + "\n" + Uri.decode(t.uri);
    }
    new SheetDialog.Builder(host)
        .setTitle("남길 곡 선택")
        .setMessage(exact ? "파일 내용이 같습니다." : "곡 정보가 비슷합니다. 녹음이나 음질이 다를 수 있습니다.")
        .setItems(
            labels,
            (d, w) -> {
              Library.Track keep = group.get(w);
              new SheetDialog.Builder(host)
                  .setTitle(String.format(host.tr("%s 유지"), keep.title))
                  .setMessage(
                      "나머지 항목만 보관함에서 제거합니다. 재생목록과 즐겨찾기는 합치고 빈 가사·표지를 채웁니다. 청취 이력을 합칩니다. 서로 다른 편집"
                          + " 내용은 합쳐지지 않습니다. 원본 파일은 유지됩니다.")
                  .setNegativeButton("취소", null)
                  .setPositiveButton(
                      "보관함에서 합치기",
                      (dd, ww) -> {
                        for (Library.Track t : group)
                          if (host.library.find(t.id) != t) {
                            host.toast("보관함이 바뀌었습니다. 다시 검색하세요.");
                            return;
                          }
                        Set<String> removed = new HashSet<>();
                        for (Library.Track t : group)
                          if (t != keep) {
                            removed.add(t.id);
                            FolderSync.exclude(host, t, true);
                          }
                        combine(host.library, keep, group);
                        PlaybackService.removeDeleted(removed);
                        host.library.save();
                        host.render();
                        host.toast("정리했습니다. 설정에서 마지막 변경을 취소할 수 있습니다.");
                      })
                  .show();
            })
        .show();
  }

  void scan(boolean exact) {
    android.widget.ProgressBar spinner = new android.widget.ProgressBar(host);
    SheetDialog loading =
        new SheetDialog.Builder(host)
            .setTitle("곡 중복 정리")
            .setMessage(exact ? "같은 파일 내용을 가진 곡을 찾고 있습니다. 자동으로 삭제하지 않습니다." : "곡 정보를 비교하고 있습니다.")
            .setView(spinner)
            .show();
    java.util.concurrent.atomic.AtomicBoolean cancelled =
        new java.util.concurrent.atomic.AtomicBoolean(false);
    loading.setOnCancelListener(d -> cancelled.set(true));
    ArrayList<Library.Track> snapshot = new ArrayList<>(host.library.tracks);
    host.io.execute(
        () -> {
          java.util.LinkedHashMap<String, ArrayList<Library.Track>> groups =
              new java.util.LinkedHashMap<>();
          int unreadable = 0;
          Set<String> documents = new HashSet<>(), physical = new HashSet<>();
          for (Library.Track track : snapshot) {
            if (cancelled.get() || host.destroyed) return;
            if (track.clip() || !documents.add(MusicFiles.key(track.uri))) continue;
            String fileId =
                exact ? MusicFiles.fileId(host.getContentResolver(), Uri.parse(track.uri)) : null;
            if (fileId != null && !physical.add(fileId)) continue;
            try {
              String key =
                  exact ? FolderSync.hash(host, Uri.parse(track.uri), cancelled) : metadata(track);
              ArrayList<Library.Track> group = groups.computeIfAbsent(key, k -> new ArrayList<>());
              boolean sameUri = false;
              for (Library.Track existing : group)
                if (existing.uri.equals(track.uri)) sameUri = true;
              if (!sameUri) group.add(track);
            } catch (Exception e) {
              unreadable++;
            }
          }
          ArrayList<ArrayList<Library.Track>> duplicates = new ArrayList<>();
          for (ArrayList<Library.Track> group : groups.values())
            if (group.size() > 1) duplicates.add(group);
          final int skipped = unreadable;
          host.runOnUiThread(
              () -> {
                if (cancelled.get() || host.destroyed) return;
                loading.dismiss();
                if (duplicates.isEmpty()) {
                  new SheetDialog.Builder(host)
                      .setTitle("곡 중복 정리")
                      .setMessage(
                          host.tr("일치하는 중복 후보가 없습니다.")
                              + (skipped > 0
                                  ? "\n" + skipped + " " + host.tr("개 파일을 읽지 못했습니다")
                                  : ""))
                      .show();
                  return;
                }
                String[] labels = new String[duplicates.size()];
                for (int i = 0; i < labels.length; i++)
                  labels[i] = duplicates.get(i).get(0).title + " · " + duplicates.get(i).size();
                new SheetDialog.Builder(host)
                    .setTitle("곡 중복 정리")
                    .setMessage(exact ? "동일한 파일을 선택해 정리하세요." : "정보가 비슷한 곡을 직접 확인하세요.")
                    .setNavigationItems(
                        labels,
                        (d, index) -> {
                          ArrayList<Library.Track> group = duplicates.get(index);
                          if (!exact) {
                            choose(group, false);
                            return;
                          }
                          String[] files = new String[group.size()];
                          for (int i = 0; i < files.length; i++)
                            files[i] = group.get(i).title + "\n" + Uri.decode(group.get(i).uri);
                          new SheetDialog.Builder(host)
                              .setTitle("중복 파일 정리")
                              .setItems(
                                  new String[] {"보관함만 합치기 · 원본 유지", "원본 파일 삭제 선택"},
                                  (d2, w2) -> {
                                    if (w2 == 0) {
                                      choose(group, true);
                                      return;
                                    }
                                    new SheetDialog.Builder(host)
                                        .setTitle("삭제할 파일 선택")
                                        .setItems(
                                            files,
                                            (dd, selected) ->
                                                confirmDeleteFile(group.get(selected)))
                                        .show();
                                  })
                              .show();
                        })
                    .show();
              });
        });
  }
}
