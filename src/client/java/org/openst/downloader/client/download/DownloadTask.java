package org.openst.downloader.client.download;

import java.nio.file.Path;
import java.util.function.Consumer;

import org.openst.downloader.archive.MachineEntry;
import org.openst.downloader.client.network.UrlBuilder;
import org.openst.downloader.config.DefaultConfig;

public class DownloadTask {
  public enum State { QUEUED, DOWNLOADING, VERIFYING, DONE, CANCELLED, FAILED }

  private final String machineId;
  private final String filename;
  private final String downloadUrl;
  private final String expectedSha256;
  private volatile State state;
  private volatile long totalBytes;
  private volatile long downloadedBytes;
  private volatile Consumer<DownloadTask> onProgress;
  private volatile boolean cancelled;
  private volatile String errorMessage;
  private volatile Path savedPath;
  private Thread downloadThread;
  private Runnable cancelQueued;

  public DownloadTask(MachineEntry entry) {
    this(entry, DefaultConfig.getDownloadBaseUrl());
  }

  DownloadTask(MachineEntry entry, String base) {
    this.machineId = entry.getId();
    this.filename = entry.getFilename();
    this.downloadUrl = UrlBuilder.buildDownloadUrl(entry, base);
    this.expectedSha256 = entry.getSha256();
    this.state = State.QUEUED;
  }

  public String getMachineId() {
    return machineId;
  }

  public String getFilename() {
    return filename;
  }

  public String getDownloadUrl() {
    return downloadUrl;
  }

  public String getExpectedSha256() {
    return expectedSha256;
  }

  public State getState() {
    return state;
  }

  void setState(State state) {
    this.state = state;
  }

  public Path getSavedPath() {
    return savedPath;
  }

  void complete(Path savedPath) {
    this.savedPath = savedPath;
    state = State.DONE;
  }

  public long getTotalBytes() {
    return totalBytes;
  }

  void setTotalBytes(long totalBytes) {
    this.totalBytes = totalBytes;
  }

  public long getDownloadedBytes() {
    return downloadedBytes;
  }

  void setDownloadedBytes(long downloadedBytes) {
    this.downloadedBytes = downloadedBytes;
  }

  public int getProgressPercent() {
    if (totalBytes <= 0) {
      return 0;
    }
    return (int) (downloadedBytes * 100 / totalBytes);
  }

  void setOnProgress(Consumer<DownloadTask> onProgress) {
    this.onProgress = onProgress;
  }

  void notifyProgress() {
    if (onProgress != null) {
      onProgress.accept(this);
    }
  }

  public boolean isCancelled() {
    return cancelled;
  }

  synchronized void bindWorker(Thread worker) {
    // why: 与取消共用锁，避免旧任务取消时中断已被复用给下一个任务的池线程。
    downloadThread = worker;
    if (worker != null && cancelled) worker.interrupt();
  }

  void bindCancellation(Runnable action) {
    boolean invoke;
    synchronized (this) {
      cancelQueued = action;
      invoke = cancelled && action != null;
    }
    if (invoke) action.run();
  }

  public void cancel() {
    Runnable action;
    synchronized (this) {
      if (state == State.DONE || state == State.FAILED || state == State.CANCELLED) return;
      cancelled = true;
      if (state == State.QUEUED) state = State.CANCELLED;
      if (downloadThread != null) downloadThread.interrupt();
      action = cancelQueued;
    }
    if (action != null) action.run();
  }

  public String getErrorMessage() {
    return errorMessage;
  }

  void setErrorMessage(String errorMessage) {
    this.errorMessage = errorMessage;
  }
}
