package com.coolplayer.android;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.*;

/**
 * All songs of a vault in one file that only the recovery password opens. Songs follow each other in
 * the same sealed blocks the vault uses, and a sealed count at the end shows that none is missing.
 */
final class VaultPack {
  private static final byte[] MAGIC = {'C', 'P', 'V', 'X', 1};

  static final class Result {
    int added, skipped;
    /** The end of the file was missing or damaged. What came before it was still good. */
    boolean cut;
  }

  private static String name(byte[] pack, long number) { return VaultPack.hex(pack) + "/" + number; }

  static String hex(byte[] b) {
    StringBuilder s = new StringBuilder();
    for (byte v : b) s.append(String.format(Locale.ROOT, "%02x", v & 255));
    return s.toString();
  }

  static void write(OutputStream target, List<File> songs, byte[] master, char[] password, LongConsumer moved,
      BooleanSupplier stop) throws IOException, GeneralSecurityException {
    byte[] pack = new byte[16], key = new byte[32];
    SecureRandom random = new SecureRandom();
    random.nextBytes(pack);
    random.nextBytes(key);
    DataOutputStream out = new DataOutputStream(new BufferedOutputStream(target, 131072));
    out.write(MAGIC);
    out.write(pack);
    out.write(VaultLock.wrap(password, key, "export " + hex(pack)));
    long number = 0, sum = 0;
    byte[] b = new byte[VaultFile.BLOCK];
    for (File song : songs)
      try (VaultFile.Reader r = new VaultFile.Reader(song, master)) {
        String id = name(pack, number++);
        out.writeByte(1);
        out.write(VaultFile.seal(key, -1, id, VaultFile.header(r.title, r.length), 512));
        long index = 0;
        for (long at = 0; at < r.length; ) {
          if (stop.getAsBoolean()) throw new InterruptedIOException();
          int n = r.readAt(at, b, 0, b.length);
          out.write(VaultFile.seal(key, index++, id, b, n));
          at += n;
          moved.accept(sum += n);
        }
      }
    out.writeByte(0);
    out.write(VaultFile.seal(key, -2, hex(pack), ByteBuffer.allocate(8).putLong(number).array(), 8));
    out.flush();
    Arrays.fill(b, (byte) 0);
    Arrays.fill(key, (byte) 0);
  }

  /** @param known title and length of songs that are already there, as {@link #same}. */
  static Result read(InputStream source, File vault, byte[] master, char[] password, Set<String> known,
      LongConsumer moved, BooleanSupplier stop) throws IOException, GeneralSecurityException {
    DataInputStream in = new DataInputStream(new BufferedInputStream(source, 131072));
    byte[] magic = new byte[5], pack = new byte[16], wrapped = new byte[VaultLock.SIZE];
    try {
      in.readFully(magic);
      in.readFully(pack);
      in.readFully(wrapped);
    } catch (EOFException e) {
      throw new IOException("Not a vault file");
    }
    if (!Arrays.equals(magic, MAGIC)) throw new IOException("Not a vault file");
    byte[] key = VaultLock.unwrap(password, wrapped, "export " + hex(pack));
    Result result = new Result();
    long[] sum = {0};
    try {
      for (long number = 0; ; number++) {
        int kind = in.read();
        if (kind == 0) {
          byte[] end = new byte[36];
          in.readFully(end);
          long count = ByteBuffer.wrap(VaultFile.unseal(key, -2, hex(pack), end)).getLong();
          result.cut = count != number || in.read() != -1;
          return result;
        }
        if (kind != 1) throw new EOFException();
        song(in, vault, master, key, name(pack, number), known, result, n -> moved.accept(sum[0] += n), stop);
      }
    } catch (InterruptedIOException e) {
      throw e;
    } catch (EOFException | GeneralSecurityException damaged) {
      if (result.added + result.skipped == 0) throw new IOException("Damaged vault file", damaged);
      result.cut = true;
      return result;
    } finally {
      Arrays.fill(key, (byte) 0);
    }
  }

  static String same(String title, long length) { return length + " " + title; }

  private static void song(DataInputStream in, File vault, byte[] master, byte[] key, String id, Set<String> known,
      Result result, LongConsumer moved, BooleanSupplier stop) throws IOException, GeneralSecurityException {
    byte[] head = new byte[VaultFile.HEADER];
    in.readFully(head);
    ByteBuffer info = ByteBuffer.wrap(VaultFile.unseal(key, -1, id, head));
    long length = info.getLong();
    int n = info.getInt();
    if (length <= 0 || n < 0 || n > 500) throw new EOFException();
    String title = new String(info.array(), 12, n, StandardCharsets.UTF_8);
    boolean skip = known.contains(same(title, length));
    InputStream plain = new InputStream() {
      private long left = length, index;
      private byte[] block = new byte[0];
      private int at;

      @Override public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
      }

      @Override public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) return 0;
        if (at == block.length) {
          if (left == 0) return -1;
          byte[] sealed = new byte[(int) Math.min(VaultFile.BLOCK, left) + 28];
          in.readFully(sealed);
          try {
            block = VaultFile.unseal(key, index++, id, sealed);
          } catch (GeneralSecurityException e) {
            throw new EOFException("Damaged block");
          }
          left -= block.length;
          at = 0;
          moved.accept(block.length);
        }
        int count = Math.min(len, block.length - at);
        System.arraycopy(block, at, b, off, count);
        at += count;
        return count;
      }
    };
    if (skip) {
      VaultFile.digest(plain, stop);
      result.skipped++;
      return;
    }
    File target = new File(vault, UUID.randomUUID() + ".cpv"), tmp = File.createTempFile("import", ".tmp", vault);
    try {
      byte[] sum = VaultFile.write(tmp, target.getName(), title, master, plain, stop);
      VaultFile.verify(tmp, target.getName(), master, sum, stop);
      if (!tmp.renameTo(target)) throw new IOException("Cannot store a song");
      known.add(same(title, length));
      result.added++;
    } finally {
      tmp.delete();
    }
  }
}
