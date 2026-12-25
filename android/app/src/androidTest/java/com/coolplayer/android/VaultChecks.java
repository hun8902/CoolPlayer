package com.coolplayer.android;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;

/** The vault's own rules, without the key store. Runs on a phone and on a desktop. */
final class VaultChecks {
  interface Check { void that(boolean ok, String name); }

  interface Work { void run() throws Exception; }

  static boolean fails(Work w) {
    try {
      w.run();
      return false;
    } catch (Exception e) {
      return true;
    }
  }

  static byte[] song(int seed, int size) {
    byte[] b = new byte[size];
    new Random(seed).nextBytes(b);
    return b;
  }

  static byte[] all(File f, byte[] key) throws Exception {
    try (VaultFile.Reader r = new VaultFile.Reader(f, key)) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] b = new byte[10_007];
      InputStream in = r.stream();
      for (int n; (n = in.read(b)) != -1; ) out.write(b, 0, n);
      return out.toByteArray();
    }
  }

  /** The writer of version 3.2, kept here to prove that its files still open. */
  static void old(File file, String title, byte[] key, byte[] data) throws Exception {
    String id = file.getName();
    SecureRandom random = new SecureRandom();
    try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
      out.seek(540);
      long index = 0;
      for (int at = 0; at < data.length; at += 65536) {
        byte[] iv = new byte[12];
        random.nextBytes(iv);
        out.write(iv);
        out.write(cipher(key, iv, index++, id).doFinal(data, at, Math.min(65536, data.length - at)));
      }
      byte[] iv = new byte[12], text = title.getBytes(StandardCharsets.UTF_8);
      random.nextBytes(iv);
      out.seek(0);
      out.write(iv);
      out.write(cipher(key, iv, -1, id).doFinal(
          ByteBuffer.allocate(512).putLong(data.length).putInt(text.length).put(text).array()));
    }
  }

  private static Cipher cipher(byte[] key, byte[] iv, long index, String id) throws Exception {
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
    c.updateAAD(id.getBytes(StandardCharsets.UTF_8));
    c.updateAAD(ByteBuffer.allocate(8).putLong(index).array());
    return c;
  }

  static void flip(File f, long at) throws IOException {
    try (RandomAccessFile r = new RandomAccessFile(f, "rw")) {
      r.seek(at);
      int v = r.read();
      r.seek(at);
      r.write(v ^ 1);
    }
  }

  static void clear(File dir) {
    File[] list = dir.listFiles();
    if (list != null) for (File f : list) clear(f);
    dir.delete();
  }

  static void run(Check check, File home) throws Exception {
    File vault = new File(home, "vault-check"), other = new File(home, "vault-check-2");
    clear(vault);
    clear(other);
    if (!vault.mkdirs() || !other.mkdirs()) throw new IOException("Cannot create test folders");
    try {
      byte[] master = song(1, 32), data = song(2, 200_000);
      char[] password = "고양이와 산책 27번".toCharArray();

      // An old vault: only its files and the key the fingerprint unlocked.
      File legacy = new File(vault, UUID.randomUUID() + ".cpv");
      old(legacy, "옛날 노래.mp3", master, data);
      check.that(Arrays.equals(all(legacy, master), data), "old file opens unchanged");
      check.that(!VaultLock.ready(vault), "old vault has no recovery password");
      VaultLock.protect(vault, master, password);
      check.that(VaultLock.ready(vault), "recovery password added to the old vault");
      byte[] again = VaultLock.recover(vault, "고양이와 산책 27번".toCharArray());
      check.that(Arrays.equals(again, master) && Arrays.equals(all(legacy, again), data), "old file opens after recovery");
      check.that(Arrays.equals(VaultLock.recover(vault,
          java.text.Normalizer.normalize("고양이와 산책 27번", java.text.Normalizer.Form.NFD).toCharArray()), master),
          "same letters from another keyboard");
      try {
        VaultLock.recover(vault, "고양이와 산책 28번".toCharArray());
        check.that(false, "wrong password refused");
      } catch (VaultLock.WrongPassword expected) {
        check.that(true, "wrong password refused");
      }
      VaultLock.protect(vault, master, "새로 바꾼 암호 문장".toCharArray());
      check.that(fails(() -> VaultLock.recover(vault, password)), "old password stops working after a change");
      byte[] sealed = Files.readAllBytes(VaultLock.file(vault).toPath());
      check.that(sealed.length == VaultLock.SIZE && ByteBuffer.wrap(sealed, 5, 4).getInt() == 600_000, "strong derivation");
      for (int at : new int[] {6, 12, 30, 50}) {
        byte[] bad = sealed.clone();
        bad[at] ^= 1;
        check.that(fails(() -> VaultLock.unwrap("새로 바꾼 암호 문장".toCharArray(), bad, "vault")), "changed key file refused " + at);
      }
      byte[] weak = sealed.clone();
      ByteBuffer.wrap(weak, 5, 4).putInt(1000);
      check.that(fails(() -> VaultLock.unwrap("새로 바꾼 암호 문장".toCharArray(), weak, "vault")), "fewer rounds refused");
      check.that(fails(() -> VaultLock.unwrap("새로 바꾼 암호 문장".toCharArray(), sealed, "export")), "key file is for the vault only");
      for (String easy : new String[] {"1234", "123456789012", "aaaaaaaaaaaa", "password12", "비밀번호비밀번호12"})
        check.that(VaultLock.weakness(easy) != null, "easy password refused " + easy);
      check.that(VaultLock.weakness("산책하는 고양이 셋") == null && VaultLock.weakness("violet-harbor-92") == null, "good password accepted");

      // New files, checked after writing.
      File fresh = new File(vault, UUID.randomUUID() + ".cpv");
      byte[] sum = VaultFile.write(fresh, fresh.getName(), "새 노래.flac", master, new ByteArrayInputStream(data), () -> false);
      VaultFile.verify(fresh, fresh.getName(), master, sum, () -> false);
      check.that(Arrays.equals(all(fresh, master), data), "new file");
      check.that(fails(() -> VaultFile.verify(fresh, fresh.getName(), master, new byte[32], () -> false)), "a different copy is noticed");
      check.that(fails(() -> all(fresh, song(9, 32))), "another key is refused");
      File renamed = new File(vault, UUID.randomUUID() + ".cpv");
      Files.copy(fresh.toPath(), renamed.toPath());
      check.that(fails(() -> all(renamed, master)), "a file under another name is refused");
      renamed.delete();
      StringBuilder longer = new StringBuilder();
      for (int i = 0; i < 40; i++) longer.append("긴 제목 ");
      check.that(VaultFile.title(longer + ".flac").endsWith(".flac") && VaultFile.title(longer + ".flac").length() <= 100, "long title keeps its extension");

      // The export file.
      ByteArrayOutputStream packed = new ByteArrayOutputStream();
      List<File> songs = Arrays.asList(legacy, fresh);
      VaultPack.write(packed, songs, master, password, n -> {}, () -> false);
      byte[] pack = packed.toByteArray();
      String visible = new String(pack, StandardCharsets.UTF_8);
      check.that(!visible.contains("노래") && !visible.contains(".flac"), "titles are not readable in the export");
      byte[] second = song(3, 32);
      Set<String> known = new HashSet<>();
      VaultPack.Result r = VaultPack.read(new ByteArrayInputStream(pack), other, second, password, known, n -> {}, () -> false);
      check.that(r.added == 2 && r.skipped == 0 && !r.cut, "import into another vault");
      Set<String> titles = new TreeSet<>();
      for (File f : Objects.requireNonNull(other.listFiles()))
        try (VaultFile.Reader x = new VaultFile.Reader(f, second)) {
          titles.add(x.title);
          check.that(Arrays.equals(all(f, second), data), "imported song " + x.title);
        }
      check.that(titles.equals(new TreeSet<>(Arrays.asList("옛날 노래.mp3", "새 노래.flac"))), "imported titles");
      r = VaultPack.read(new ByteArrayInputStream(pack), other, second, password, known, n -> {}, () -> false);
      check.that(r.added == 0 && r.skipped == 2 && !r.cut, "second import adds nothing");
      check.that(fails(() -> VaultPack.read(new ByteArrayInputStream(pack), other, second, "다른 암호 문장".toCharArray(),
          new HashSet<>(), n -> {}, () -> false)), "import with a wrong password");
      byte[] damaged = pack.clone();
      damaged[pack.length - 150_000] ^= 1;
      r = VaultPack.read(new ByteArrayInputStream(damaged), other, second, password, new HashSet<>(), n -> {}, () -> false);
      check.that(r.added == 1 && r.cut, "damage in the second song keeps the first");
      r = VaultPack.read(new ByteArrayInputStream(pack, 0, pack.length - 37), other, second, password, new HashSet<>(), n -> {}, () -> false);
      check.that(r.added == 2 && r.cut, "missing end is reported");
      check.that(fails(() -> VaultPack.read(new ByteArrayInputStream(song(5, 5000)), other, second, password,
          new HashSet<>(), n -> {}, () -> false)), "another file is refused");
      for (File f : Objects.requireNonNull(other.listFiles())) check.that(!f.getName().endsWith(".tmp"), "no half files stay");

      // Tampering inside the vault.
      flip(fresh, 540 + 65536 + 28 + 100);
      try (VaultFile.Reader x = new VaultFile.Reader(fresh, master)) {
        byte[] one = new byte[1];
        check.that(x.readAt(0, one, 0, 1) == 1, "untouched block still opens");
        check.that(fails(() -> x.readAt(70_000, one, 0, 1)), "changed block refused");
      }
      try (RandomAccessFile cut = new RandomAccessFile(legacy, "rw")) {
        cut.setLength(cut.length() - 100);
      }
      check.that(fails(() -> all(legacy, master)), "shortened file refused");
    } finally {
      clear(vault);
      clear(other);
    }
  }
}
