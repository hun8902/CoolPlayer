package com.coolplayer.android;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.*;
import java.text.Normalizer;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/**
 * The way back in when the phone's fingerprint or face key is gone: the same vault key, sealed with
 * a key derived from a password. The biometric key keeps being invalidated as before.
 */
final class VaultLock {
  static final int ITERATIONS = 600_000;
  private static final int FEWEST = 300_000, MOST = 5_000_000;
  private static final byte[] MAGIC = {'C', 'P', 'V', 'R', 1};
  static final int SIZE = 5 + 4 + 16 + 12 + 48;

  static final class WrongPassword extends GeneralSecurityException {
    WrongPassword(Throwable cause) { super("Wrong password or damaged file", cause); }
  }

  private static SecretKeySpec derive(char[] password, byte[] salt, int iterations) throws GeneralSecurityException {
    // The same letters typed on another keyboard must give the same key.
    char[] same = Normalizer.normalize(new String(password), Normalizer.Form.NFC).toCharArray();
    PBEKeySpec spec = new PBEKeySpec(same, salt, iterations, 256);
    Arrays.fill(same, '\0');
    try {
      byte[] raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
      SecretKeySpec key = new SecretKeySpec(raw, "AES");
      Arrays.fill(raw, (byte) 0);
      return key;
    } finally {
      spec.clearPassword();
    }
  }

  /** @param use what the sealed key is for; it cannot be opened as anything else. */
  static byte[] wrap(char[] password, byte[] secret, String use) throws GeneralSecurityException {
    return wrap(password, secret, use, ITERATIONS);
  }

  static byte[] wrap(char[] password, byte[] secret, String use, int iterations) throws GeneralSecurityException {
    byte[] salt = new byte[16], iv = new byte[12];
    SecureRandom random = new SecureRandom();
    random.nextBytes(salt);
    random.nextBytes(iv);
    byte[] head = ByteBuffer.allocate(37).put(MAGIC).putInt(iterations).put(salt).put(iv).array();
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.ENCRYPT_MODE, derive(password, salt, iterations), new GCMParameterSpec(128, iv));
    c.updateAAD(head);
    c.updateAAD(use.getBytes(StandardCharsets.UTF_8));
    return ByteBuffer.allocate(SIZE).put(head).put(c.doFinal(secret)).array();
  }

  static byte[] unwrap(char[] password, byte[] sealed, String use) throws IOException, GeneralSecurityException {
    if (sealed.length != SIZE || !Arrays.equals(Arrays.copyOf(sealed, 5), MAGIC)) throw new IOException("Not a key file");
    ByteBuffer b = ByteBuffer.wrap(sealed, 5, SIZE - 5);
    int iterations = b.getInt();
    if (iterations < FEWEST || iterations > MOST) throw new IOException("Not a key file");
    byte[] salt = new byte[16], iv = new byte[12];
    b.get(salt).get(iv);
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.DECRYPT_MODE, derive(password, salt, iterations), new GCMParameterSpec(128, iv));
    c.updateAAD(sealed, 0, 37);
    c.updateAAD(use.getBytes(StandardCharsets.UTF_8));
    try {
      return c.doFinal(sealed, 37, 48);
    } catch (AEADBadTagException e) {
      throw new WrongPassword(e);
    }
  }

  static File file(File vault) { return new File(vault, "recovery"); }

  static boolean ready(File vault) { return file(vault).length() == SIZE; }

  static void protect(File vault, byte[] master, char[] password) throws IOException, GeneralSecurityException {
    byte[] sealed = wrap(password, master, "vault");
    if (!MessageDigest.isEqual(unwrap(password, sealed, "vault"), master)) throw new IOException("Key check failed");
    VaultFile.replace(file(vault), sealed);
  }

  static byte[] recover(File vault, char[] password) throws IOException, GeneralSecurityException {
    return unwrap(password, Files.readAllBytes(file(vault).toPath()), "vault");
  }

  /** @return why a password is too easy to guess, or null. */
  static String weakness(String password) {
    if (password.codePointCount(0, password.length()) < 10) return "10자 이상으로 정해 주세요";
    if (password.matches("\\d+")) return "숫자만으로는 쉽게 알아낼 수 있습니다. 글자를 섞어 주세요";
    if (password.codePoints().distinct().count() < 5) return "같은 글자가 너무 많습니다. 다른 글자를 섞어 주세요";
    String plain = password.toLowerCase(Locale.ROOT);
    for (String common : new String[] {"password", "qwerty", "12345678", "asdfghjk", "coolplayer", "비밀번호", "abcdefgh"})
      if (plain.contains(common) && plain.length() < common.length() + 8) return "많이 쓰는 암호입니다. 다른 암호로 정해 주세요";
    return null;
  }
}
