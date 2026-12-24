package org.openst.downloader.client.preview;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

final class PreviewCache<T> {
  static final class Pending {
    private final List<Runnable> callbacks = new ArrayList<>();
    private final boolean retry;

    private Pending(boolean retry) {
      this.retry = retry;
    }
  }

  private record Value<T>(T resource, long weight) {}

  private static final System.Logger LOGGER = System.getLogger(PreviewCache.class.getName());

  private final int limit;
  private final long weightLimit;
  private final Consumer<T> release;
  private final LinkedHashMap<String, Value<T>> values = new LinkedHashMap<>(16, .75f, true);
  private final Map<String, Pending> pending = new HashMap<>();
  private final Set<String> failed = new HashSet<>();
  private final Map<String, Long> deferred = new HashMap<>();
  private Set<String> visible;
  private boolean stopped;
  private long weight;
  private long revision;

  PreviewCache(int limit, long weightLimit, Consumer<T> release) {
    this.limit = limit;
    this.weightLimit = weightLimit;
    this.release = release;
  }

  synchronized void setVisibleUrls(Set<String> urls) {
    if (stopped || urls.equals(visible)) return;
    visible = Set.copyOf(urls);
    deferred.clear();
    revision++;
  }

  synchronized Pending begin(String url, Runnable callback, boolean retry) {
    if (stopped || (visible != null && !visible.contains(url))) return null;
    Pending current = pending.get(url);
    if (current != null) {
      if (callback != null) current.callbacks.add(callback);
      return null;
    }
    if (!retry && (values.containsKey(url) || failed.contains(url) || deferred.containsKey(url))) {
      if (callback != null) notifyCallback(callback);
      return null;
    }
    failed.remove(url);
    deferred.remove(url);
    Pending next = new Pending(retry);
    if (callback != null) next.callbacks.add(callback);
    pending.put(url, next);
    return next;
  }

  synchronized boolean isCurrent(String url, Pending token) {
    return token != null && pending.get(url) == token;
  }

  synchronized void succeed(String url, Pending token, T resource, long size) {
    if (!isCurrent(url, token)) {
      release.accept(resource);
      return;
    }
    if (visible != null && !visible.contains(url)) {
      release.accept(resource);
      finish(url, token, false);
      return;
    }
    if (!canAdmit(url, size, token.retry)) {
      // 当前视口已满时拒绝新准入，而不是逐帧互相淘汰、重复下载。
      deferred.put(url, size);
      release.accept(resource);
      finish(url, token, false);
      return;
    }
    Value<T> old = values.remove(url);
    if (old != null) dispose(old);
    evictFor(url, size, false);
    if (token.retry) evictFor(url, size, true);
    values.put(url, new Value<>(resource, size));
    weight += size;
    deferred.remove(url);
    // 仅重新开放按已知尺寸确实能放下的项，避免空间释放后继续永久暂缓或再次抖动。
    deferred.entrySet().removeIf(entry -> canAdmit(entry.getKey(), entry.getValue(), false));
    finish(url, token, false);
  }

  private boolean canAdmit(String url, long size, boolean includeVisible) {
    Value<T> old = values.get(url);
    long neededWeight = weight + size - (old == null ? 0 : old.weight());
    int neededCount = values.size() + (old == null ? 1 : 0);
    for (var entry : values.entrySet()) {
      if (neededWeight <= weightLimit && neededCount <= limit) break;
      if (canEvict(entry.getKey(), url, includeVisible)) {
        neededWeight -= entry.getValue().weight();
        neededCount--;
      }
    }
    return neededWeight <= weightLimit && neededCount <= limit;
  }

  private void evictFor(String url, long size, boolean includeVisible) {
    var iterator = values.entrySet().iterator();
    while ((values.size() >= limit || weight + size > weightLimit) && iterator.hasNext()) {
      var entry = iterator.next();
      if (!canEvict(entry.getKey(), url, includeVisible)) continue;
      Value<T> removed = entry.getValue();
      if (visible != null && visible.contains(entry.getKey())) {
        deferred.put(entry.getKey(), removed.weight());
      }
      iterator.remove();
      dispose(removed);
    }
  }

  private boolean canEvict(String candidate, String incoming, boolean includeVisible) {
    return !candidate.equals(incoming)
      && (includeVisible || visible == null || !visible.contains(candidate));
  }

  synchronized void fail(String url, Pending token) {
    if (isCurrent(url, token)) finish(url, token, true);
  }

  private void finish(String url, Pending token, boolean failure) {
    pending.remove(url);
    if (failure) failed.add(url);
    else failed.remove(url);
    revision++;
    for (Runnable callback : token.callbacks) notifyCallback(callback);
  }

  synchronized T get(String url) {
    Value<T> value = values.get(url);
    return value == null ? null : value.resource();
  }

  synchronized boolean isLoading(String url) {
    return pending.containsKey(url);
  }

  synchronized boolean hasFailed(String url) {
    return failed.contains(url);
  }

  synchronized boolean hasDeferred(String url) {
    return deferred.containsKey(url);
  }

  synchronized long revision() {
    return revision;
  }

  synchronized void clear() {
    pending.clear();
    failed.clear();
    deferred.clear();
    for (Value<T> value : values.values()) dispose(value);
    values.clear();
    revision++;
  }

  synchronized void shutdown() {
    stopped = true;
    clear();
  }

  private static void notifyCallback(Runnable callback) {
    try {
      callback.run();
    } catch (Throwable e) {
      LOGGER.log(System.Logger.Level.WARNING, "Preview callback failed", e);
    }
  }

  private void dispose(Value<T> value) {
    weight -= value.weight();
    release.accept(value.resource());
  }
}
