package org.openst.downloader.client;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

import org.openst.downloader.config.DefaultConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class DownloadManager {
  private static final Logger LOGGER = LoggerFactory.getLogger(DownloadManager.class);
  private final HttpClient httpClient;
  private final ExecutorService executor;
  private final Semaphore semaphore;
  private final Path schematicsDir;

  public DownloadManager(Path schematicsDir) {
    this.schematicsDir = schematicsDir;
    this.httpClient = DefaultConfig.httpClientBuilder(DefaultConfig.requestTimeout()).build();
    this.executor = Executors.newVirtualThreadPerTaskExecutor();
    this.semaphore = new Semaphore(DefaultConfig.maxConcurrentDownloads());
  }

  public Path getSchematicsDir() {
    return schematicsDir;
  }

  public void startDownload(DownloadTask task, Runnable onComplete) {
    executor.submit(() -> {
      try {
        semaphore.acquire();
      } catch (InterruptedException e) {
        task.setState(DownloadTask.State.FAILED);
        task.setErrorMessage("Download interrupted");
        onComplete.run();
        return;
      }
      try {
        doDownload(task);
      } finally {
        semaphore.release();
        onComplete.run();
      }
    });
  }

  private void doDownload(DownloadTask task) {
    Path targetPath = schematicsDir.resolve(task.getFilename());
    Path tmpPath = schematicsDir.resolve(task.getFilename() + ".tmp");

    int maxRetries = 3;
    Exception lastException = null;

    for (int attempt = 1; attempt <= maxRetries; attempt++) {
      try {
        if (attempt > 1) {
          Thread.sleep(1000);
        }
        attemptDownload(task, targetPath, tmpPath, attempt);
        return;
      } catch (Exception e) {
        lastException = e;
        LOGGER.warn("Download attempt {} failed for {}: {}", attempt,
          task.getFilename(), e.toString());
        cleanupTemp(tmpPath);
        if (task.isCancelled()) {
          task.setState(DownloadTask.State.CANCELLED);
          return;
        }
        if (attempt < maxRetries) {
          try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
        }
      }
    }

    task.setState(DownloadTask.State.FAILED);
    task.setErrorMessage(lastException != null
      ? (lastException instanceof java.net.ConnectException
        ? "Cannot reach CDN (try proxy or custom URL in settings)"
        : lastException.toString())
      : "Download failed after " + maxRetries + " attempts");
    cleanupTemp(tmpPath);
  }

  private void attemptDownload(DownloadTask task, Path targetPath, Path tmpPath,
      int attempt) throws Exception {
    if (attempt == 1) {
      task.setState(DownloadTask.State.DOWNLOADING);
    }
    Files.createDirectories(schematicsDir);

    String url = UrlBuilder.buildDownloadUrl(task.getPreviewPath(), task.getFilename());
    LOGGER.info("Downloading {} from {}", task.getFilename(), url);

    HttpRequest getRequest = HttpRequest.newBuilder()
      .uri(URI.create(url))
      .GET()
      .header("User-Agent", "Mozilla/5.0 OpenST-Downloader")
      .timeout(Duration.ofSeconds(DefaultConfig.requestTimeout()))
      .build();

    HttpResponse<InputStream> getResponse = httpClient.send(getRequest,
      HttpResponse.BodyHandlers.ofInputStream());

    if (getResponse.statusCode() != 200) {
      throw new IOException("HTTP " + getResponse.statusCode());
    }

    long contentLength = getResponse.headers().firstValueAsLong("Content-Length")
      .orElse(-1);
    task.setTotalBytes(contentLength);

    long downloaded = 0;
    byte[] buffer = new byte[8192];
    try (InputStream in = getResponse.body()) {
      try (var out = Files.newOutputStream(tmpPath)) {
        int read;
        while ((read = in.read(buffer)) != -1) {
          if (task.isCancelled()) {
            task.setState(DownloadTask.State.CANCELLED);
            return;
          }
          out.write(buffer, 0, read);
          downloaded += read;
          task.setDownloadedBytes(downloaded);
          task.notifyProgress();
        }
      }
    }

    if (contentLength > 0 && downloaded != contentLength) {
      throw new IOException("Size mismatch: expected " + contentLength
        + ", got " + downloaded);
    }

    validateArchive(tmpPath);

    Files.move(tmpPath, targetPath, StandardCopyOption.ATOMIC_MOVE,
      StandardCopyOption.REPLACE_EXISTING);
    LOGGER.info("Downloaded {} → {}", task.getFilename(), targetPath.toAbsolutePath());
    task.setState(DownloadTask.State.DONE);
    task.setDownloadedBytes(downloaded);
    task.notifyProgress();
  }

  private void validateArchive(Path path) throws Exception {
    if (Files.size(path) == 0) {
      throw new IOException("Downloaded file is empty");
    }
  }

  private void cleanupTemp(Path tmpPath) {
    try {
      Files.deleteIfExists(tmpPath);
    } catch (IOException ignored) {
    }
  }

  public void shutdown() {
    executor.shutdownNow();
  }
}
