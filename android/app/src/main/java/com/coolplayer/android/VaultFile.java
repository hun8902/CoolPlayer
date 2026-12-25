package com.coolplayer.android;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.spec.*;

/**
 * One encrypted song. A 540-byte header holds the length and the title, then every 64 KB block is
 * sealed on its own, tied to the file's ID and its place, so blocks cannot be swapped or cut off.
 */
final class VaultFile {
  static final int BLOCK = 65536, HEADER = 540;

  static Cipher chunk(byte[] key, byte[] nonce, long index, String id, int mode) throws GeneralSecurityException {
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
    cipher.updateAAD(id.getBytes(StandardCharsets.UTF_8));
    cipher.updateAAD(ByteBuffer.allocate(8).putLong(index).array());
    return cipher;
  }

  static byte[] seal(byte[] key, long index, String id, byte[] plain, int length) throws GeneralSecurityException {
    byte[] iv = new byte[12];
    new SecureRandom().nextBytes(iv);
    byte[] sealed = chunk(key, iv, index, id, Cipher.ENCRYPT_MODE).doFinal(plain, 0, length);
    byte[] out = Arrays.copyOf(iv, 12 + sealed.length);
    System.arraycopy(sealed, 0, out, 12, sealed.length);
    return out;
  }

  static byte[] unseal(byte[] key, long index, String id, byte[] sealed) throws GeneralSecurityException {
    return chunk(key, Arrays.copyOf(sealed, 12), index, id, Cipher.DECRYPT_MODE).doFinal(sealed, 12, sealed.length - 12);
  }

  /** Keeps the extension when a long name has to be shortened. */
  static String title(String name) {
    String tail = name.matches("(?s).*\\.[A-Za-z0-9]{1,5}") ? name.substring(name.lastIndexOf('.')) : "";
    String stem = name.substring(0, name.length() - tail.length());
    if (stem.length() + tail.length() > 100) stem = stem.substring(0, 100 - tail.length());
    if (!stem.isEmpty() && Character.isHighSurrogate(stem.charAt(stem.length() - 1))) stem = stem.substring(0, stem.length() - 1);
    return stem + tail;
  }

  static byte[] header(String title, long total) {
    byte[] text = title(title).getBytes(StandardCharsets.UTF_8);
    return ByteBuffer.allocate(512).putLong(total).putInt(text.length).put(text).array();
  }

  static long blocks(long length) { return (length + BLOCK - 1) / BLOCK; }

  static long size(long length) { return HEADER + length + 28 * blocks(length); }

  /** @return the SHA-256 of everything that was read from {@code in}. */
  static byte[] write(File file, String id, String title, byte[] key, InputStream in, BooleanSupplier stop)
      throws IOException, GeneralSecurityException {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
      out.setLength(0);
      out.seek(HEADER);
      long index = 0, total = 0;
      byte[] buf = new byte[BLOCK];
      while (true) {
        int n = 0, r;
        while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) n += r;
        if (n == 0) break;
        if (stop.getAsBoolean()) throw new InterruptedIOException();
        digest.update(buf, 0, n);
        out.write(seal(key, index++, id, buf, n));
        total += n;
      }
      Arrays.fill(buf, (byte) 0);
      if (total == 0) throw new EOFException();
      out.seek(0);
      out.write(seal(key, -1, id, header(title, total), 512));
      out.getFD().sync();
    }
    return digest.digest();
  }

  static final class Reader implements Closeable {
    final RandomAccessFile f;
    final byte[] key;
    final String id, title;
    final long length;
    private byte[] block;
    private long page = -1;

    Reader(File path, byte[] secret) throws IOException, GeneralSecurityException { this(path, path.getName(), secret); }

    Reader(File path, String id, byte[] secret) throws IOException, GeneralSecurityException {
      key = secret.clone();
      this.id = id;
      f = new RandomAccessFile(path, "r");
      try {
        ByteBuffer header = ByteBuffer.wrap(read(-1, 512));
        length = header.getLong();
        int n = header.getInt();
        if (n < 0 || n > 500 || length <= 0 || f.length() != size(length)) throw new IOException("Damaged file");
        title = new String(header.array(), 12, n, StandardCharsets.UTF_8);
      } catch (IOException | GeneralSecurityException | RuntimeException e) {
        close();
        throw e;
      }
    }

    private byte[] read(long i, int len) throws IOException, GeneralSecurityException {
      byte[] sealed = new byte[len + 28];
      f.readFully(sealed);
      return unseal(key, i, id, sealed);
    }

    synchronized int readAt(long pos, byte[] b, int off, int n) throws IOException {
      if (pos < 0 || pos >= length) return -1;
      long i = pos / BLOCK;
      if (i != page)
        try {
          f.seek(HEADER + i * (BLOCK + 28L));
          block = read(i, (int) Math.min(BLOCK, length - i * BLOCK));
          page = i;
        } catch (GeneralSecurityException e) {
          throw new IOException("Damaged file", e);
        }
      int start = (int) (pos % BLOCK), count = Math.min(block.length - start, n);
      System.arraycopy(block, start, b, off, count);
      return count;
    }

    InputStream stream() {
      return new InputStream() {
        private long at;

        @Override public int read() throws IOException {
          byte[] one = new byte[1];
          return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
          if (len == 0) return 0;
          int n = readAt(at, b, off, len);
          if (n > 0) at += n;
          return n;
        }
      };
    }

    @Override public synchronized void close() throws IOException {
      Arrays.fill(key, (byte) 0);
      if (block != null) Arrays.fill(block, (byte) 0);
      f.close();
    }
  }

  static byte[] digest(InputStream in, BooleanSupplier stop) throws IOException, GeneralSecurityException {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    byte[] b = new byte[BLOCK];
    for (int n; (n = in.read(b)) != -1; ) {
      if (stop.getAsBoolean()) throw new InterruptedIOException();
      digest.update(b, 0, n);
    }
    Arrays.fill(b, (byte) 0);
    return digest.digest();
  }

  /** Reads a finished copy back from the disk before anyone relies on it. */
  static void verify(File file, String id, byte[] key, byte[] expected, BooleanSupplier stop)
      throws IOException, GeneralSecurityException {
    try (Reader r = new Reader(file, id, key)) {
      if (!MessageDigest.isEqual(digest(r.stream(), stop), expected)) throw new IOException("Copy differs");
    }
  }

  /** Replaces a small file in one step, so a crash leaves either the old or the new one. */
  static void replace(File target, byte[] data) throws IOException {
    File tmp = File.createTempFile("save", ".tmp", target.getParentFile());
    try {
      try (FileOutputStream out = new FileOutputStream(tmp)) {
        out.write(data);
        out.getFD().sync();
      }
      if (!tmp.renameTo(target)) throw new IOException("Cannot replace " + target.getName());
    } finally {
      tmp.delete();
    }
  }
}
