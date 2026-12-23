package org.openst.downloader.client.download;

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
  private volatile Thread downloadThread;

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

  void bindWorker(Thread worker) {
    downloadThread = worker;
    if (worker != null && cancelled) worker.interrupt();
  }

  public synchronized void cancel() {
    if (state == State.DONE || state == State.FAILED || state == State.CANCELLED) return;
    cancelled = true;
    if (state == State.QUEUED) state = State.CANCELLED;
    Thread worker = downloadThread;
    if (worker != null) worker.interrupt();
  }

  public String getErrorMessage() {
    return errorMessage;
  }

  void setErrorMessage(String errorMessage) {
    this.errorMessage = errorMessage;
  }
}
