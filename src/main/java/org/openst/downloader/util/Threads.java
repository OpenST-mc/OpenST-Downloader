package org.openst.downloader.util;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public final class Threads {
  private Threads() {}

  public static ThreadFactory daemonFactory(String prefix) {
    AtomicLong sequence = new AtomicLong();
    return task -> daemon(prefix + sequence.getAndIncrement(), task);
  }

  public static Thread start(String name, Runnable task) {
    Thread thread = daemon(name, task);
    thread.start();
    return thread;
  }

  private static Thread daemon(String name, Runnable task) {
    Thread thread = new Thread(task, name);
    thread.setDaemon(true);
    return thread;
  }

  public static void close(ExecutorService executor) {
    executor.shutdown();
    boolean interrupted = false;
    try {
      while (!executor.isTerminated()) {
        try {
          executor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
        } catch (InterruptedException error) {
          // why: 中断需要取消任务，但返回前仍须等文件与子进程完成清理。
          if (!interrupted) {
            interrupted = true;
            executor.shutdownNow();
          }
        }
      }
    } finally {
      if (interrupted) Thread.currentThread().interrupt();
    }
  }
}
