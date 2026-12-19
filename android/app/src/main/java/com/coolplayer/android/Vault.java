package com.coolplayer.android;

import android.content.*;
import android.hardware.biometrics.BiometricPrompt;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.security.keystore.*;
import android.view.WindowManager;
import android.widget.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

@androidx.annotation.RequiresApi(28)
final class Vault {
  static final String ALIAS = "coolplayer.vault.v1";
  static final int BLOCK = 65536;
  final MainActivity a;
  final File dir;
  volatile boolean locked;
  byte[] key;
  MediaPlayer player;
  AudioManager audio;
  AudioFocusRequest focus;
  boolean watching;
  final BroadcastReceiver noisy =
      new BroadcastReceiver() {
        public void onReceive(Context c, Intent i) {
          if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction())) lock();
        }
      };
  SheetDialog panel;
  CancellationSignal signal = new CancellationSignal();

  Vault(MainActivity a) {
    this.a = a;
    dir = new File(a.getNoBackupFilesDir(), "vault");
  }

  static void show(Studio s) {
    s.menu(
        "비공개 보관함 · 생체 인증",
        Studio.parts("잠금 해제|외부 음악을 암호화하여 복사"),
        i -> {
          if (i == 0) open(s, null);
          else
            s.confirm(
                "원본 유지",
                "원본은 기존 위치에 남습니다. 복사본은 이 기기에서만 열 수 있으며 앱 삭제나 생체 정보 변경 시 복구하지 못할 수 있습니다.",
                () ->
                    s.a.startActivityForResult(
                        new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .setType("audio/*")
                            .addCategory(Intent.CATEGORY_OPENABLE),
                        310));
        });
  }

  static void open(Studio s, Uri source) {
    if (s.vault != null) s.vault.lock();
    s.vault = new Vault(s.a);
    s.vault.auth(source);
  }

  void auth(Uri source) {
    try {
      if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException();
      File file = new File(dir, "key");
      boolean init = !file.exists();
      KeyStore store = KeyStore.getInstance("AndroidKeyStore");
      store.load(null);
      if (!store.containsAlias(ALIAS)) {
        if (!init) throw new IOException();
        KeyGenerator gen = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        gen.init(
            new KeyGenParameterSpec.Builder(
                    ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
                .build());
        gen.generateKey();
      }
      Key auth = store.getKey(ALIAS, null);
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      byte[] saved = init ? null : java.nio.file.Files.readAllBytes(file.toPath());
      if (init) c.init(Cipher.ENCRYPT_MODE, auth);
      else c.init(Cipher.DECRYPT_MODE, auth, new GCMParameterSpec(128, saved, 0, 12));
      BiometricPrompt.Builder prompt =
          new BiometricPrompt.Builder(a)
              .setTitle("비공개 보관함")
              .setNegativeButton("취소", a.getMainExecutor(), (d, w) -> lock());
      if (Build.VERSION.SDK_INT >= 30)
        prompt.setAllowedAuthenticators(
            android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG);
      prompt
          .build()
          .authenticate(
              new BiometricPrompt.CryptoObject(c),
              signal,
              a.getMainExecutor(),
              new BiometricPrompt.AuthenticationCallback() {
                public void onAuthenticationError(int code, CharSequence reason) {
                  if (!locked) a.toast(reason.toString());
                  lock();
                }

                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                  if (locked || !a.visibleScreen) return;
                  try {
                    Cipher verified = result.getCryptoObject().getCipher();
                    if (init) {
                      key = new byte[32];
                      new SecureRandom().nextBytes(key);
                      byte[] data = verified.doFinal(key);
                      File tmp = File.createTempFile("master", ".tmp", dir);
                      try (FileOutputStream out = new FileOutputStream(tmp)) {
                        out.write(verified.getIV());
                        out.write(data);
                        out.getFD().sync();
                      }
                      if (file.exists() || !tmp.renameTo(file)) throw new IOException();
                    } else key = verified.doFinal(saved, 12, saved.length - 12);
                    load(source);
                  } catch (Exception e) {
                    fail();
                  }
                }
              });
    } catch (Exception e) {
      fail();
    }
  }

  void fail() {
    if (!locked) a.toast("생체 인증 또는 보관함 키를 확인하세요");
    lock();
  }

  void lock() {
    if (locked) return;
    locked = true;
    signal.cancel();
    if (player != null) {
      player.release();
      player = null;
    }
    if (watching) {
      a.unregisterReceiver(noisy);
      watching = false;
    }
    if (audio != null && focus != null) audio.abandonAudioFocusRequest(focus);
    if (panel != null) panel.dismiss();
    if (key != null) Arrays.fill(key, (byte) 0);
  }

  static Cipher chunk(byte[] key, byte[] nonce, long index, String id, int mode) throws Exception {
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
    cipher.updateAAD(id.getBytes(StandardCharsets.UTF_8));
    cipher.updateAAD(ByteBuffer.allocate(8).putLong(index).array());
    return cipher;
  }

  static void write(
      File file,
      String id,
      String title,
      byte[] key,
      InputStream in,
      java.util.function.BooleanSupplier stop)
      throws Exception {
    try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
      out.setLength(0);
      out.seek(540);
      long index = 0, total = 0;
      byte[] buf = new byte[BLOCK];
      SecureRandom random = new SecureRandom();
      while (true) {
        int n = 0, r;
        while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) n += r;
        if (n == 0) break;
        if (stop.getAsBoolean()) throw new IOException();
        byte[] iv = new byte[12];
        random.nextBytes(iv);
        out.write(iv);
        out.write(chunk(key, iv, index++, id, Cipher.ENCRYPT_MODE).doFinal(buf, 0, n));
        total += n;
      }
      if (total == 0) throw new IOException();
      byte[] iv = new byte[12];
      random.nextBytes(iv);
      out.seek(0);
      out.write(iv);
      byte[] text =
          title.substring(0, Math.min(100, title.length())).getBytes(StandardCharsets.UTF_8);
      out.write(
          chunk(key, iv, -1, id, Cipher.ENCRYPT_MODE)
              .doFinal(
                  ByteBuffer.allocate(512).putLong(total).putInt(text.length).put(text).array()));
      out.getFD().sync();
    }
  }

  static final class Source extends MediaDataSource {
    final RandomAccessFile f;
    final byte[] key;
    final String id, title;
    final long length;
    byte[] block;
    long page = -1;

    Source(File path, byte[] secret) throws Exception {
      key = secret.clone();
      id = path.getName();
      f = new RandomAccessFile(path, "r");
      try {
        ByteBuffer header = ByteBuffer.wrap(read(-1, 512));
        length = header.getLong();
        int n = header.getInt();
        if (n < 0
            || n > 500
            || length <= 0
            || f.length() != 540 + length + 28 * ((length + BLOCK - 1) / BLOCK))
          throw new IOException();
        title = new String(header.array(), 12, n, StandardCharsets.UTF_8);
      } catch (Exception e) {
        close();
        throw e;
      }
    }

    byte[] read(long i, int len) throws Exception {
      byte[] iv = new byte[12], data = new byte[len + 16];
      f.readFully(iv);
      f.readFully(data);
      return chunk(key, iv, i, id, Cipher.DECRYPT_MODE).doFinal(data);
    }

    public synchronized int readAt(long pos, byte[] b, int off, int n) throws IOException {
      if (pos < 0 || pos >= length) return -1;
      long i = pos / BLOCK;
      if (i != page)
        try {
          f.seek(540 + i * (BLOCK + 28L));
          block = read(i, (int) Math.min(BLOCK, length - i * BLOCK));
          page = i;
        } catch (Exception e) {
          throw new IOException(e);
        }
      int start = (int) (pos % BLOCK), count = Math.min(block.length - start, n);
      System.arraycopy(block, start, b, off, count);
      return count;
    }

    public long getSize() {
      return length;
    }

    public synchronized void close() throws IOException {
      Arrays.fill(key, (byte) 0);
      if (block != null) Arrays.fill(block, (byte) 0);
      f.close();
    }
  }

  void load(Uri uri) {
    LinearLayout box = a.column();
    TextView status = a.text("불러오는 중", 16, a.ink);
    box.addView(status);
    panel =
        new SheetDialog.Builder(a)
            .setTitle("비공개 보관함")
            .setView(box)
            .setNegativeButton("잠금", null)
            .show();
    panel.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    panel.setOnDismissListener(d -> lock());
    byte[] secret = key.clone();
    a.io.execute(
        () -> {
          File tmp = null;
          try {
            if (uri != null) {
              String title = "음악";
              try (android.database.Cursor c =
                  a.getContentResolver()
                      .query(uri, new String[] {"_display_name"}, null, null, null)) {
                if (c != null && c.moveToFirst() && !c.isNull(0)) title = c.getString(0);
              }
              String id = UUID.randomUUID() + ".cpv";
              tmp = File.createTempFile("import", ".tmp", dir);
              try (InputStream in = a.getContentResolver().openInputStream(uri)) {
                write(tmp, id, title, secret, in, () -> locked);
              }
              if (locked || !tmp.renameTo(new File(dir, id))) throw new IOException();
            }
            Map<File, String> names = new LinkedHashMap<>();
            for (File f :
                Objects.requireNonNull(dir.listFiles(x -> x.getName().endsWith(".cpv")))) {
              if (locked) return;
              try (Source source = new Source(f, secret)) {
                names.put(f, source.title);
              } catch (Exception e) {
                names.put(f, "읽을 수 없는 파일");
              }
            }
            a.organizer.ui(
                () -> {
                  if (locked) return;
                  status.setText(names.isEmpty() ? "아직 추가한 음악이 없습니다" : "곡을 눌러 재생 · 길게 눌러 복사본 삭제");
                  names.forEach(
                      (file, name) -> {
                        android.view.View button = a.button(name, () -> play(file, status));
                        box.addView(button);
                        button.setOnLongClickListener(
                            v -> {
                              if (!locked)
                                a.studio.confirm(
                                    "암호화한 복사본 삭제",
                                    "외부 원본은 유지됩니다.",
                                    () -> {
                                      if (!locked && file.delete()) box.removeView(button);
                                    });
                              return true;
                            });
                      });
                  box.addView(
                      a.button(
                          "재생 / 일시정지",
                          () -> {
                            if (player != null)
                              try {
                                if (player.isPlaying()) player.pause();
                                else player.start();
                              } catch (Exception ignored) {
                              }
                          }));
                });
          } catch (Exception e) {
            a.organizer.ui(this::fail);
          } finally {
            if (tmp != null) tmp.delete();
            Arrays.fill(secret, (byte) 0);
          }
        });
  }

  void play(File file, TextView status) {
    if (locked) return;
    try {
      if (a.player != null) a.player.pause();
      if (!watching) {
        androidx.core.content.ContextCompat.registerReceiver(
            a,
            noisy,
            new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
        watching = true;
      }
      if (audio == null) {
        audio = a.getSystemService(AudioManager.class);
        focus =
            new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setOnAudioFocusChangeListener(
                    change -> {
                      if (change < 0) lock();
                    },
                    a.handler)
                .build();
      }
      if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
        lock();
        return;
      }
      if (player != null) {
        player.release();
        player = null;
      }
      Source source = new Source(file, key);
      status.setText(source.title);
      player = new MediaPlayer();
      player.setDataSource(source);
      player.setOnPreparedListener(
          p -> {
            if (!locked && p == player) p.start();
          });
      player.setOnErrorListener(
          (p, x, y) -> {
            status.setText("재생할 수 없습니다");
            return true;
          });
      player.prepareAsync();
    } catch (Exception e) {
      a.toast("재생할 수 없습니다");
    }
  }
}
