package org.openst.downloader.client.preview;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class PreviewWork<T> {
  private static final System.Logger LOGGER = System.getLogger(PreviewWork.class.getName());
  private final PreviewCache<?> cache;
  private final Consumer<T> discard;
  private final Consumer<Runnable> dispatch;
  private final Runnable cancelDownloads;
  private final Map<PreviewCache.Pending, T> ready = new HashMap<>();
  private final ExecutorService workers = Executors.newFixedThreadPool(2, task -> {
    Thread worker = new Thread(task, "openst-preview");
    worker.setDaemon(true);
    return worker;
  });
  private boolean stopped;

  PreviewWork(PreviewCache<?> cache, Consumer<T> discard, Consumer<Runnable> dispatch,
      Runnable cancelDownloads) {
    this.cache = cache;
    this.discard = discard;
    this.dispatch = dispatch;
    this.cancelDownloads = cancelDownloads;
  }

  void submit(String url, PreviewCache.Pending pending, Callable<T> load,
      Consumer<T> upload, Consumer<Throwable> onFailure) {
    synchronized (cache) {
      if (stopped || !cache.isCurrent(url, pending)) return;
      workers.execute(() -> decode(url, pending, load, upload, onFailure));
    }
  }

  private void decode(String url, PreviewCache.Pending pending, Callable<T> load,
      Consumer<T> upload, Consumer<Throwable> onFailure) {
    T resource = null;
    try {
      synchronized (cache) {
        if (stopped || !cache.isCurrent(url, pending)) return;
      }
      resource = load.call();
      synchronized (cache) {
        if (stopped || !cache.isCurrent(url, pending)) {
          T discarded = resource;
          resource = null;
          discard.accept(discarded);
          return;
        }
        ready.put(pending, resource);
        resource = null;
        dispatch.accept(() -> publish(url, pending, upload));
      }
    } catch (Throwable failure) {
      // 解码器的 Error 也必须结束加载；资源在本地变量与 READY 之间只有一个所有者。
      if (resource != null) discardOnFailure(resource, failure);
      synchronized (cache) {
        T queued = ready.remove(pending);
        if (queued != null) discardOnFailure(queued, failure);
        if (stopped || !cache.isCurrent(url, pending)) return;
        try {
          dispatch.accept(() -> fail(url, pending, failure, onFailure));
        } catch (Throwable dispatchFailure) {
          if (dispatchFailure != failure) failure.addSuppressed(dispatchFailure);
          fail(url, pending, failure, onFailure);
        }
      }
    }
  }

  private void discardOnFailure(T resource, Throwable failure) {
    try {
      discard.accept(resource);
    } catch (Throwable cleanupFailure) {
      if (cleanupFailure != failure) failure.addSuppressed(cleanupFailure);
    }
  }

  private void publish(String url, PreviewCache.Pending pending, Consumer<T> upload) {
    synchronized (cache) {
      T resource = ready.remove(pending);
      if (resource == null) return;
      if (stopped || !cache.isCurrent(url, pending)) discard.accept(resource);
      else upload.accept(resource);
    }
  }

  private void fail(String url, PreviewCache.Pending pending, Throwable failure,
      Consumer<Throwable> onFailure) {
    synchronized (cache) {
      if (stopped || !cache.isCurrent(url, pending)) return;
      cache.fail(url, pending);
      onFailure.accept(failure);
    }
  }

  void clear() {
    synchronized (cache) {
      cache.clear();
      ready.values().forEach(discard);
      ready.clear();
    }
  }

  void shutdown() {
    // 与缓存共用一把锁，避免回调重入加载器时产生相反的加锁顺序。
    synchronized (cache) {
      if (stopped) return;
      stopped = true;
      cache.shutdown();
      ready.values().forEach(discard);
      ready.clear();
    }
    try {
      cancelDownloads.run();
    } finally {
      workers.shutdownNow();
      // 工作线程只投递渲染任务、不等待渲染；退出等待不会反向依赖当前渲染线程。
      boolean interrupted = false;
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
      try {
        long remaining;
        while ((remaining = deadline - System.nanoTime()) > 0) {
          try {
            if (workers.awaitTermination(remaining, TimeUnit.NANOSECONDS)) return;
            break;
          } catch (InterruptedException e) {
            interrupted = true;
          }
        }
        LOGGER.log(System.Logger.Level.WARNING, "Preview workers did not stop within three seconds");
      } finally {
        if (interrupted) Thread.currentThread().interrupt();
      }
    }
  }
}
