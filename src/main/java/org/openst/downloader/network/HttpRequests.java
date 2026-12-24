package org.openst.downloader.network;

import java.io.IOException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.openst.downloader.util.Threads;

public final class HttpRequests {
  private static final ScheduledThreadPoolExecutor CANCELLATIONS = cancellationExecutor();

  private HttpRequests() {
  }

  @FunctionalInterface
  public interface ResponseReader<T> {
    // why: Reader 与调用线程共同持有 Response，禁止把正文流或延后写文件的任务带出调用。
    T read(Response response) throws IOException, InterruptedException;
  }

  public static <T> T execute(OkHttpClient client, Request request, int timeoutSeconds,
      BooleanSupplier cancelled, ResponseReader<T> reader)
      throws IOException, InterruptedException {
    Thread owner = Thread.currentThread();
    if (owner.isInterrupted() || cancelled.getAsBoolean()) {
      throw new InterruptedException("HTTP request cancelled");
    }
    Call call = client.newCall(request);
    long timeout = TimeUnit.SECONDS.toNanos(timeoutSeconds);
    long configured = TimeUnit.MILLISECONDS.toNanos(client.callTimeoutMillis());
    if (configured > 0) {
      timeout = Math.min(timeout, configured);
    }
    // why: 保留调用方更短的剩余预算，不为每跳重定向重新开始整体倒计时。
    call.timeout().timeout(timeout, TimeUnit.NANOSECONDS);
    AtomicBoolean aborted = new AtomicBoolean();
    AtomicBoolean interrupted = new AtomicBoolean();
    AtomicReference<Throwable> watcherFailure = new AtomicReference<>();
    ScheduledFuture<?> watch = CANCELLATIONS.scheduleAtFixedRate(() -> {
      try {
        if (owner.isInterrupted()) {
          interrupted.set(true);
          aborted.set(true);
          call.cancel();
        } else if (cancelled.getAsBoolean()) {
          aborted.set(true);
          call.cancel();
        }
      } catch (RuntimeException | Error failure) {
        // why: 定时器异常不能悄悄终止取消监控，必须先关网络再回传原始错误。
        watcherFailure.compareAndSet(null, failure);
        call.cancel();
      }
    }, 0, 50, TimeUnit.MILLISECONDS);
    try {
      T value;
      try (Response response = call.execute()) {
        // why: 正文始终在 owner 线程完成，返回后绝无后台 Reader 继续写目标文件。
        value = reader.read(response);
      }
      throwWatcherFailure(watcherFailure.get());
      checkCancellation(owner, cancelled, aborted, interrupted, null);
      return value;
    } catch (IOException failure) {
      throwWatcherFailure(watcherFailure.get());
      checkCancellation(owner, cancelled, aborted, interrupted, failure);
      throw failure;
    } catch (InterruptedException failure) {
      interrupted.set(true);
      call.cancel();
      throw failure;
    } finally {
      watch.cancel(false);
      if (interrupted.get()) {
        // why: 必须等正文和输出资源已关闭才恢复中断，避免关闭流程再次被中断。
        owner.interrupt();
      }
    }
  }

  private static void checkCancellation(Thread owner, BooleanSupplier cancelled,
      AtomicBoolean aborted, AtomicBoolean interrupted, IOException cause)
      throws InterruptedException {
    if (owner.isInterrupted()) {
      interrupted.set(true);
    }
    if (interrupted.get() || aborted.get() || cancelled.getAsBoolean()) {
      InterruptedException failure = new InterruptedException("HTTP request cancelled");
      if (cause != null) {
        failure.initCause(cause);
      }
      throw failure;
    }
  }

  private static void throwWatcherFailure(Throwable failure) {
    if (failure instanceof RuntimeException runtime) {
      throw runtime;
    }
    if (failure instanceof Error error) {
      throw error;
    }
  }

  private static ScheduledThreadPoolExecutor cancellationExecutor() {
    ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1,
      Threads.daemonFactory("openst-http-cancel-"));
    // why: 完成请求立刻移出定时队列，不能随请求数量保留闭包、Call 和 Reader 上下文。
    executor.setRemoveOnCancelPolicy(true);
    return executor;
  }
}
