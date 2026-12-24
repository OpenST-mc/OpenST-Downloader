package org.openst.downloader.client.download;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.openst.downloader.config.DefaultConfig;
import org.openst.downloader.client.download.litematic.LitematicStorage;
import org.openst.downloader.network.HttpRequests;
import org.openst.downloader.network.HttpsDowngradeException;
import org.openst.downloader.util.Sha256Util;
import org.openst.downloader.util.Threads;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class DownloadManager {
  private static final Logger LOGGER = LoggerFactory.getLogger(DownloadManager.class);
  private static final int MAX_ATTEMPTS = 3;
  private static final ReentrantLock PUBLICATION = new ReentrantLock();
  private static final ExecutorService CANCELLATIONS = Executors.newSingleThreadExecutor(
    Threads.daemonFactory("openst-download-cancel-"));
  private final OkHttpClient httpClient;
  private final ThreadPoolExecutor executor;
  private final Supplier<Path> schematicsDirectory;
  private final int requestTimeoutSeconds;
  private final LitematicStorage storage;

  public DownloadManager(Supplier<Path> schematicsDirectory) {
    this(schematicsDirectory,
      DefaultConfig.httpClientBuilder(DefaultConfig.requestTimeout()).build(),
      DefaultConfig.requestTimeout(),
      FabricLoader.getInstance().getConfigDir().resolve("openst_downloader/tools"),
      DefaultConfig.maxConcurrentDownloads());
  }

  DownloadManager(Path schematicsDir, OkHttpClient httpClient, int requestTimeoutSeconds) {
    this(schematicsDir, httpClient, requestTimeoutSeconds, schematicsDir.resolve(".tools"), 3);
  }

  DownloadManager(Path schematicsDir, OkHttpClient httpClient, int requestTimeoutSeconds,
      Path cacheDirectory, int concurrentDownloads) {
    this(() -> schematicsDir, httpClient, requestTimeoutSeconds, cacheDirectory,
      concurrentDownloads);
  }

  DownloadManager(Supplier<Path> schematicsDirectory, OkHttpClient httpClient,
      int requestTimeoutSeconds, Path cacheDirectory, int concurrentDownloads) {
    this.schematicsDirectory = schematicsDirectory;
    this.httpClient = httpClient;
    this.requestTimeoutSeconds = requestTimeoutSeconds;
    this.storage = new LitematicStorage(httpClient, cacheDirectory);
    // why: 排队只保存任务，平台线程数量由真正的并行下载上限决定。
    this.executor = new ThreadPoolExecutor(concurrentDownloads, concurrentDownloads,
      0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(),
      Threads.daemonFactory("openst-download-"));
  }

  public Path getSchematicsDir() {
    return schematicsDirectory.get();
  }

  public boolean isDirectoryWritable() {
    try {
      Path directory = getSchematicsDir();
      Files.createDirectories(directory);
      Path probe = Files.createTempFile(directory, ".openst-write-", ".tmp");
      try {
        Files.writeString(probe, "test");
      } finally {
        Files.deleteIfExists(probe);
      }
      return true;
    } catch (IOException error) {
      return false;
    }
  }

  public void startDownload(DownloadTask task, Runnable onComplete) {
    DownloadJob job = new DownloadJob(task, onComplete);
    task.bindCancellation(job::cancelQueued);
    try {
      executor.execute(job);
      // why: 取消可能发生在提交之前，入队后再检查才能移除这个竞态留下的任务。
      job.cancelQueued();
    } catch (RejectedExecutionException error) {
      job.reject();
    }
  }

  private final class DownloadJob implements Runnable {
    private final DownloadTask task;
    private final Runnable onComplete;
    private final AtomicBoolean claimed = new AtomicBoolean();

    DownloadJob(DownloadTask task, Runnable onComplete) {
      this.task = task;
      this.onComplete = onComplete;
    }

    @Override public void run() {
      if (!claimed.compareAndSet(false, true)) return;
      task.bindCancellation(null);
      try {
        task.bindWorker(Thread.currentThread());
        checkCancelled(task);
        doDownload(task);
      } catch (InterruptedException error) {
        markCancelled(task);
        Thread.currentThread().interrupt();
      } catch (Exception error) {
        synchronized (task) {
          if (task.getState() == DownloadTask.State.DONE) {
            LOGGER.warn("Download completion notification failed for {}: {}",
              task.getFilename(), error.toString());
          } else if (task.isCancelled() || Thread.currentThread().isInterrupted()
              || interruptedCause(error)) {
            markCancelled(task);
            Thread.currentThread().interrupt();
          } else {
            task.setErrorMessage(error.getMessage() == null
              ? error.toString() : error.getMessage());
            task.setState(DownloadTask.State.FAILED);
            LOGGER.warn("Download failed for {}: {}", task.getFilename(), error.toString());
          }
        }
      } finally {
        task.bindWorker(null);
        onComplete.run();
      }
    }

    void cancelQueued() {
      if (task.isCancelled() && executor.remove(this)) cancelBeforeStart();
    }

    void cancelBeforeStart() {
      if (!claimed.compareAndSet(false, true)) return;
      task.bindCancellation(null);
      markCancelled(task);
      // why: 在途下载可以占满工作池，取消完成回调必须走独立且有界的线程通道。
      CANCELLATIONS.execute(() -> {
        Thread.currentThread().interrupt();
        try {
          onComplete.run();
        } finally {
          Thread.interrupted();
        }
      });
    }

    void reject() {
      if (!claimed.compareAndSet(false, true)) return;
      task.bindCancellation(null);
      markCancelled(task);
      onComplete.run();
    }
  }

  private void doDownload(DownloadTask task) throws IOException, InterruptedException {
    checkCancelled(task);
    // why: 新任务读取已保存的目录，在途任务的临时文件与发布目标保持同一快照。
    Path schematicsDir = getSchematicsDir();
    Files.createDirectories(schematicsDir);
    Path targetPath = schematicsDir.resolve(task.getFilename());
    for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
      checkCancelled(task);
      Path downloadedPath = Files.createTempFile(schematicsDir, ".openst-download-", ".tmp");
      Path restoredPath = null;
      try {
        synchronized (task) {
          checkCancelled(task);
          task.setState(DownloadTask.State.DOWNLOADING);
          task.setDownloadedBytes(0);
          task.setTotalBytes(-1);
        }
        task.notifyProgress();
        checkCancelled(task);
        downloadBytes(task, downloadedPath);
        checkCancelled(task);
        synchronized (task) {
          checkCancelled(task);
          task.setState(DownloadTask.State.VERIFYING);
        }
        task.notifyProgress();
        checkCancelled(task);
        Path verifiedPath = downloadedPath;
        boolean restored = false;
        if (isLitematic(task.getFilename())) {
          restoredPath = Files.createTempFile(schematicsDir, ".openst-restored-", ".tmp");
          // 路径唯一，但非存储格式时恢复器不应留下目标文件。
          Files.delete(restoredPath);
          restored = storage.restoreIfStored(downloadedPath, restoredPath,
            task.getExpectedSha256(),
            () -> task.isCancelled() || Thread.currentThread().isInterrupted());
          if (restored) verifiedPath = restoredPath;
        }
        checkCancelled(task);
        // 还原器已校验原始长度、摘要与 NBT，避免重复读取还原后的原件。
        if (!restored) {
          validateArchive(verifiedPath, task.getFilename(), task.getExpectedSha256());
        }
        // Windows 不能可靠地同时替换同一目标；只串行发布，下载和校验仍然并行。
        PUBLICATION.lockInterruptibly();
        try {
          // 与 cancel 共用锁：取消成功就不发布，发布成功就保持 DONE。
          synchronized (task) {
            checkCancelled(task);
            Files.move(verifiedPath, targetPath, StandardCopyOption.ATOMIC_MOVE,
              StandardCopyOption.REPLACE_EXISTING);
            task.complete(targetPath.toAbsolutePath());
          }
        } finally {
          PUBLICATION.unlock();
        }
        LOGGER.info("Downloaded {} → {}", task.getFilename(), targetPath.toAbsolutePath());
        task.notifyProgress();
        return;
      } catch (TransientDownloadException error) {
        checkCancelled(task);
        if (attempt == MAX_ATTEMPTS) {
          throw error;
        }
        LOGGER.warn("Download attempt {} failed for {}: {}", attempt,
          task.getFilename(), error.getMessage());
      } finally {
        cleanupTemp(downloadedPath);
        cleanupTemp(restoredPath);
      }
    }
  }

  private void downloadBytes(DownloadTask task, Path downloadedPath)
      throws IOException, InterruptedException {
    checkCancelled(task);
    Request request = new Request.Builder().url(task.getDownloadUrl()).get()
      .header("User-Agent", "OpenST-Downloader").build();
    try {
      // 总截止时间覆盖响应头及完整正文；阻塞读取由 helper 取消实际 Call。
      HttpRequests.execute(httpClient, request, requestTimeoutSeconds, task::isCancelled, response -> {
        try {
          checkCancelled(task);
          int status = response.code();
          if (status != 200) {
            String message = status == 429
              ? "HTTP 429: archive source blocked or rate-limited the request; check source access"
              : "HTTP " + status + ": archive source rejected the request; check the archive URL";
            if (status >= 500 && status <= 599) {
              throw new TransientDownloadException(message, null);
            }
            throw new IOException(message);
          }
          long contentLength = response.body().contentLength();
          boolean limited = isLitematic(task.getFilename());
          checkSizeLimit(limited, contentLength);
          task.setTotalBytes(contentLength);
          long downloaded = 0;
          byte[] buffer = new byte[8192];
          InputStream in = response.body().byteStream();
          try (var out = Files.newOutputStream(downloadedPath)) {
            while (true) {
              checkCancelled(task);
              int read;
              try {
                read = in.read(buffer);
              } catch (IOException error) {
                checkCancelled(task);
                throw new TransientDownloadException("Archive transfer interrupted; check network"
                  + " or proxy settings", error);
              }
              if (read == -1) break;
              checkCancelled(task);
              downloaded += read;
              checkSizeLimit(limited, downloaded);
              out.write(buffer, 0, read);
              task.setDownloadedBytes(downloaded);
              task.notifyProgress();
            }
          }
          checkCancelled(task);
          if (contentLength >= 0 && downloaded != contentLength) {
            throw new TransientDownloadException("Incomplete archive transfer: expected "
              + contentLength + ", got " + downloaded, null);
          }
          return null;
        } catch (TransientDownloadException error) {
          throw error;
        } catch (IOException error) {
          // HTTP 拒绝、格式大小和本地写入失败不是网络故障，不能自动重试。
          throw new PermanentDownloadException(error);
        }
      });
    } catch (PermanentDownloadException | HttpsDowngradeException error) {
      // 降级拒绝来自网络拦截器，不能作为链路抖动重试或丢失明确的安全原因。
      throw error;
    } catch (IOException error) {
      checkCancelled(task);
      if (error instanceof TransientDownloadException) throw error;
      throw new TransientDownloadException("Cannot complete archive transfer; check the URL, network"
        + " or proxy settings", error);
    }
  }

  private static final class PermanentDownloadException extends IOException {
    PermanentDownloadException(IOException cause) {
      super(cause.getMessage(), cause);
    }
  }

  private static void markCancelled(DownloadTask task) {
    synchronized (task) {
      if (task.getState() == DownloadTask.State.DONE
          || task.getState() == DownloadTask.State.FAILED) {
        return;
      }
      task.cancel();
      task.setState(DownloadTask.State.CANCELLED);
    }
  }

  private static void checkCancelled(DownloadTask task) throws InterruptedException {
    if (task.isCancelled() || Thread.currentThread().isInterrupted()) {
      throw new InterruptedException("Download cancelled");
    }
  }

  private static boolean interruptedCause(Throwable error) {
    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
      if (cause instanceof InterruptedException
          || cause instanceof java.nio.channels.ClosedByInterruptException) {
        return true;
      }
    }
    return false;
  }

  private static boolean isLitematic(String filename) {
    return filename.toLowerCase(Locale.ROOT).endsWith(".litematic");
  }

  private static void checkSizeLimit(boolean limited, long size) throws IOException {
    if (limited && size > LitematicStorage.MAX_FILE_BYTES) {
      throw new IOException("Litematic archive exceeds the 128 MiB limit");
    }
  }

  static void validateArchive(Path path, String filename, String expectedSha256) throws IOException {
    checkSizeLimit(isLitematic(filename), Files.size(path));
    byte[] header;
    try (InputStream in = Files.newInputStream(path)) {
      header = in.readNBytes(512);
    }
    if (header.length == 0) {
      throw new IOException("Downloaded file is empty");
    }
    String prefix = new String(header, StandardCharsets.ISO_8859_1);
    if (prefix.startsWith("OSTLTM01")) {
      throw new IOException("Downloaded OSTLTM01 storage blob instead of original bytes");
    }
    String text = prefix.stripLeading().toLowerCase(Locale.ROOT);
    if (text.startsWith("<!doctype html") || text.startsWith("<html")
        || text.startsWith("<head") || text.startsWith("<body")) {
      throw new IOException("Downloaded HTML instead of an archive");
    }
    String extension = filename.toLowerCase(Locale.ROOT);
    boolean zip = header.length >= 4 && header[0] == 'P' && header[1] == 'K'
      && ((header[2] == 3 && header[3] == 4) || (header[2] == 5 && header[3] == 6)
        || (header[2] == 7 && header[3] == 8));
    boolean gzip = header.length >= 3 && (header[0] & 0xff) == 0x1f
      && (header[1] & 0xff) == 0x8b && header[2] == 8;
    boolean rar = prefix.startsWith("Rar!\u001a\u0007\u0000")
      || prefix.startsWith("Rar!\u001a\u0007\u0001\u0000");
    // 上游有扩展名为 .litematic 的世界 ZIP，校验原始摘要后也允许保存。
    if ((extension.endsWith(".litematic") && !gzip && !zip)
        || (extension.endsWith(".zip") && !zip)
        || (extension.endsWith(".rar") && !rar)) {
      throw new IOException("Downloaded archive has an invalid format");
    }
    if (expectedSha256 == null || expectedSha256.isBlank()
        || !expectedSha256.equalsIgnoreCase(Sha256Util.computeFileHash(path))) {
      throw new IOException("Downloaded archive SHA-256 mismatch");
    }
  }

  private void cleanupTemp(Path path) {
    if (path == null) {
      return;
    }
    try {
      Files.deleteIfExists(path);
    } catch (IOException error) {
      LOGGER.warn("Cannot remove temporary download {}: {}", path, error.toString());
    }
  }

  private static final class TransientDownloadException extends IOException {
    TransientDownloadException(String message, IOException cause) {
      super(message, cause);
    }
  }

  public void shutdown() {
    for (Runnable queued : executor.shutdownNow()) {
      ((DownloadJob) queued).cancelBeforeStart();
    }
  }
}
