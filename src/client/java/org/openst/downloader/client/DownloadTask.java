package org.openst.downloader.client;

import java.util.function.Consumer;

import org.openst.downloader.data.MachineEntry;

public class DownloadTask {
  public enum State { QUEUED, DOWNLOADING, VERIFYING, DONE, CANCELLED, FAILED }

  private final String machineId;
  private final String filename;
  private final String previewPath;
  private volatile State state;
  private volatile long totalBytes;
  private volatile long downloadedBytes;
  private volatile Consumer<DownloadTask> onProgress;
  private volatile boolean cancelled;
  private volatile String errorMessage;

  public DownloadTask(MachineEntry entry) {
    this.machineId = entry.getId();
    this.filename = entry.getFilename();
    this.previewPath = entry.getPreview();
    this.state = State.QUEUED;
  }

  public String getMachineId() {
    return machineId;
  }

  public String getFilename() {
    return filename;
  }

  public String getPreviewPath() {
    return previewPath;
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

  public void cancel() {
    cancelled = true;
    if (state == State.QUEUED) {
      state = State.CANCELLED;
    }
  }

  public String getErrorMessage() {
    return errorMessage;
  }

  void setErrorMessage(String errorMessage) {
    this.errorMessage = errorMessage;
  }
}
