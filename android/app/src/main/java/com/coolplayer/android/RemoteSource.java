package com.coolplayer.android;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.*;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import com.coolplayer.android.RemoteFiles.*;
import java.io.*;

/** Feeds the player from a saved server. Every other address goes where it always went. */
@androidx.annotation.OptIn(markerClass = UnstableApi.class)
final class RemoteSource extends BaseDataSource {
  /** Player error codes from here on carry a {@link Problem}. */
  static final int CODE = 1_000_000;

  static DefaultMediaSourceFactory media(Context c) {
    Context app = c.getApplicationContext();
    return new DefaultMediaSourceFactory(app)
        .setDataSourceFactory(new DefaultDataSource.Factory(app, () -> new RemoteSource(app)))
        .setLoadErrorHandlingPolicy(new Patience());
  }

  /** A wrong password will not become right by asking again; a dropped connection may come back. */
  static final class Patience extends DefaultLoadErrorHandlingPolicy {
    @Override public long getRetryDelayMsFor(LoadErrorInfo info) {
      for (Throwable t = info.exception; t != null; t = t.getCause())
        if (t instanceof Failure)
          return ((Failure) t).problem.retry ? Math.min(3000, 700L * info.errorCount) : C.TIME_UNSET;
      return super.getRetryDelayMsFor(info);
    }
  }

  private final Context context;
  private DataSource other;
  private Body body;
  private Uri uri;
  private long left;
  private boolean started;

  RemoteSource(Context c) {
    super(true);
    context = c;
  }

  private static DataSourceException problem(IOException e) {
    Failure f = RemoteFiles.failure(e);
    return new DataSourceException(f.problem.words, f, CODE + f.problem.ordinal());
  }

  @Override public long open(DataSpec spec) throws IOException {
    uri = spec.uri;
    if (!RemoteTracks.SCHEME.equals(uri.getScheme())) {
      other = new DefaultHttpDataSource.Factory().createDataSource();
      return other.open(spec);
    }
    transferInitializing(spec);
    try {
      body = RemoteTracks.open(context, uri, spec.position);
    } catch (EOFException past) {
      throw new DataSourceException(androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
    } catch (IOException e) {
      throw problem(e);
    }
    left = spec.length != C.LENGTH_UNSET ? spec.length
        : body.total < 0 ? C.LENGTH_UNSET : body.total - spec.position;
    started = true;
    transferStarted(spec);
    return left;
  }

  @Override public int read(byte[] target, int offset, int size) throws IOException {
    if (other != null) return other.read(target, offset, size);
    if (size == 0) return 0;
    if (left == 0) return C.RESULT_END_OF_INPUT;
    int n;
    try {
      n = body.in.read(target, offset, left < 0 ? size : (int) Math.min(size, left));
      if (n < 0 && left > 0) throw new Failure(Problem.DROPPED);
    } catch (IOException e) {
      throw problem(e);
    }
    if (n < 0) return C.RESULT_END_OF_INPUT;
    if (left > 0) left -= n;
    bytesTransferred(n);
    return n;
  }

  @Override public Uri getUri() { return uri; }

  @Override public void close() throws IOException {
    DataSource web = other;
    Body old = body;
    other = null;
    body = null;
    try {
      if (web != null) web.close();
      if (old != null) old.close();
    } catch (IOException ignored) {
      // The connection may already be gone.
    } finally {
      if (started) {
        started = false;
        transferEnded();
      }
    }
  }

  /** The same songs for the parts of the app that read a file piece by piece. */
  static final class Pieces extends android.media.MediaDataSource {
    private final Context context;
    private final Uri uri;
    private Body body;
    private long at, size = -2;

    Pieces(Context c, Uri uri) {
      context = c;
      this.uri = uri;
    }

    private void seek(long position) throws IOException {
      if (body != null && position >= at && position - at < 262144)
        for (byte[] skip = new byte[16384]; at < position; ) {
          int n = body.in.read(skip, 0, (int) Math.min(skip.length, position - at));
          if (n < 0) break;
          at += n;
        }
      if (body != null && at == position) return;
      close();
      body = RemoteTracks.open(context, uri, position);
      at = position;
      size = body.total;
    }

    @Override public synchronized int readAt(long position, byte[] buffer, int offset, int length) throws IOException {
      if (length == 0) return 0;
      if (size >= 0 && position >= size) return -1;
      seek(position);
      int n = body.in.read(buffer, offset, length);
      if (n > 0) at += n;
      return n;
    }

    @Override public synchronized long getSize() throws IOException {
      if (size == -2) seek(0);
      return size;
    }

    @Override public synchronized void close() throws IOException {
      Body old = body;
      body = null;
      if (old != null) old.close();
    }
  }
}
