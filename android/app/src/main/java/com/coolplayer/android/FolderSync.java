package com.coolplayer.android;

import android.app.job.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Scans are read-only. Reconcile only complete trees, against the latest editor on main. */
public final class FolderSync extends JobService {
  static final int ID = 17001;
  static final Handler main = new Handler(Looper.getMainLooper());
  static final ExecutorService io = Executors.newSingleThreadExecutor();
  static final AtomicBoolean busy = new AtomicBoolean();

  static SharedPreferences prefs(Context c) {
    return c.getSharedPreferences("sync", 0);
  }

  static Set<String> trees(Context c) {
    return new LinkedHashSet<>(prefs(c).getStringSet("trees", Collections.emptySet()));
  }

  static void register(Context c, String raw, boolean add) {
    Set<String> roots = trees(c);
    if (add) roots.add(raw);
    else roots.remove(raw);
    prefs(c).edit().putStringSet("trees", roots).apply();
    schedule(c);
  }

  static void schedule(Context c) {
    JobScheduler js = c.getSystemService(JobScheduler.class);
    if (trees(c).isEmpty()) js.cancel(ID);
    else if (js.getPendingJob(ID) == null)
      js.schedule(
          new JobInfo.Builder(ID, new ComponentName(c, FolderSync.class))
              .setPeriodic(60 * 60 * 1000L)
              .setPersisted(true)
              .setRequiresBatteryNotLow(true)
              .build());
  }

  static void exclude(Context c, Library.Track t, boolean hide) {
    if (t.clip()) return;
    String key = "skip:" + MusicFiles.key(t.uri);
    SharedPreferences.Editor edit = prefs(c).edit();
    if (hide) edit.putBoolean(key, true);
    else edit.remove(key);
    if (!t.mediaDocument.isEmpty()) {
      if (hide) edit.putBoolean("skip:" + t.documentKey(), true);
      else edit.remove("skip:" + t.documentKey());
    }
    edit.apply();
  }

