package com.coolplayer.android;

import java.io.*;
import java.net.URI;
import java.util.*;
import jcifs.*;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.smb.*;

/** SMB 2.0.2 to 3.1.1 through jcifs-ng. SMB1 is never offered. */
final class RemoteSmb extends RemoteFiles {
  private final String user, password;
  private CIFSContext context;
  private boolean unsigned;

  RemoteSmb(String user, String password) {
    this.user = user;
    this.password = password;
  }

  static Properties settings(boolean signed) {
    Properties p = new Properties();
    p.setProperty("jcifs.smb.client.minVersion", "SMB202");
    p.setProperty("jcifs.smb.client.maxVersion", "SMB311");
    p.setProperty("jcifs.smb.client.signingPreferred", "true");
    p.setProperty("jcifs.smb.client.signingEnforced", "" + signed);
    p.setProperty("jcifs.smb.client.ipcSigningEnforced", "true");
    p.setProperty("jcifs.smb.client.dfs.disabled", "true");
    p.setProperty("jcifs.smb.client.disablePlainTextPasswords", "true");
    p.setProperty("jcifs.smb.client.allowGuestFallback", "false");
    p.setProperty("jcifs.smb.client.connTimeout", "8000");
    p.setProperty("jcifs.smb.client.responseTimeout", "10000");
    p.setProperty("jcifs.smb.client.soTimeout", "15000");
    // Names come from DNS or the address itself; NetBIOS broadcasts only add a long wait.
    p.setProperty("jcifs.resolveOrder", "DNS");
    return p;
  }

  private synchronized CIFSContext context() throws IOException {
    if (context == null) {
      SmbCrypto.install();
      int cut = user.indexOf('\\');
      context = new BaseContext(new PropertyConfiguration(settings(!unsigned)))
          .withCredentials(new NtlmPasswordAuthenticator(
              cut < 0 ? "" : user.substring(0, cut), user.substring(cut + 1), password));
    }
    return context;
  }

  /** jcifs reads paths literally, so the address is handed over without escapes. */
  static String location(URI u) {
    return "smb://" + u.getRawAuthority() + u.getPath();
  }

  private interface Work<T> { T run(CIFSContext c) throws IOException; }

  private <T> T attempt(Work<T> work) throws IOException {
    try {
      return work.run(context());
    } catch (IOException | RuntimeException e) {
      if (!unsigned && refused(e)) {
        // Signed connections are preferred. A few old boxes cannot sign at all.
        synchronized (this) {
          release();
          unsigned = true;
        }
        try {
          return work.run(context());
        } catch (IOException | RuntimeException again) {
          throw smb(again);
        }
      }
      throw smb(e);
    }
  }

  private static boolean refused(Throwable e) {
    for (Throwable t = e; t != null; t = t.getCause())
      if (String.valueOf(t.getMessage()).contains("not compatible with the server")) return true;
    return false;
  }

  @Override List<Entry> list(URI folder) throws IOException {
    return attempt(c -> {
      Map<URI, Entry> found = new LinkedHashMap<>();
      try (SmbFile dir = new SmbFile(location(folder), c);
          CloseableIterator<SmbResource> all = dir.children()) {
        while (all.hasNext() && found.size() < MOST)
          try (SmbResource item = all.next()) {
            String name = item.getName().replaceFirst("/$", "");
            boolean directory = item.isDirectory();
            if (name.startsWith(".") || name.endsWith("$") && folder.getPath().equals("/")
                || !directory && !song(name) && !words(name)) continue;
            URI uri = child(folder, segment(name), directory);
            if (uri != null) found.put(uri, new Entry(uri, title(uri), directory,
                directory ? -1 : item.length(), directory ? 0 : item.lastModified()));
          }
      }
      return sorted(found.values());
    });
  }

  @Override Body open(URI file, long from) throws IOException {
    return attempt(c -> {
      SmbFile f = new SmbFile(location(file), c);
      try {
        long total = f.length();
        if (from > total) throw new EOFException();
        // Other people on the server may keep using the file while it plays.
        SmbFileInputStream in = f.openInputStream(SmbConstants.DEFAULT_SHARING);
        in.skip(from);
        return new Body(new BufferedInputStream(new Guarded(in), 131072), total, f::close);
      } catch (IOException | RuntimeException e) {
        f.close();
        throw e;
      }
    });
  }

  /** Keeps the reason readable when the connection breaks in the middle of a song. */
  private static final class Guarded extends FilterInputStream {
    Guarded(InputStream in) { super(in); }

    @Override public int read(byte[] b, int off, int len) throws IOException {
      try {
        return in.read(b, off, len);
      } catch (IOException | RuntimeException e) {
        throw smb(e);
      }
    }
  }

  static Failure smb(Throwable error) {
    for (Throwable t = error; t != null; t = t.getCause()) {
      String note = String.valueOf(t.getMessage());
      if (note.contains("does not support SMB2") || note.contains("not compatible with the server"))
        return new Failure(Problem.OLD, error);
      if (note.contains("requires encryption")) return new Failure(Problem.SEALED, error);
    }
    for (Throwable t = error; t != null; t = t.getCause())
      if (t instanceof SmbException) {
        Problem p = status(((SmbException) t).getNtStatus());
        if (p != null) return new Failure(p, error);
        if (t instanceof SmbAuthException) return new Failure(Problem.LOGIN, error);
      }
    return failure(error);
  }

  static Problem status(int code) {
    switch (code) {
      case NtStatus.NT_STATUS_LOGON_FAILURE:
      case NtStatus.NT_STATUS_WRONG_PASSWORD:
      case NtStatus.NT_STATUS_NO_SUCH_USER:
      case NtStatus.NT_STATUS_ACCOUNT_DISABLED:
      case NtStatus.NT_STATUS_ACCOUNT_LOCKED_OUT:
      case NtStatus.NT_STATUS_ACCOUNT_RESTRICTION:
      case NtStatus.NT_STATUS_PASSWORD_EXPIRED:
      case NtStatus.NT_STATUS_PASSWORD_MUST_CHANGE:
        return Problem.LOGIN;
      case NtStatus.NT_STATUS_ACCESS_DENIED:
      case NtStatus.NT_STATUS_NETWORK_ACCESS_DENIED:
        return Problem.DENIED;
      case NtStatus.NT_STATUS_BAD_NETWORK_NAME:
        return Problem.SHARE;
      case NtStatus.NT_STATUS_NO_SUCH_FILE:
      case NtStatus.NT_STATUS_OBJECT_NAME_NOT_FOUND:
      case NtStatus.NT_STATUS_OBJECT_PATH_NOT_FOUND:
      case NtStatus.NT_STATUS_OBJECT_NAME_INVALID:
        return Problem.MISSING;
      case NtStatus.NT_STATUS_NETWORK_NAME_DELETED:
        return Problem.DROPPED;
      default:
        return null;
    }
  }

  private synchronized void release() {
    CIFSContext old = context;
    context = null;
    if (old != null)
      try {
        old.close();
      } catch (CIFSException ignored) {
        // The server closes what is left when the connection times out.
      }
  }

  @Override public void close() { release(); }
}
