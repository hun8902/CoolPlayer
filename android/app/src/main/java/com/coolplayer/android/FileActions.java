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

  void scanDuplicates() { scan(); }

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
          t.title + " · " + t.format + " · " + Library.time(t.duration) + "\n" + TrackDetails.place(t);
    }
    SheetDialog.Builder sheet = new SheetDialog.Builder(host)
        .setTitle("남길 곡 선택")
        .setIcons(marks(group.size()))
        .setMessage(exact ? "똑같은 파일입니다. 남길 곡을 고르면 나머지는 보관함에서만 빠집니다."
            : "제목, 가수, 길이가 같습니다. 녹음이나 음질이 다를 수 있으니 들어 보고 남길 곡을 고르세요.")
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
            });
    if (exact) sheet.setNeutralButton("원본 파일까지 삭제", (d, w) -> new SheetDialog.Builder(host)
        .setTitle("삭제할 파일 선택").setIcons(marks(group.size()))
        .setItems(labels, (dd, selected) -> confirmDeleteFile(group.get(selected))).show());
    sheet.show();
  }

  private static String[] marks(int n) {
    String[] out = new String[n];
    Arrays.fill(out, "music");
    return out;
  }

  private static long size(MainActivity host, Uri uri) {
    try (android.content.res.AssetFileDescriptor file = host.getContentResolver().openAssetFileDescriptor(uri, "r")) {
      return file == null ? -1 : file.getLength();
    } catch (Exception e) {
      return -1;
    }
  }

  /** Identical files and songs that only look the same are found together, and nothing is changed. */
  void scan() {
    SheetDialog loading = SheetDialog.loading(host, "중복 곡 정리", "같은 파일과 비슷한 곡을 함께 찾고 있습니다");
    java.util.concurrent.atomic.AtomicBoolean cancelled =
        new java.util.concurrent.atomic.AtomicBoolean(false);
    loading.setOnCancelListener(d -> cancelled.set(true));
    ArrayList<Library.Track> snapshot = new ArrayList<>(host.library.tracks);
    host.io.execute(
        () -> {
          LinkedHashMap<String, ArrayList<Library.Track>> similar = new LinkedHashMap<>();
          LinkedHashMap<Long, ArrayList<Library.Track>> sizes = new LinkedHashMap<>();
          int unreadable = 0;
          Set<String> documents = new HashSet<>(), physical = new HashSet<>();
          for (Library.Track track : snapshot) {
            if (cancelled.get() || host.destroyed) return;
            if (track.clip() || !documents.add(MusicFiles.key(track.uri))) continue;
            similar.computeIfAbsent(metadata(track), k -> new ArrayList<>()).add(track);
            String fileId = MusicFiles.fileId(host.getContentResolver(), Uri.parse(track.uri));
            if (fileId != null && !physical.add(fileId)) continue;
            sizes.computeIfAbsent(size(host, Uri.parse(track.uri)), k -> new ArrayList<>()).add(track);
          }
          // Only files of the same length can be the same, so few have to be read through.
          LinkedHashMap<String, ArrayList<Library.Track>> same = new LinkedHashMap<>();
          for (Map.Entry<Long, ArrayList<Library.Track>> e : sizes.entrySet()) {
            if (e.getKey() >= 0 && e.getValue().size() < 2) continue;
            for (Library.Track track : e.getValue())
              try {
                same.computeIfAbsent(FolderSync.hash(host, Uri.parse(track.uri), cancelled), k -> new ArrayList<>()).add(track);
              } catch (Exception failure) {
                if (cancelled.get()) return;
                unreadable++;
              }
          }
          ArrayList<ArrayList<Library.Track>> exact = new ArrayList<>(same.values()), alike = new ArrayList<>(similar.values());
          exact.removeIf(group -> group.size() < 2);
          alike.removeIf(group -> group.size() < 2 || exact.stream().anyMatch(files -> files.containsAll(group)));
          int skipped = unreadable;
          host.runOnUiThread(() -> {
            if (cancelled.get() || host.destroyed) return;
            loading.dismiss();
            found(exact, alike, skipped);
          });
        });
  }

  private void found(List<ArrayList<Library.Track>> exact, List<ArrayList<Library.Track>> alike, int skipped) {
    Panel panel = new Panel(host, "중복 곡 정리");
    if (exact.isEmpty() && alike.isEmpty()) panel.note("중복된 곡이 없습니다.");
    else panel.note("정리할 곡을 누르세요. 고르기 전에는 아무것도 지우지 않습니다.");
    list(panel, "똑같은 파일", exact, true);
    list(panel, "제목, 가수, 길이가 같은 곡", alike, false);
    if (skipped > 0) panel.note(String.format(host.tr("%d개 파일을 읽지 못했습니다"), skipped));
    panel.show();
  }

  private void list(Panel panel, String title, List<ArrayList<Library.Track>> groups, boolean exact) {
    if (groups.isEmpty()) return;
    panel.section(title);
    LinearLayout card = host.pages.card();
    for (ArrayList<Library.Track> group : groups)
      host.pages.row(card, exact ? "sort" : "music", group.get(0).title,
          group.get(0).artist + " · " + String.format(host.tr("%d곡"), group.size()), host.accent, () -> {
            panel.dismiss();
            choose(group, exact);
          });
    panel.view(card);
  }
}
