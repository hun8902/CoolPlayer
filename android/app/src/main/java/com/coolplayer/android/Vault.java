package com.coolplayer.android;

import android.app.Activity;
import android.content.*;
import android.graphics.Color;
import android.hardware.biometrics.BiometricPrompt;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.security.keystore.*;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.*;
import android.widget.*;
import com.coolplayer.android.Library.Track;
import java.io.*;
import java.nio.file.Files;
import java.security.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Songs that open only with a fingerprint or face, and with a password when those have changed. */
@androidx.annotation.RequiresApi(28)
final class Vault implements SidePlayback.Owner, TransportBar.Control {
  static final String ALIAS = "coolplayer.vault.v1";
  static final int BLOCK = VaultFile.BLOCK;
  private static final int ADD = 310, TAKE = 313, TAKE_MANY = 314, EXPORT = 315, IMPORT = 316;
  private static final int[] DELAYS = {0, 30, 60, 300};
  /** What to do once the vault is open, when it had to be unlocked again in between. */
  private static Consumer<Vault> wanted;
  private static List<File> taking = new ArrayList<>();
  private static char[] typed;

  final MainActivity a;
  final File dir;
  volatile boolean locked;
  private final Set<SheetDialog> sheets = Collections.newSetFromMap(new WeakHashMap<>());
  private final CancellationSignal signal = new CancellationSignal();
  private byte[] key;

  private static final class Song {
    final File file;
    final String title;
    final long length;

    Song(File f, String t, long n) {
      file = f;
      title = t;
      length = n;
    }

    String name() { return title.isEmpty() ? "읽을 수 없는 파일" : RemoteTracks.stem(title); }
  }

  private List<Song> songs = new ArrayList<>();
  private final List<Song> shown = new ArrayList<>();
  private final Set<File> chosen = new HashSet<>();
  private boolean choosing;
  private String query = "";

  Vault(MainActivity a) {
    this.a = a;
    dir = new File(a.getNoBackupFilesDir(), "vault");
  }

  // Entry points

  static void show(Studio s) { with(s, v -> {}); }

  /** Copies songs of the library into the vault, then offers to remove the originals. */
  static void add(Studio s, List<Track> tracks) {
    List<Uri> uris = new ArrayList<>();
    int parts = 0;
    for (Track t : tracks)
      if (t.clip()) parts++;
      else uris.add(Uri.parse(t.uri));
    if (parts > 0) s.a.toast("파일의 일부 구간으로 만든 곡은 넣을 수 없어 제외했습니다");
    if (!uris.isEmpty()) with(s, v -> v.take(uris));
  }

  private static void with(Studio s, Consumer<Vault> action) {
    if (s.vault != null && !s.vault.locked && s.vault.key != null) {
      if (s.vault.main == null || !s.vault.main.isShowing()) s.vault.present();
      action.accept(s.vault);
      return;
    }
    if (s.vault != null) s.vault.lock();
    wanted = action;
    s.vault = new Vault(s.a);
    s.vault.begin();
  }

  /** Every answer from a file picker or the system that the vault asked for. */
  static boolean answered(MainActivity a, int request, int result, Intent data) {
    if (request != VaultOriginals.REQUEST && (request < TAKE || request > IMPORT) && request != ADD) return false;
    if (a.studio.vault != null) a.studio.vault.hold = 0;
    boolean ok = result == Activity.RESULT_OK;
    if (request == VaultOriginals.REQUEST) {
      VaultOriginals.answered(a, ok);
      return true;
    }
    Uri uri = data == null ? null : data.getData();
    if (!ok || uri == null && (data == null || data.getClipData() == null)) {
      forget();
      return true;
    }
    if (a.library == null) {
      a.toast("보관함을 여는 중입니다. 잠시 후 다시 시도해 주세요");
      return true;
    }
    if (request == ADD) {
      List<Uri> uris = new ArrayList<>();
      if (data.getClipData() != null)
        for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
      else uris.add(uri);
      with(a.studio, v -> v.take(uris));
    } else if (request == TAKE || request == TAKE_MANY) {
      try {
        a.getContentResolver().takePersistableUriPermission(uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
      } catch (SecurityException once) {
        // The song can still be written now; the library may ask for the file again later.
      }
      List<File> files = taking;
      with(a.studio, v -> v.release(files, uri, request == TAKE_MANY));
    } else {
      char[] password = typed;
      typed = null;
      if (password == null) a.toast("다시 시도해 주세요");
      else if (request == EXPORT) with(a.studio, v -> v.export(uri, password));
      else with(a.studio, v -> v.receive(uri, password));
    }
    return true;
  }

  private static void forget() {
    if (typed != null) Arrays.fill(typed, '\0');
    typed = null;
  }

  // Unlocking

  private File keyFile() { return new File(dir, "key"); }

  private File[] files() {
    File[] list = dir.listFiles(f -> f.getName().endsWith(".cpv"));
    return list == null ? new File[0] : list;
  }

  private void begin() {
    if (!dir.isDirectory() && !dir.mkdirs()) {
      stop("기기의 저장 공간을 확인해 주세요.");
      return;
    }
    File[] stale = dir.listFiles(f -> f.getName().endsWith(".tmp"));
    if (stale != null) for (File f : stale) f.delete();
    boolean fresh = !keyFile().exists() && !VaultLock.ready(dir) && files().length == 0;
    if (fresh) {
      if (prepare() != null) introduce();
      return;
    }
    if (!keyFile().exists()) {
      changed();
      return;
    }
    try {
      byte[] saved = Files.readAllBytes(keyFile().toPath());
      KeyStore store = KeyStore.getInstance("AndroidKeyStore");
      store.load(null);
      Key auth = store.getKey(ALIAS, null);
      if (auth == null || saved.length != 60) {
        changed();
        return;
      }
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.DECRYPT_MODE, auth, new GCMParameterSpec(128, saved, 0, 12));
      prompt(c, done -> {
        try {
          key = done.doFinal(saved, 12, 48);
        } catch (GeneralSecurityException e) {
          changed();
          return;
        }
        opened();
      });
    } catch (KeyPermanentlyInvalidatedException | UnrecoverableKeyException e) {
      changed();
    } catch (GeneralSecurityException | IOException | RuntimeException e) {
      stop("지문이나 얼굴 인식을 사용할 수 없습니다. 기기의 보안 설정을 확인해 주세요.");
    }
  }

