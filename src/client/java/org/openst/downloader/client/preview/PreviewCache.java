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
  }

  private record Value<T>(T resource, long weight) {}

  private static final System.Logger LOGGER = System.getLogger(PreviewCache.class.getName());

  private final int limit;
  private final long weightLimit;
  private final Consumer<T> release;
  private final LinkedHashMap<String, Value<T>> values = new LinkedHashMap<>(16, .75f, true);
  private final Map<String, Pending> pending = new HashMap<>();
  private final Set<String> failed = new HashSet<>();
  private long weight;
  private long revision;

  PreviewCache(int limit, long weightLimit, Consumer<T> release) {
    this.limit = limit;
    this.weightLimit = weightLimit;
    this.release = release;
  }

  synchronized Pending begin(String url, Runnable callback, boolean retry) {
    Pending current = pending.get(url);
    if (current != null) {
      if (callback != null) current.callbacks.add(callback);
      return null;
    }
    if (!retry && (values.containsKey(url) || failed.contains(url))) {
      if (callback != null) notifyCallback(callback);
      return null;
    }
    failed.remove(url);
    Pending next = new Pending();
    if (callback != null) next.callbacks.add(callback);
    pending.put(url, next);
    return next;
  }

  synchronized boolean isCurrent(String url, Pending token) {
    return pending.get(url) == token;
  }

  synchronized void succeed(String url, Pending token, T resource, long size) {
    if (!isCurrent(url, token)) {
      release.accept(resource);
      return;
    }
    Value<T> old = values.put(url, new Value<>(resource, size));
    weight += size;
    if (old != null) dispose(old);
    while (values.size() > limit || weight > weightLimit) {
      var iterator = values.entrySet().iterator();
      Value<T> removed = iterator.next().getValue();
      iterator.remove();
      dispose(removed);
    }
    finish(url, token, false);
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

  synchronized long revision() {
    return revision;
  }

  synchronized void clear() {
    pending.clear();
    failed.clear();
    for (Value<T> value : values.values()) dispose(value);
    values.clear();
    revision++;
  }

  private static void notifyCallback(Runnable callback) {
    try {
      callback.run();
    } catch (RuntimeException e) {
      LOGGER.log(System.Logger.Level.WARNING, "Preview callback failed", e);
    }
  }

  private void dispose(Value<T> value) {
    weight -= value.weight();
    release.accept(value.resource());
  }
}