  static String hash(Context c, Uri uri, AtomicBoolean stop) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    try (InputStream in = c.getContentResolver().openInputStream(uri)) {
      if (in == null) throw new IOException();
      byte[] b = new byte[65536];
      int n;
      while ((n = in.read(b)) != -1) {
        if (stop.get()) throw new InterruptedIOException();
        digest.update(b, 0, n);
      }
    }
    return android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP);
  }

  static void refresh(Context c, boolean force, Runnable complete) {
    if (trees(c).isEmpty()
        || (!force && System.currentTimeMillis() - prefs(c).getLong("last", 0) < 60000)) return;
    if (!begin(c.getApplicationContext(), new AtomicBoolean(), complete) && force)
      android.widget.Toast.makeText(c, AppLanguage.text(c, "동기화 진행 중"), android.widget.Toast.LENGTH_SHORT).show();
  }

  AtomicBoolean cancel;

  @Override
  public boolean onStartJob(JobParameters p) {
    cancel = new AtomicBoolean();
    return begin(getApplicationContext(), cancel, () -> jobFinished(p, false));
  }

  @Override
  public boolean onStopJob(JobParameters p) {
    if (cancel != null) cancel.set(true);
    return true;
  }

  static boolean begin(Context c, AtomicBoolean stop, Runnable done) {
    if (!busy.compareAndSet(false, true)) return false;
    io.execute(
        () -> {
          Scan scan = new Scan(c, stop);
          try {
            LibraryStore store = LibraryStore.get(c);
            Library editor = store.editing();
            if (store.failure != null) throw new IOException();
            Library snapshot = store.catalog();
            for (String raw : trees(c)) {
              if (stop.get()) break;
              try {
                scan.read(snapshot, raw);
              } catch (Exception e) {
                scan.errors++;
                scan.failed.add(raw);
              }
            }
            main.post(
                () -> {
                  if (stop.get()) {
                    busy.set(false);
                    return;
                  }
                  try {
                    scan.apply(
                        editor,
                        () -> {
                          busy.set(false);
                          done.run();
                        });
                  } catch (RuntimeException e) {
                    busy.set(false);
                    prefs(c).edit().putString("report", "동기화 실패").apply();
                    done.run();
                  }
                });
          } catch (Exception e) {
            main.post(
                () -> {
                  busy.set(false);
                  prefs(c).edit().putString("report", "보관함을 확인하세요.").apply();
                  done.run();
                });
          }
        });
    return true;
  }

  static final class Scan {
    final ArrayList<Library.Track> lyricNew=new ArrayList<>();
    final Context c;
    final AtomicBoolean stop;
    final Set<String> failed = new HashSet<>(),
        complete = new HashSet<>(),
        seen = new HashSet<>(),
        changed = new HashSet<>();
    final Map<String, Library.Track> incoming = new LinkedHashMap<>();
    int errors, added, updated, lost, moved;

    Scan(Context c, AtomicBoolean stop) {
      this.c = c;
      this.stop = stop;
    }

    void read(Library lib, String raw) throws Exception {
      Uri tree = Uri.parse(raw);
      Library temp = Library.empty(c);
      temp.walk(
          tree,
          DocumentsContract.getTreeDocumentId(tree),
          (u, texts, name, stamp) -> {
            if (stop.get()) throw new InterruptedIOException();
            String key = MusicFiles.key(u.toString());
            seen.add(key);
            Library.Track old = lib.byDocument(u.toString());
            String folder = Studio.directoryKey(u);
            if (!folder.isEmpty()
                && prefs(c)
                    .getStringSet("excludedFolders", Collections.emptySet())
                    .contains(folder)) return;
            if (old == null && prefs(c).getBoolean("skip:" + key, false)) return;
            if (old != null
                && !old.missing
                && old.tree.equals(raw)
                && !stamp.isEmpty()
                && old.fileStamp.equals(stamp)
                && !old.fingerprint.isEmpty()) return;
            try {
              String hash = hash(c, u, stop);
              if (old != null
                  && hash.equals(old.fingerprint)
                  && old.tree.equals(raw)
                  && !old.missing
                  && !stamp.isEmpty()
                  && old.fileStamp.equals(stamp)) return;
              Library.Track fresh = temp.add(u);
              fresh.fileStamp = stamp;
              fresh.tree = raw;
              fresh.fingerprint = hash;
              String stem = name.replaceFirst("\\.[^.]+$", "").toLowerCase(Locale.ROOT);
              for (String ext : new String[] {".lrc", ".txt"}) {
                Uri side = texts.get(stem + ext);
                if (side == null) continue;
                try {
                  String body = MusicFiles.validText(temp.read(side));
                  if (fresh.lyrics.isEmpty() || !Lyrics.parse(body).isEmpty()) {
                    fresh.lyrics = body;
                    fresh.lyricUri = side.toString();
                  }
                } catch (Exception ignored) {
                }
              }
              fresh.syncLyrics = signature(fresh.lyrics);
              for (String sideName : Library.sidecars(stem)) {
                Uri cover = texts.get(sideName);
                if (cover == null || sideName.endsWith(".lrc") || sideName.endsWith(".txt"))
                  continue;
                try (InputStream stream = c.getContentResolver().openInputStream(cover)) {
                  byte[] data = Library.readBytes(stream, 12000000);
                  android.graphics.BitmapFactory.Options opt =
                      new android.graphics.BitmapFactory.Options();
                  opt.inJustDecodeBounds = true;
                  android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length, opt);
                  if (opt.outWidth <= 0 || opt.outHeight <= 0) continue;
                  File out = new File(c.getFilesDir(), fresh.id + ".jpg");
                  java.nio.file.Files.write(out.toPath(), data);
                  fresh.art = fresh.syncArt = out.getAbsolutePath();
                  break;
                } catch (Exception ignored) {
                }
              }
              incoming.put(key, fresh);
            } catch (Exception e) {
              errors++;
            }
          },
          new HashSet<>());
      complete.add(raw);
    }

    void reconcile(Library lib) {
      if (incoming.isEmpty() && complete.isEmpty()) return;
      Map<String, List<Library.Track>> absent = new HashMap<>(), documents = new HashMap<>();
      for (Library.Track t : lib.tracks)
        documents.computeIfAbsent(MusicFiles.key(t.uri), k -> new ArrayList<>()).add(t);
      Map<String, Integer> candidates = new HashMap<>();
      for (Library.Track t : lib.tracks) {
        if (t.clip() || !complete.contains(t.tree) || seen.contains(MusicFiles.key(t.uri)))
          continue;
        if (!t.fingerprint.isEmpty())
          absent.computeIfAbsent(t.fingerprint, k -> new ArrayList<>()).add(t);
        if (!t.missing) {
          lost++;
          for (Library.Track entry : documents.get(MusicFiles.key(t.uri))) entry.missing = true;
        }
      }
      for (Library.Track n : incoming.values())
        if (lib.byDocument(n.uri) == null) candidates.merge(n.fingerprint, 1, Integer::sum);
      for (Map.Entry<String, Library.Track> entry : incoming.entrySet()) {
        Library.Track n = entry.getValue();
        if (!complete.contains(n.tree)) continue;
        Library.Track t = lib.byDocument(n.uri);
        if (t == null) {
          if (prefs(c).getBoolean("skip:" + entry.getKey(), false)) continue;
          List<Library.Track> matches = absent.get(n.fingerprint);
          if (matches != null
              && matches.size() == 1
              && candidates.getOrDefault(n.fingerprint, 0) == 1) {
            t = matches.get(0);
            moved++;
            lost = Math.max(0, lost - 1);
          }
        }
        if (t == null) {
          lib.append(n);
          lyricNew.add(n);
          added++;
          continue;
        }
        Set<String> ids = link(documents.get(MusicFiles.key(t.uri)), n);
        if (!n.art.isEmpty() && !t.art.equals(n.art)) new File(n.art).delete();
        if (ids == null) {
          errors++;
          continue;
        }
        changed.addAll(ids);
        updated++;
      }
    }

    void apply(Library lib, Runnable done) {
      complete.retainAll(trees(c));
      reconcile(lib);
      String report =
          "추가 "
              + added
              + " · 갱신 "
              + updated
              + " · 이동 "
              + moved
              + " · 연결 끊김 "
              + lost
              + " · 오류 "
              + errors
              + (failed.isEmpty() ? "" : "\n폴더 권한을 확인하고 다시 등록하세요.");
      if (added + updated + lost == 0 && moved == 0) {
        finish(report, done);
        return;
      }
      lib.save(
          null,
          ok -> {
            if(ok) LyricJob.auto(c,lyricNew);
            if (ok) reload(c, changed);
            finish(ok ? report : "저장 실패", done);
          });
    }

    void finish(String report, Runnable done) {
      prefs(c)
          .edit()
          .putLong("last", System.currentTimeMillis())
          .putString("report", report)
          .apply();
      done.run();
    }
  }

  /** The last sync report in the app language. */
  static String report(Context c) {
    String stored = prefs(c).getString("report", "");
    java.util.regex.Matcher m = java.util.regex.Pattern
        .compile("^추가 (\\d+) · 갱신 (\\d+) · 이동 (\\d+) · 연결 끊김 (\\d+) · 오류 (\\d+)")
        .matcher(stored);
    if (!m.find()) return AppLanguage.text(c, stored);
    Object[] counts = new Object[5];
    for (int i = 0; i < counts.length; i++) counts[i] = Integer.parseInt(m.group(i + 1));
    return String.format(Locale.getDefault(),
            AppLanguage.text(c, "추가 %1$d · 갱신 %2$d · 이동 %3$d · 연결 끊김 %4$d · 오류 %5$d"), counts)
        + AppLanguage.text(c, stored.substring(m.end()));
  }

  static String signature(String value) {
    if (value.isEmpty()) return "";
    try {
      return android.util.Base64.encodeToString(
          MessageDigest.getInstance("SHA-256")
              .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
          android.util.Base64.NO_WRAP);
    } catch (Exception impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  static List<Library.Track> related(Library lib, Library.Track target) {
    String key = MusicFiles.key(target.uri);
    List<Library.Track> out = new ArrayList<>();
    for (Library.Track item : lib.tracks) if (MusicFiles.key(item.uri).equals(key)) out.add(item);
    return out;
  }

  static Set<String> link(Library lib, Library.Track old, Library.Track fresh) {
    return link(related(lib, old), fresh);
  }

  static Set<String> link(List<Library.Track> list, Library.Track fresh) {
    for (Library.Track t : list) if (t.endMs > fresh.duration) return null;
    Set<String> ids = new HashSet<>();
    for (Library.Track t : list) {
      ids.add(t.id);
      boolean contentChanged = !t.fingerprint.isEmpty() && !t.fingerprint.equals(fresh.fingerprint);
      t.uri = fresh.uri;
      t.tree = fresh.tree;
      t.mediaDocument = fresh.mediaDocument;
      t.fileStamp = fresh.fileStamp;
      t.fingerprint = fresh.fingerprint;
      t.missing = false;
      t.format = fresh.format;
      t.sampleRate = fresh.sampleRate;
      t.bitDepth = fresh.bitDepth;
      t.video = fresh.video;
      if (!t.clip()) {
        if (contentChanged && !fresh.tree.isEmpty()) {
          if ((t.editedFields & 1) == 0) t.title = fresh.title;
          if ((t.editedFields & 2) == 0) t.artist = fresh.artist;
          if ((t.editedFields & 4) == 0) t.album = fresh.album;
          if ((t.editedFields & 128) == 0) t.genre = fresh.genre;
        }
        t.duration = fresh.duration;
        if (!fresh.art.isEmpty() && (t.art.isEmpty() || t.art.equals(t.syncArt))) {
          t.art = fresh.art;
          t.syncArt = fresh.syncArt;
        }
        if (!fresh.tree.isEmpty()) {
          if ((t.editedFields & 8) == 0) t.albumArtist = fresh.albumArtist;
          if ((t.editedFields & 16) == 0) t.year = fresh.year;
          if ((t.editedFields & 256) == 0) t.composer = fresh.composer;
          if ((t.editedFields & 64) == 0) t.number = fresh.number;
          if ((t.editedFields & 32) == 0) t.disc = fresh.disc;
          t.invalidate();
        }
        if (!LyricData.locked(t) && !fresh.lyrics.isEmpty()
            && (t.lyrics.isEmpty() || signature(t.lyrics).equals(t.syncLyrics))) {
          t.syncLyrics = fresh.syncLyrics;
          t.lyrics = fresh.lyrics;
          t.lyricUri = fresh.lyricUri;
        } else if (!LyricData.locked(t) && !fresh.lyricUri.isEmpty() && fresh.lyrics.equals(t.lyrics))
          t.lyricUri = fresh.lyricUri;
      }
    }
    return ids;
  }

  static void reload(Context c, Set<String> ids) {
    if (ids.isEmpty()) return;
    AnalysisStore.work.execute(
        () -> {
          AnalysisStore.invalidate(c, ids);
          main.post(
              () -> {
                PlaybackService s = PlaybackService.active();
                if (s == null || s.player == null) return;
                for (int i = 0; i < s.player.getMediaItemCount(); i++) {
                  String id = s.player.getMediaItemAt(i).mediaId;
                  Library.Track t = Library.catalog(c).find(id);
                  if (ids.contains(id) && t != null) s.player.replaceMediaItem(i, t.media());
                }
                s.tools.scanning = "";
                s.tools.update();
              });
        });
  }
}
