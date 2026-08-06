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

public class DownloadManager {
  private final HttpClient httpClient;
  private final ExecutorService executor;
  private final Semaphore semaphore;
  private final Path schematicsDir;

  public DownloadManager(Path schematicsDir) {
    this.schematicsDir = schematicsDir;
    this.httpClient = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(DefaultConfig.REQUEST_TIMEOUT_SECONDS))
      .followRedirects(HttpClient.Redirect.NORMAL)
      .build();
    this.executor = Executors.newVirtualThreadPerTaskExecutor();
    this.semaphore = new Semaphore(DefaultConfig.MAX_CONCURRENT_DOWNLOADS);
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

    try {
      String url = UrlBuilder.buildDownloadUrl(task.getMachineId(), task.getFilename());
      task.setState(DownloadTask.State.DOWNLOADING);
      Files.createDirectories(schematicsDir);

      HttpRequest getRequest = HttpRequest.newBuilder()
        .uri(URI.create(url))
        .GET()
        .timeout(Duration.ofSeconds(DefaultConfig.REQUEST_TIMEOUT_SECONDS))
        .build();

      HttpResponse<InputStream> getResponse = httpClient.send(getRequest,
        HttpResponse.BodyHandlers.ofInputStream());

      if (getResponse.statusCode() != 200) {
        task.setState(DownloadTask.State.FAILED);
        task.setErrorMessage("HTTP " + getResponse.statusCode());
        return;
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
        task.setState(DownloadTask.State.FAILED);
        task.setErrorMessage("Size mismatch: expected " + contentLength
          + ", got " + downloaded);
        return;
      }

      Files.move(tmpPath, targetPath, StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING);
      task.setState(DownloadTask.State.DONE);
      task.setDownloadedBytes(downloaded);
      task.notifyProgress();
    } catch (Exception e) {
      task.setState(DownloadTask.State.FAILED);
      task.setErrorMessage(e.getMessage());
    } finally {
      cleanupTemp(tmpPath);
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