  /** A new key that a later change of fingerprints or faces makes useless, as before. */
  private Cipher prepare() {
    try {
      KeyStore store = KeyStore.getInstance("AndroidKeyStore");
      store.load(null);
      if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS);
      KeyGenerator gen = KeyGenerator.getInstance("AES", "AndroidKeyStore");
      gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
          .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
          .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
          .setKeySize(256)
          .setUserAuthenticationRequired(true)
          .setInvalidatedByBiometricEnrollment(true)
          .build());
      gen.generateKey();
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.ENCRYPT_MODE, store.getKey(ALIAS, null));
      return c;
    } catch (GeneralSecurityException | IOException | RuntimeException e) {
      lock();
      SheetDialog.Builder b = new SheetDialog.Builder(a).setTitle("지문이나 얼굴을 먼저 등록해 주세요")
          .setMessage("비공개 보관함은 기기에 등록된 지문이나 얼굴로 엽니다. 기기 설정에서 등록한 뒤 다시 열어 주세요.")
          .setNegativeButton("닫기", null);
      b.setPositiveButton("기기 설정 열기", (d, w) -> {
        try {
          a.startActivity(new Intent(Build.VERSION.SDK_INT >= 30 ? Settings.ACTION_BIOMETRIC_ENROLL
              : Settings.ACTION_SECURITY_SETTINGS));
        } catch (ActivityNotFoundException missing) {
          a.startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
      });
      b.show();
      return null;
    }
  }

  private void prompt(Cipher c, Consumer<Cipher> done) {
    BiometricPrompt.Builder prompt = new BiometricPrompt.Builder(a)
        .setTitle(a.tr("비공개 보관함"))
        .setNegativeButton(a.tr("취소"), a.getMainExecutor(), (d, w) -> lock());
    if (Build.VERSION.SDK_INT >= 30)
      prompt.setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG);
    prompt.build().authenticate(new BiometricPrompt.CryptoObject(c), signal, a.getMainExecutor(),
        new BiometricPrompt.AuthenticationCallback() {
          @Override public void onAuthenticationError(int code, CharSequence reason) {
            if (!locked && code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && reason != null) a.toast(reason.toString());
            lock();
          }

          @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
            if (locked) return;
            if (!a.visibleScreen) lock();
            else done.accept(result.getCryptoObject().getCipher());
          }
        });
  }

  /** Stores the vault key sealed by a new fingerprint key, then opens. */
  private void enroll(byte[] master, byte[] recovery) {
    if (locked) return;
    Cipher c = prepare();
    if (c == null) return;
    prompt(c, done -> {
      try {
        byte[] sealed = done.doFinal(master), data = Arrays.copyOf(done.getIV(), 12 + sealed.length);
        System.arraycopy(sealed, 0, data, 12, sealed.length);
        // The recovery file comes first: a crash in between can still be repaired with the password.
        if (recovery != null) VaultFile.replace(VaultLock.file(dir), recovery);
        VaultFile.replace(keyFile(), data);
        key = master;
        opened();
      } catch (GeneralSecurityException | IOException e) {
        stop("보관함을 만들지 못했습니다. 기기의 저장 공간을 확인하고 다시 시도해 주세요.");
      }
    });
  }

  private void stop(String words) {
    lock();
    if (!a.destroyed) new SheetDialog.Builder(a).setTitle("비공개 보관함").setMessage(words).setNegativeButton("닫기", null).show();
  }

  private void introduce() {
    newPassword("비공개 보관함 만들기",
        "넣은 곡은 암호화되어 이 앱에서만, 지문이나 얼굴로 확인한 뒤에만 열립니다.\n\n"
            + "지문이나 얼굴을 새로 등록하면 안전을 위해 보관함이 잠깁니다. 그때 여기서 정한 복구 암호로 다시 열 수 있습니다. "
            + "복구 암호를 잊으면 누구도 곡을 되찾을 수 없으니 안전한 곳에 적어 두세요.",
        password -> {
          byte[] master = new byte[32];
          new SecureRandom().nextBytes(master);
          slowly("보관함을 준비하는 중", () -> VaultLock.wrap(password, master, "vault"), sealed -> enroll(master, sealed),
              e -> stop("보관함을 만들지 못했습니다. 다시 시도해 주세요."));
        }, this::lock);
  }

  /** The fingerprint key is gone for good. The password is the way back. */
  private void changed() {
    if (!VaultLock.ready(dir)) {
      int count = files().length;
      SheetDialog d = new SheetDialog.Builder(a).setTitle("보관함을 열 수 없습니다")
          .setMessage("기기에 등록된 지문이나 얼굴이 바뀌었고, 복구 암호를 정해 두지 않아 안에 있는 곡을 열 수 없습니다.\n\n"
              + "내보낸 보관함 파일이 있다면 새 보관함을 만든 뒤 가져올 수 있습니다.")
          .setPositiveButton("새 보관함 만들기", (x, w) -> a.studio.confirm("열 수 없는 곡 삭제",
              String.format(a.tr("지금 보관함에 있는 %d곡을 지우고 새로 시작합니다. 되돌릴 수 없습니다."), count), "모두 삭제", () -> {
                for (File f : files()) f.delete();
                keyFile().delete();
                Vault next = a.studio.vault = new Vault(a);
                next.begin();
              }))
          .setNegativeButton("닫기", null).show();
      d.setOnDismissListener(x -> lock());
      return;
    }
    askRecovery("");
  }

  private void askRecovery(String wrong) {
    ask("복구 암호 입력", wrong, "기기에 등록된 지문이나 얼굴이 바뀌어 보관함이 잠겼습니다. 보관함을 만들 때 정한 복구 암호를 입력하면 "
        + "곡을 그대로 다시 열고, 앞으로는 지금 등록된 지문이나 얼굴로 엽니다.", password ->
        slowly("암호를 확인하는 중", () -> VaultLock.recover(dir, password), master -> enroll(master, null),
            e -> {
              if (e instanceof VaultLock.WrongPassword) askRecovery("암호가 맞지 않습니다. 다시 확인해 주세요.");
              else stop("복구 파일이 손상되어 열 수 없습니다. 내보낸 보관함 파일이 있다면 새 보관함을 만든 뒤 가져와 주세요.");
            }), this::lock);
  }

  // Passwords

  interface Slow<T> { T run() throws Exception; }

  /** Deriving a key takes a second or two on purpose, so it never runs on the screen's thread. */
  private <T> void slowly(String words, Slow<T> work, Consumer<T> then, Consumer<Exception> failed) {
    SheetDialog wait = keep(SheetDialog.loading(a, "비공개 보관함", words));
    wait.setCancelable(false);
    RemoteLogins.work.execute(() -> {
      T value = null;
      Exception error = null;
      try {
        value = work.run();
      } catch (Exception e) {
        error = e;
      }
      T result = value;
      Exception problem = error;
      a.organizer.ui(() -> {
        wait.dismiss();
        if (locked) return;
        if (problem == null) then.accept(result);
        else failed.accept(problem);
      });
    });
  }

  private SheetDialog keep(SheetDialog d) {
    sheets.add(d);
    Nas.protect(d);
    return d;
  }

  private static char[] take(Panel.Field field) {
    android.text.Editable text = field.input.getText();
    char[] value = new char[text.length()];
    text.getChars(0, value.length, value, 0);
    text.clear();
    return value;
  }

  private void ask(String title, String wrong, String note, Consumer<char[]> done, Runnable cancelled) {
    Panel p = new Panel(a, title);
    if (!wrong.isEmpty()) {
      TextView problem = a.text(wrong, 14, a.darkTheme ? 0xffff9089 : 0xffb62427);
      problem.setPadding(a.dp(4), 0, a.dp(4), a.dp(10));
      problem.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
      p.view(problem);
    }
    p.note(note);
    Panel.Field field = p.text("복구 암호", "").rule(v -> v.isEmpty() ? "암호를 입력해 주세요" : null);
    Nas.secret(field.input);
    boolean[] sent = {false};
    p.onClose(() -> {
      if (!sent[0]) cancelled.run();
    });
    keep(p.show("확인", () -> {
      sent[0] = true;
      char[] password = take(field);
      a.handler.post(() -> done.accept(password));
      return null;
    }));
  }

  private void newPassword(String title, String note, Consumer<char[]> done, Runnable cancelled) {
    Panel p = new Panel(a, title);
    p.note(note);
    Panel.Field first = p.text("복구 암호 (10자 이상)", "");
    first.rule(v -> VaultLock.weakness(first.input.getText().toString()));
    Panel.Field second = p.text("복구 암호 확인", "");
    second.rule(v -> first.input.getText().toString().equals(second.input.getText().toString()) ? null : "두 암호가 다릅니다");
    Nas.secret(first.input);
    Nas.secret(second.input);
    boolean[] sent = {false};
    p.onClose(() -> {
      if (!sent[0]) cancelled.run();
    });
    keep(p.show("이 암호로 정하기", () -> {
      sent[0] = true;
      char[] password = take(first);
      second.input.getText().clear();
      a.handler.post(() -> done.accept(password));
      return null;
    }));
  }

  private void protect(Runnable then) {
    newPassword(VaultLock.ready(dir) ? "복구 암호 바꾸기" : "복구 암호 만들기",
        "지문이나 얼굴을 새로 등록하면 보관함이 잠깁니다. 그때 이 암호로 다시 열 수 있습니다. 잊으면 누구도 곡을 되찾을 수 없으니 안전한 곳에 적어 두세요.",
        password -> {
          byte[] master = key.clone();
          slowly("암호를 저장하는 중", () -> {
            VaultLock.protect(dir, master, password);
            return true;
          }, ok -> {
            a.toast("복구 암호를 저장했습니다");
            then.run();
          }, e -> a.toast("복구 암호를 저장하지 못했습니다. 저장 공간을 확인해 주세요"));
        }, () -> {});
  }

  // Locking

  private long away, hold;
  private int busy;
  private final Runnable tick = this::check;

  private int delay() { return a.getSharedPreferences("vault", 0).getInt("relock", 30); }

  /** The app left the screen. */
  void leave() {
    if (locked) return;
    if (key == null) {
      lock();
      return;
    }
    if (away == 0) away = SystemClock.elapsedRealtime();
    check();
  }

  /** The app is on the screen again. */
  void back() { if (!locked && away != 0) check(); }

  private void check() {
    a.handler.removeCallbacks(tick);
    if (locked || away == 0) return;
    long now = SystemClock.elapsedRealtime();
    boolean dark = !a.getSystemService(PowerManager.class).isInteractive()
        || a.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked();
    // Listening with the screen off is not leaving, and neither is a copy that is still running.
    boolean allowed = playing() && dark || busy > 0 || now < hold;
    if (allowed) away = now;
    else if (now - away >= delay() * 1000L && !(a.visibleScreen && now - away < 3000)) {
      lock();
      return;
    }
    if (a.visibleScreen) {
      away = 0;
      return;
    }
    a.handler.postDelayed(tick, 1000);
  }

  void lock() {
    if (locked) return;
    locked = true;
    a.handler.removeCallbacks(tick);
    a.handler.removeCallbacks(clock);
    signal.cancel();
    quit();
    if (watching) {
      a.unregisterReceiver(noisy);
      watching = false;
    }
    if (audio != null && focus != null) audio.abandonAudioFocusRequest(focus);
    for (SheetDialog d : new ArrayList<>(sheets)) if (d != null && d.isShowing()) d.dismiss();
    if (key != null) Arrays.fill(key, (byte) 0);
    songs.clear();
    shown.clear();
    SidePlayback.sync(a, this);
  }

  // The list

  private SheetDialog main;
  private ListView list;
  private TextView status;
  private LinearLayout actions;
  private TransportBar bar;

  private void opened() {
    Consumer<Vault> next = wanted;
    wanted = null;
    present();
    reload(() -> {
      if (next != null) next.accept(this);
      if (busy == 0 && !locked && !VaultLock.ready(dir))
        keep(new SheetDialog.Builder(a).setTitle("복구 암호를 만들어 주세요")
            .setMessage("지금은 지문이나 얼굴을 새로 등록하면 보관함을 다시 열 수 없습니다. 복구 암호를 만들어 두면 그때도 곡을 되찾을 수 있습니다.")
            .setPositiveButton("복구 암호 만들기", (x, w) -> protect(() -> {}))
            .setNegativeButton("나중에", null).show());
    });
  }

  private void reload(Runnable then) {
    byte[] secret = key.clone();
    RemoteLogins.work.execute(() -> {
      List<Song> found = new ArrayList<>();
      for (File f : files()) {
        if (locked) break;
        try (VaultFile.Reader r = new VaultFile.Reader(f, secret)) {
          found.add(new Song(f, r.title, r.length));
        } catch (IOException | GeneralSecurityException e) {
          found.add(new Song(f, "", f.length()));
        }
      }
      Arrays.fill(secret, (byte) 0);
      found.sort((x, y) -> RemoteFiles.natural(x.name(), y.name()));
      a.organizer.ui(() -> {
        if (locked) return;
        songs = found;
        filter();
        if (then != null) then.run();
      });
    });
  }

  private final BaseAdapter rows = new BaseAdapter() {
    @Override public int getCount() { return shown.size(); }
    @Override public Song getItem(int i) { return shown.get(i); }
    @Override public long getItemId(int i) { return i; }
    @Override public View getView(int i, View old, ViewGroup parent) { return row(shown.get(i)); }
  };

  private void present() {
    LinearLayout box = a.column();
    a.pages.search(box, "보관한 곡 검색", "", value -> {
      query = value;
      filter();
    });
    status = a.text("불러오는 중", 13, a.muted);
    status.setPadding(a.dp(4), a.dp(10), a.dp(4), a.dp(4));
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    box.addView(status);
    actions = a.row();
    box.addView(actions);
    list = new ListView(a);
    list.setDivider(null);
    list.setItemsCanFocus(true);
    list.setAdapter(rows);
    box.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    bar = new TransportBar(a, this);
    bar.view.setVisibility(player == null ? View.GONE : View.VISIBLE);
    box.addView(bar.view);
    main = keep(new SheetDialog.Builder(a).setTitle("비공개 보관함").setFlexibleView(box)
        .setNegativeButton("잠그고 닫기", null).show());
    main.setOnDismissListener(d -> lock());
    filter();
  }

  private void filter() {
    if (locked || status == null) return;
    String term = Studio.compact(query);
    shown.clear();
    for (Song s : songs) if (Studio.compact(s.name()).contains(term)) shown.add(s);
    rows.notifyDataSetChanged();
    long sum = 0;
    for (Song s : songs) sum += s.length;
    status.setText(choosing ? String.format(a.tr("%d곡 선택"), chosen.size())
        : songs.isEmpty() ? a.tr("아직 넣은 곡이 없습니다. ‘곡 넣기’로 파일이나 보관함의 곡을 골라 주세요.")
        : shown.isEmpty() ? a.tr("검색 결과가 없습니다")
        : String.format(a.tr("노래 %d곡"), songs.size()) + " · " + Formatter.formatShortFileSize(a, sum));
    actions.removeAllViews();
    if (choosing) {
      action("export", "꺼내기", () -> takeOut(picked()));
      action("trash", "삭제", () -> delete(picked()));
      action("close", "선택 끝내기", () -> choose(false));
    } else {
      action("add", "곡 넣기", this::addMenu);
      if (!songs.isEmpty()) action("queue", "선택", () -> choose(true));
      action("settings", "설정", this::settings);
    }
  }

  private void action(String symbol, String name, Runnable run) {
    TextView v = a.pages.link(symbol, name, run);
    PlayerGlyph.centerStartIcon(v);
    actions.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
  }

  private void choose(boolean on) {
    choosing = on;
    chosen.clear();
    filter();
  }

  private List<Song> picked() {
    List<Song> out = new ArrayList<>();
    for (Song s : songs) if (chosen.contains(s.file)) out.add(s);
    if (out.isEmpty()) a.toast("곡을 먼저 선택해 주세요");
    return out;
  }

  private View row(Song s) {
    boolean current = playing != null && playing.file.equals(s.file);
    LinearLayout row = a.row();
    row.setPadding(a.dp(8), a.dp(8), 0, a.dp(8));
    row.setMinimumHeight(a.dp(56));
    row.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x337D98C4),
        a.shape(current || chosen.contains(s.file) ? a.card : Color.TRANSPARENT, 14), a.shape(Color.WHITE, 14)));
    LinearLayout labels = a.column();
    TextView name = a.text("", 15, current ? a.accent : a.ink), info = a.text("", 12, a.muted);
    name.setText(s.title.isEmpty() ? a.tr(s.name()) : s.name());
    name.setMaxLines(2);
    name.setEllipsize(TextUtils.TruncateAt.END);
    info.setText(s.title.isEmpty() ? a.tr("파일이 손상되었습니다")
        : (RemoteFiles.extension(s.title).toUpperCase(Locale.ROOT) + " · " + Formatter.formatShortFileSize(a, s.length)).replaceFirst("^ · ", ""));
    info.setPadding(0, a.dp(4), 0, 0);
    labels.addView(name);
    labels.addView(info);
    row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
    row.setClickable(true);
    row.setFocusable(true);
    if (choosing) {
      CheckBox mark = new CheckBox(a);
      mark.setChecked(chosen.contains(s.file));
      mark.setClickable(false);
      mark.setFocusable(false);
      row.addView(mark, new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));
      row.setOnClickListener(v -> {
        if (!chosen.remove(s.file)) chosen.add(s.file);
        filter();
      });
      return row;
    }
    row.setOnClickListener(v -> {
      if (current) toggle();
      else play(s);
    });
    row.setOnLongClickListener(v -> {
      choosing = true;
      chosen.add(s.file);
      filter();
      return true;
    });
    if (!s.title.isEmpty())
      row.addView(a.icon("export", s.name() + " " + a.tr("꺼내기"), () -> takeOut(Collections.singletonList(s))));
    TextView remove = a.icon("trash", s.name() + " " + a.tr("삭제"), () -> delete(Collections.singletonList(s)));
    row.addView(remove);
    return row;
  }

  private void delete(List<Song> list) {
    if (list.isEmpty()) return;
    sure("보관한 곡 삭제", (list.size() == 1 ? list.get(0).name() : String.format(a.tr("노래 %d곡"), list.size()))
        + "\n\n" + a.tr("비공개 보관함에서 영구히 지웁니다. 원본을 이미 지운 곡은 다시 들을 수 없습니다."), "삭제", () -> {
      if (locked) return;
      for (Song s : list) {
        if (playing != null && playing.file.equals(s.file)) {
          quit();
          bar.view.setVisibility(View.GONE);
        }
        if (!s.file.delete()) a.toast("파일을 지우지 못했습니다");
      }
      choosing = false;
      chosen.clear();
      reload(null);
    });
  }

  private void sure(String title, String words, String button, Runnable run) {
    keep(new SheetDialog.Builder(a).setTitle(title).setMessage(words)
        .setPositiveButton(button, (d, w) -> run.run()).setNegativeButton("취소", null).show());
  }

  private void settings() {
    int at = 1;
    for (int i = 0; i < DELAYS.length; i++) if (DELAYS[i] == delay()) at = i;
    Panel p = new Panel(a, "비공개 보관함 설정");
    p.choice("앱을 벗어나면 잠그기", Studio.parts("바로|30초 뒤|1분 뒤|5분 뒤"), at,
        i -> a.getSharedPreferences("vault", 0).edit().putInt("relock", DELAYS[i]).apply());
    p.note("곡을 재생하면서 화면만 끈 동안에는 잠그지 않습니다.");
    p.section("복구와 옮기기");
    p.action("lock", VaultLock.ready(dir) ? "복구 암호 바꾸기" : "복구 암호 만들기", () -> {
      p.dismiss();
      protect(() -> {});
    });
    p.action("export", "보관함 내보내기", () -> {
      p.dismiss();
      exportMenu();
    });
    p.action("download", "보관함 파일 가져오기", () -> {
      p.dismiss();
      importMenu();
    });
    p.note("내보낸 파일은 복구 암호로 암호화됩니다. 휴대전화를 바꾸거나 앱을 지우기 전에 만들어 두세요.");
    keep(p.show());
  }

  // Putting songs in

  private void launch(Intent i, int request) {
    // The picker covers the app. That is not leaving it.
    hold = SystemClock.elapsedRealtime() + 2 * 60_000;
    try {
      a.startActivityForResult(i, request);
    } catch (ActivityNotFoundException e) {
      hold = 0;
      a.toast("파일을 고르는 앱을 찾을 수 없습니다");
    }
  }

  private void addMenu() {
    a.studio.menu("곡 넣기", Studio.parts("기기의 파일에서 선택|보관함의 곡에서 선택"), Studio.parts("folder|music"), i -> {
      if (i == 0)
        launch(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("audio/*").addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION), ADD);
      else pickTracks();
    });
  }

  private void pickTracks() {
    List<Track> all = new ArrayList<>(), seen = new ArrayList<>();
    for (Track t : a.library.tracks) if (!t.clip() && !t.missing) all.add(t);
    if (all.isEmpty()) {
      a.toast("보관함에 곡이 없습니다");
      return;
    }
    seen.addAll(all);
    Set<String> ids = new LinkedHashSet<>();
    LinearLayout box = a.column();
    BaseAdapter names = new BaseAdapter() {
      @Override public int getCount() { return seen.size(); }
      @Override public Track getItem(int i) { return seen.get(i); }
      @Override public long getItemId(int i) { return i; }
      @Override public View getView(int i, View old, ViewGroup parent) {
        Track t = seen.get(i);
        CheckBox c = new CheckBox(a);
        c.setText(t.title + "\n" + t.artist);
        c.setTextColor(a.ink);
        c.setTextSize(14);
        c.setMinHeight(a.dp(56));
        c.setChecked(ids.contains(t.id));
        c.setOnCheckedChangeListener((v, on) -> {
          if (on) ids.add(t.id);
          else ids.remove(t.id);
        });
        return c;
      }
    };
    a.pages.search(box, "곡 검색", "", value -> {
      java.util.function.Predicate<Track> named = Studio.named(value);
      seen.clear();
      for (Track t : all) if (named.test(t)) seen.add(t);
      names.notifyDataSetChanged();
    });
    a.space(box, 8);
    ListView view = new ListView(a);
    view.setDivider(null);
    view.setItemsCanFocus(true);
    view.setAdapter(names);
    box.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));
    keep(new SheetDialog.Builder(a).setTitle("보관함의 곡에서 선택").setFlexibleView(box)
        .validate(() -> {
          if (ids.isEmpty()) a.toast("곡을 먼저 선택해 주세요");
          return !ids.isEmpty();
        })
        .setPositiveButton("넣기", (d, w) -> {
          List<Track> picked = new ArrayList<>();
          for (Track t : all) if (ids.contains(t.id)) picked.add(t);
          add(a.studio, picked);
        }).show());
  }

  /** A long job with its own progress sheet. The vault stays open until it ends. */
  private final class Job {
    final AtomicBoolean cancelled = new AtomicBoolean();
    final TextView words = a.text("", 14, a.ink);
    final ProgressBar line = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
    final byte[] secret = key.clone();
    final SheetDialog sheet;
    private int last = -1;

    Job(String title) {
      busy++;
      LinearLayout box = a.column();
      words.setMaxLines(2);
      line.setProgressTintList(android.content.res.ColorStateList.valueOf(a.accent));
      line.setIndeterminate(true);
      box.addView(words);
      box.addView(line, new LinearLayout.LayoutParams(-1, a.dp(28)));
      sheet = keep(new SheetDialog.Builder(a).setTitle(title).setView(box)
          .setNegativeButton("취소", (d, w) -> cancelled.set(true)).show());
      sheet.setCanceledOnTouchOutside(false);
      sheet.setOnCancelListener(d -> cancelled.set(true));
    }

    boolean stopped() { return cancelled.get() || locked; }

    void show(String text, long done, long total) {
      int percent = total <= 0 ? 0 : (int) Math.min(100, 100 * done / total);
      if (percent == last && done > 0) return;
      last = percent;
      a.organizer.ui(() -> {
        if (!text.isEmpty()) words.setText(text);
        line.setIndeterminate(total <= 0);
        line.setProgress(percent);
      });
    }

    void run(Slow<Runnable> work) {
      RemoteLogins.work.execute(() -> {
        Runnable next;
        try {
          next = work.run();
        } catch (InterruptedIOException e) {
          next = () -> a.toast("취소했습니다");
        } catch (VaultLock.WrongPassword e) {
          next = () -> tell("암호가 맞지 않거나 파일이 손상되었습니다.");
        } catch (Exception e) {
          android.util.Log.w("CoolPlayer", "Vault job failed: " + e.getClass().getSimpleName());
          next = () -> tell("끝내지 못했습니다. 저장 공간과 파일을 확인한 뒤 다시 시도해 주세요.");
        } finally {
          Arrays.fill(secret, (byte) 0);
        }
        Runnable last = next;
        a.runOnUiThread(() -> {
          busy--;
          if (sheet.isShowing()) sheet.dismiss();
          if (locked || a.destroyed) return;
          last.run();
          reload(null);
        });
      });
    }
  }

  private void tell(String words) {
    if (a.visibleScreen) keep(new SheetDialog.Builder(a).setTitle("비공개 보관함").setMessage(words).setNegativeButton("닫기", null).show());
    else a.toast(words);
  }

  private InputStream source(Uri uri) throws IOException {
    if (RemoteTracks.SCHEME.equals(uri.getScheme())) return RemoteTracks.open(a, uri, 0).in;
    if ("file".equals(uri.getScheme())) return new FileInputStream(uri.getPath());
    InputStream in = a.getContentResolver().openInputStream(uri);
    if (in == null) throw new FileNotFoundException();
    return in;
  }

  private String name(Uri uri) {
    if ("content".equals(uri.getScheme()))
      try (android.database.Cursor c = a.getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
        if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
      } catch (RuntimeException unnamed) {
        // The library's own title is used below.
      }
    Track t = Library.catalog(a).byDocument(uri.toString());
    String last = String.valueOf(uri.getLastPathSegment());
    return last.contains(".") ? last : t == null ? "음악" : t.title + "." + t.format.toLowerCase(Locale.ROOT);
  }

  private void take(List<Uri> uris) {
    Job job = new Job("비공개 보관함에 넣는 중");
    job.run(() -> {
      List<Uri> safe = new ArrayList<>();
      int failed = 0;
      for (int i = 0; i < uris.size(); i++) {
        Uri uri = uris.get(i);
        String title = name(uri);
        job.show((i + 1) + " / " + uris.size() + " · " + title, i, uris.size());
        File target = new File(dir, UUID.randomUUID() + ".cpv"), tmp = File.createTempFile("import", ".tmp", dir);
        try (InputStream in = source(uri)) {
          byte[] sum = VaultFile.write(tmp, target.getName(), title, job.secret, in, job::stopped);
          VaultFile.verify(tmp, target.getName(), job.secret, sum, job::stopped);
          if (job.stopped()) throw new InterruptedIOException();
          if (!tmp.renameTo(target)) throw new IOException("Cannot store a song");
          if (!RemoteTracks.SCHEME.equals(uri.getScheme())) safe.add(uri);
        } catch (IOException | RuntimeException e) {
          if (job.stopped()) break;
          failed++;
        } finally {
          tmp.delete();
        }
      }
      int bad = failed;
      return () -> {
        if (bad > 0) a.toast(String.format(a.tr("%d곡은 읽을 수 없어 넣지 못했습니다"), bad));
        if (!safe.isEmpty()) offer(safe);
      };
    });
  }

  /** Until the original is gone, other apps still show and play the song. */
  private void offer(List<Uri> originals) {
    if (!VaultLock.ready(dir)) {
      keep(new SheetDialog.Builder(a).setTitle("암호화해서 넣었습니다")
          .setMessage("원본이 남아 있어 다른 앱에서는 계속 보입니다. 원본을 지우려면 곡을 잃어버리지 않도록 먼저 복구 암호를 만들어 주세요.")
          .setPositiveButton("복구 암호 만들기", (d, w) -> protect(() -> offer(originals)))
          .setNegativeButton("원본 남기기", null).show());
      return;
    }
    keep(new SheetDialog.Builder(a).setTitle("원본도 지울까요?")
        .setMessage(String.format(a.tr("%d곡을 암호화해서 넣고, 제대로 열리는지 확인했습니다."), originals.size()) + "\n\n"
            + a.tr("원본이 남아 있으면 다른 앱과 이 앱의 보관함에서 계속 보입니다. 원본을 지워야 정말로 숨겨집니다."))
        .setPositiveButton("원본 삭제", (d, w) -> {
          hold = SystemClock.elapsedRealtime() + 2 * 60_000;
          VaultOriginals.remove(a, originals);
        })
        .setNegativeButton("원본 남기기", null).show());
  }

  // Taking songs out

  private static String type(String name) {
    String type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(RemoteFiles.extension(name));
    return type != null && type.startsWith("audio/") ? type : name.toLowerCase(Locale.ROOT).endsWith(".flac") ? "audio/flac" : "audio/*";
  }

  private void takeOut(List<Song> list) {
    List<File> files = new ArrayList<>();
    for (Song s : list) if (!s.title.isEmpty()) files.add(s.file);
    if (files.isEmpty()) return;
    taking = files;
    if (files.size() == 1)
      launch(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
          .setType(type(list.get(0).title)).putExtra(Intent.EXTRA_TITLE, list.get(0).title), TAKE);
    else launch(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), TAKE_MANY);
  }

  private void release(List<File> files, Uri target, boolean folder) {
    Job job = new Job("보관함에서 꺼내는 중");
    job.run(() -> {
      List<File> out = new ArrayList<>();
      List<Track> tracks = new ArrayList<>();
      int failed = 0;
      Uri parent = folder ? DocumentsContract.buildDocumentUriUsingTree(target, DocumentsContract.getTreeDocumentId(target)) : null;
      for (int i = 0; i < files.size() && !job.stopped(); i++) {
        Uri uri = null;
        try (VaultFile.Reader r = new VaultFile.Reader(files.get(i), job.secret)) {
          job.show((i + 1) + " / " + files.size() + " · " + r.title, i, files.size());
          uri = folder ? DocumentsContract.createDocument(a.getContentResolver(), parent, type(r.title), r.title) : target;
          if (uri == null) throw new IOException("Cannot create a file");
          MessageDigest digest = MessageDigest.getInstance("SHA-256");
          try (InputStream in = r.stream(); OutputStream to = a.getContentResolver().openOutputStream(uri, "w")) {
            if (to == null) throw new IOException("Cannot write");
            byte[] b = new byte[BLOCK];
            for (int n; (n = in.read(b)) != -1; ) {
              if (job.stopped()) throw new InterruptedIOException();
              digest.update(b, 0, n);
              to.write(b, 0, n);
            }
          }
          try (InputStream back = a.getContentResolver().openInputStream(uri)) {
            if (!MessageDigest.isEqual(digest.digest(), VaultFile.digest(back, job::stopped))) throw new IOException("Copy differs");
          }
          out.add(files.get(i));
          try {
            Track t = Library.empty(a).add(uri);
            if (folder) t.tree = target.toString();
            tracks.add(t);
          } catch (Exception unreadableTags) {
            // The file itself is complete and can be added by hand.
          }
        } catch (IOException | RuntimeException e) {
          failed++;
          if (uri != null)
            try {
              DocumentsContract.deleteDocument(a.getContentResolver(), uri);
            } catch (IOException | RuntimeException stays) {
              // An empty file is left for the listener to remove.
            }
        }
      }
      int bad = failed;
      return () -> {
        for (Track t : tracks) if (a.library.byDocument(t.uri) == null) a.library.append(t);
        if (!tracks.isEmpty()) {
          a.library.save();
          a.render();
        }
        if (choosing) choose(false);
        if (bad > 0) a.toast(String.format(a.tr("%d곡은 꺼내지 못했습니다. 저장 위치의 공간을 확인해 주세요"), bad));
        if (out.isEmpty()) return;
        keep(new SheetDialog.Builder(a).setTitle("꺼낸 곡을 보관함에 추가했습니다")
            .setMessage("비공개 보관함에 있는 암호화된 복사본은 지울까요?")
            .setPositiveButton("복사본 삭제", (d, w) -> {
              if (playing != null && out.contains(playing.file)) {
                quit();
                bar.view.setVisibility(View.GONE);
              }
              for (File f : out) f.delete();
              reload(null);
            })
            .setNegativeButton("남기기", null).show());
      };
    });
  }

  // Moving the whole vault

  private void exportMenu() {
    if (songs.isEmpty()) {
      a.toast("내보낼 곡이 없습니다");
      return;
    }
    if (!VaultLock.ready(dir)) {
      protect(this::exportMenu);
      return;
    }
    exportPassword("");
  }

  private void exportPassword(String wrong) {
    ask("보관함 내보내기", wrong, "보관함의 모든 곡을 복구 암호로 암호화한 파일 하나로 만듭니다. 가져올 때 같은 암호가 필요합니다.", password ->
        slowly("암호를 확인하는 중", () -> VaultLock.recover(dir, password), master -> {
          Arrays.fill(master, (byte) 0);
          typed = password;
          launch(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
              .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "CoolPlayer-vault.cpvx"), EXPORT);
        }, e -> exportPassword("암호가 맞지 않습니다. 다시 확인해 주세요.")), () -> {});
  }

  private void export(Uri uri, char[] password) {
    List<File> files = new ArrayList<>();
    long sum = 0;
    int broken = 0;
    for (Song s : songs)
      if (s.title.isEmpty()) broken++;
      else {
        files.add(s.file);
        sum += s.length;
      }
    long total = sum;
    int bad = broken;
    Job job = new Job("보관함을 내보내는 중");
    job.run(() -> {
      boolean ok = false;
      try (OutputStream out = a.getContentResolver().openOutputStream(uri, "w")) {
        if (out == null) throw new IOException("Cannot write");
        VaultPack.write(out, files, job.secret, password,
            n -> job.show(String.format(a.tr("노래 %d곡"), files.size()), n, total), job::stopped);
        ok = true;
      } finally {
        Arrays.fill(password, '\0');
        if (!ok)
          try {
            DocumentsContract.deleteDocument(a.getContentResolver(), uri);
          } catch (IOException | RuntimeException stays) {
            // The unfinished file cannot be imported in any case.
          }
      }
      return () -> tell(String.format(a.tr("%d곡을 내보냈습니다. 복구 암호를 잊으면 이 파일도 열 수 없습니다."), files.size())
          + (bad > 0 ? "\n" + String.format(a.tr("손상된 %d곡은 제외했습니다."), bad) : ""));
    });
  }

  private void importMenu() {
    ask("보관함 파일 가져오기", "", "보관함을 내보낼 때 사용한 복구 암호를 입력한 뒤 파일을 골라 주세요. 이미 있는 곡은 건너뜁니다.", password -> {
      typed = password;
      launch(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), IMPORT);
    }, () -> {});
  }

  private void receive(Uri uri, char[] password) {
    Set<String> known = new HashSet<>();
    for (Song s : songs) known.add(VaultPack.same(s.title, s.length));
    Job job = new Job("보관함 파일을 가져오는 중");
    job.run(() -> {
      long size = -1;
      try (android.os.ParcelFileDescriptor fd = a.getContentResolver().openFileDescriptor(uri, "r")) {
        if (fd != null) size = fd.getStatSize();
      } catch (IOException | RuntimeException unknown) {
        // The bar only shows that something is happening.
      }
      long total = size;
      VaultPack.Result r;
      try (InputStream in = a.getContentResolver().openInputStream(uri)) {
        if (in == null) throw new IOException("Cannot read");
        r = VaultPack.read(in, dir, job.secret, password, known, n -> job.show("", n, total), job::stopped);
      } finally {
        Arrays.fill(password, '\0');
      }
      return () -> tell(String.format(a.tr("%d곡을 가져왔습니다."), r.added)
          + (r.skipped > 0 ? "\n" + String.format(a.tr("이미 있는 %d곡은 건너뛰었습니다."), r.skipped) : "")
          + (r.cut ? "\n" + a.tr("파일의 뒷부분이 손상되어 나머지는 가져오지 못했습니다.") : ""));
    });
  }

  // Playing

  private MediaPlayer player;
  private Song playing;
  private boolean ready, watching;
  private AudioManager audio;
  private AudioFocusRequest focus;
  private final Runnable clock = this::draw;
  private final BroadcastReceiver noisy = new BroadcastReceiver() {
    @Override public void onReceive(Context c, Intent i) {
      if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction())) pause();
    }
  };

  @Override public boolean playing() {
    try {
      return !locked && player != null && ready && player.isPlaying();
    } catch (IllegalStateException e) {
      return false;
    }
  }

  private void quit() {
    if (player != null) player.release();
    player = null;
    playing = null;
    ready = false;
  }

  private void pause() {
    if (playing()) player.pause();
    draw();
    SidePlayback.sync(a, this);
  }

  private boolean listen() {
    if (!watching) {
      androidx.core.content.ContextCompat.registerReceiver(a, noisy,
          new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
          androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
      watching = true;
    }
    if (audio == null) {
      audio = a.getSystemService(AudioManager.class);
      focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
          .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
              .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
          .setOnAudioFocusChangeListener(change -> {
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause();
          }, a.handler)
          .build();
    }
    if (audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return true;
    a.toast("다른 앱이 소리를 사용하고 있어 재생할 수 없습니다");
    return false;
  }

  @Override public void toggle() {
    if (locked || player == null || !ready) return;
    if (playing()) {
      pause();
      return;
    }
    if (a.player != null) a.player.pause();
    if (!listen()) return;
    player.start();
    draw();
    SidePlayback.sync(a, this);
  }

  @Override public void seek(int ms) { if (player != null && ready) player.seekTo(ms); }

  @Override public boolean over() { return locked; }

  @Override public void end() { lock(); }

  @Override public String notice() { return "비공개 보관함이 열려 있습니다"; }

  @Override public String ending() { return "잠그기"; }

  @Override public void step(int by) {
    if (playing == null) return;
    if (by < 0 && ready && player.getCurrentPosition() > 3000) {
      player.seekTo(0);
      draw();
      return;
    }
    int at = -1;
    for (int i = 0; i < songs.size(); i++) if (songs.get(i).file.equals(playing.file)) at = i;
    for (int i = at + by; i >= 0 && i < songs.size(); i += by)
      if (!songs.get(i).title.isEmpty()) {
        play(songs.get(i));
        return;
      }
    if (by > 0 && ready) {
      player.seekTo(0);
      if (player.isPlaying()) player.pause();
      draw();
      SidePlayback.sync(a, this);
    }
  }

  private void play(Song s) {
    if (locked) return;
    if (s.title.isEmpty()) {
      a.toast("파일이 손상되어 재생할 수 없습니다");
      return;
    }
    if (a.player != null) a.player.pause();
    if (!listen()) return;
    quit();
    try {
      Source source = new Source(s.file, key);
      MediaPlayer next = player = new MediaPlayer();
      playing = s;
      next.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
          .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
      next.setWakeMode(a.getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
      next.setDataSource(source);
      next.setOnPreparedListener(p -> {
        if (locked || p != player) return;
        ready = true;
        p.start();
        draw();
        SidePlayback.sync(a, this);
      });
      next.setOnCompletionListener(p -> {
        if (!locked && p == player) step(1);
      });
      next.setOnErrorListener((p, what, extra) -> {
        if (p == player) {
          ready = false;
          bar.title.setText(a.tr("이 형식은 재생할 수 없습니다"));
        }
        return true;
      });
      next.prepareAsync();
    } catch (IOException | GeneralSecurityException | RuntimeException e) {
      quit();
      a.toast("파일이 손상되어 재생할 수 없습니다");
    }
    bar.view.setVisibility(playing == null ? View.GONE : View.VISIBLE);
    bar.title.setText(playing == null ? "" : playing.name());
    rows.notifyDataSetChanged();
    draw();
  }

  private void draw() {
    a.handler.removeCallbacks(clock);
    if (locked || bar == null || player == null) return;
    boolean on = playing();
    bar.show(on, ready ? player.getCurrentPosition() : 0, ready ? Math.max(0, player.getDuration()) : 0);
    if (on && a.visibleScreen) a.handler.postDelayed(clock, 500);
    else if (on) a.handler.postDelayed(clock, 3000);
  }

  // The file format, as the player reads it

  static void write(File file, String id, String title, byte[] key, InputStream in, BooleanSupplier stop) throws Exception {
    VaultFile.write(file, id, title, key, in, stop);
  }

  static final class Source extends MediaDataSource {
    private final VaultFile.Reader reader;
    final String title;
    final long length;

    Source(File path, byte[] secret) throws IOException, GeneralSecurityException {
      reader = new VaultFile.Reader(path, secret);
      title = reader.title;
      length = reader.length;
    }

    @Override public int readAt(long pos, byte[] b, int off, int n) throws IOException { return reader.readAt(pos, b, off, n); }

    @Override public long getSize() { return length; }

    @Override public void close() throws IOException { reader.close(); }
  }
}
