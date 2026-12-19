package com.coolplayer.android;

import android.graphics.*;
import android.os.*;
import android.util.LruCache;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Keep bound views out of the decode queue and coalesce repeated albums. */
final class CoverLoader {
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final ThreadPoolExecutor pool =
      new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
  private int generation;
  private final Map<String, List<Consumer<Bitmap>>> waiting = new HashMap<>();
  private final LruCache<String, Bitmap> cache =
      new LruCache<String, Bitmap>(
          (int) Math.min(32 * 1024 * 1024L, Runtime.getRuntime().maxMemory() / 10)) {
        protected int sizeOf(String key, Bitmap value) {
          return value.getAllocationByteCount();
        }
      };

  void request(String path, int size, Consumer<Bitmap> callback) {
    if (pool.isShutdown()) return;
    String key = path + "@" + size;
    Bitmap hit = cache.get(key);
    if (hit != null) {
      callback.accept(hit);
      return;
    }
    List<Consumer<Bitmap>> jobs = waiting.get(key);
    if (jobs != null) {
      jobs.add(callback);
      return;
    }
    jobs = new ArrayList<>();
    jobs.add(callback);
    waiting.put(key, jobs);
    int requested = generation;
    pool.execute(
        () -> {
          Bitmap b = decode(path, size);
          handler.post(
              () -> {
                if (generation != requested) return;
                List<Consumer<Bitmap>> callbacks = waiting.remove(key);
                if (callbacks == null || b == null) return;
                cache.put(key, b);
                for (Consumer<Bitmap> consumer : callbacks) consumer.accept(b);
              });
        });
  }

  static Bitmap decode(String path, int size) {
    if (path == null || path.isEmpty()) return null;
    BitmapFactory.Options opt = new BitmapFactory.Options();
    opt.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(path, opt);
    opt.inSampleSize = 1;
    while (Math.max(opt.outWidth, opt.outHeight) / opt.inSampleSize > size) opt.inSampleSize *= 2;
    opt.inJustDecodeBounds = false;
    return BitmapFactory.decodeFile(path, opt);
  }

  void clearRequests() {
    generation++;
    waiting.clear();
    pool.getQueue().clear();
  }

  void stop() {
    pool.shutdownNow();
    waiting.clear();
    cache.evictAll();
  }
}
