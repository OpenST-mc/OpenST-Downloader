package org.openst.downloader.client.download.litematic;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipFile;

final class PrecompTool {
  static final String RELEASE_URL =
    "https://github.com/schnaader/precomp-cpp/releases/download/v0.4.7/precomp.zip";
  static final String ARCHIVE_HASH =
    "fcd308310135cdc1ae25b45288bcc5201f9cabf5a9e707cfb33b0f99c548de0b";
  private static final Semaphore INSTALLER = new Semaphore(1, true);
  private final HttpClient client;
  private final Path cache;

  PrecompTool(HttpClient client, Path cache) {
    this.client = java.util.Objects.requireNonNull(client);
    this.cache = cache.toAbsolutePath().normalize();
  }

  record Platform(String name, String member, String hash, boolean linux) {}

  static Platform platform(String os, String architecture) throws IOException {
    String arch = architecture.toLowerCase(Locale.ROOT);
    if (arch.equals("amd64") || arch.equals("x86_64")) {
      String system = os.toLowerCase(Locale.ROOT);
      if (system.startsWith("windows")) {
        return new Platform("precomp.exe", "windows/precomp.exe",
          "aabca1ee4eebc1e6ddcee5cb0b654c1c82c26daa1dbcb63f6e5279852826515d", false);
      }
      if (system.equals("linux")) {
        return new Platform("precomp", "linux/precomp",
          "6a5289ba81ea658e8e7984bf32791635f53b8e7cee4aafc26b853c7cd5b018f8", true);
      }
    }
    throw new IOException("Local restoration supports only Windows/Linux x64 (Precomp 0.4.7)");
  }

  Path install(BooleanSupplier cancelled) throws IOException, InterruptedException {
    return install(cancelled, false);
  }

  Path prepare(BooleanSupplier cancelled) throws IOException, InterruptedException {
    return install(cancelled, true);
  }

  private Path install(BooleanSupplier cancelled, boolean requireArchive)
      throws IOException, InterruptedException {
    Platform platform = platform(System.getProperty("os.name"), System.getProperty("os.arch"));
    while (!INSTALLER.tryAcquire(100, TimeUnit.MILLISECONDS)) {
      LitematicStorage.checkCancelled(cancelled);
    }
    try {
      LitematicStorage.checkCancelled(cancelled);
      Path directory = cache.resolve("precomp-0.4.7");
      Path executable = directory.resolve(platform.name());
      Path archive = directory.resolve("precomp.zip");
      if (Files.isRegularFile(executable) && matches(executable, platform.hash(), cancelled)
          && (!requireArchive || Files.isRegularFile(archive)
            && matches(archive, ARCHIVE_HASH, cancelled))) {
        makeExecutable(executable, platform);
        return executable;
      }
      Files.createDirectories(directory);
      Path downloaded = Files.createTempFile(directory, ".precomp-", ".zip");
      Path extracted = null;
      try {
        extracted = Files.createTempFile(directory, ".precomp-", ".tmp");
        if (!Files.isRegularFile(archive) || !matches(archive, ARCHIVE_HASH, cancelled)) {
          download(downloaded, cancelled);
          if (!matches(downloaded, ARCHIVE_HASH, cancelled)) {
            throw new IOException("Precomp release ZIP SHA-256 mismatch");
          }
          Files.move(downloaded, archive, StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING);
        }
        // 只打开固定条目，不使用 ZIP 内的路径创建任何文件。
        try (ZipFile zip = new ZipFile(archive.toFile())) {
          var member = zip.getEntry(platform.member());
          if (member == null || member.isDirectory()) {
            throw new IOException("Precomp release is missing pinned executable");
          }
          try (InputStream input = zip.getInputStream(member);
              var output = Files.newOutputStream(extracted)) {
            LitematicStorage.copy(input, output, LitematicStorage.MAX_FILE_BYTES, cancelled);
          }
        }
        if (!matches(extracted, platform.hash(), cancelled)) {
          throw new IOException("Precomp executable SHA-256 mismatch");
        }
        makeExecutable(extracted, platform);
        LitematicStorage.checkCancelled(cancelled);
        Files.move(extracted, executable, StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING);
        return executable;
      } finally {
        try {
          if (extracted != null) Files.deleteIfExists(extracted);
        } finally {
          Files.deleteIfExists(downloaded);
        }
      }
    } finally {
      INSTALLER.release();
    }
  }

  private static boolean matches(Path file, String hash, BooleanSupplier cancelled)
      throws IOException, InterruptedException {
    return HexFormat.of().formatHex(LitematicStorage.digest(file, cancelled)).equals(hash);
  }

  private static void makeExecutable(Path file, Platform platform) throws IOException {
    if (platform.linux()) {
      Files.setPosixFilePermissions(file, Set.of(PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
    }
  }

  private void download(Path destination, BooleanSupplier cancelled)
      throws IOException, InterruptedException {
    URI uri = URI.create(RELEASE_URL);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    for (int redirects = 0; redirects < 6; redirects++) {
      LitematicStorage.checkCancelled(cancelled);
      var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60)).GET().build();
      var body = new java.util.concurrent.atomic.AtomicReference<LimitedFileSubscriber>();
      var aborted = new java.util.concurrent.atomic.AtomicBoolean();
      var future = client.sendAsync(request, info -> {
        var subscriber = new LimitedFileSubscriber(destination);
        body.set(subscriber);
        if (aborted.get()) subscriber.abort();
        return subscriber;
      });
      HttpResponse<Path> response;
      try {
        while (true) {
          LitematicStorage.checkCancelled(cancelled);
          if (System.nanoTime() >= deadline) throw new IOException("Precomp download timed out");
          try {
            response = future.get(100, TimeUnit.MILLISECONDS);
            break;
          } catch (TimeoutException pending) {
            // 有界等待使取消不依赖网络是否仍在返回数据。
          }
        }
      } catch (ExecutionException failed) {
        throw new IOException("Precomp download failed", failed.getCause());
      } finally {
        if (!future.isDone()) {
          aborted.set(true);
          future.cancel(true);
          LimitedFileSubscriber subscriber = body.get();
          if (subscriber != null) subscriber.abort();
        }
      }
      if (response.statusCode() == 200) return;
      if (response.statusCode() >= 300 && response.statusCode() <= 399) {
        URI next = uri.resolve(response.headers().firstValue("location")
          .orElseThrow(() -> new IOException("Precomp redirect has no Location")));
        if (!"https".equalsIgnoreCase(next.getScheme()) || next.getUserInfo() != null
            || !Set.of("github.com", "release-assets.githubusercontent.com",
              "objects.githubusercontent.com").contains(next.getHost())) {
          throw new IOException("Unexpected Precomp release redirect");
        }
        uri = next;
      } else {
        throw new IOException("Precomp download HTTP " + response.statusCode());
      }
    }
    throw new IOException("Too many Precomp release redirects");
  }

  // HTTP 正文直接流入临时文件；超限时取消订阅，不积累整个发布包。
  private static final class LimitedFileSubscriber implements HttpResponse.BodySubscriber<Path> {
    private final HttpResponse.BodySubscriber<Path> delegate;
    private Flow.Subscription subscription;
    private long size;
    private boolean failed;

    LimitedFileSubscriber(Path target) {
      delegate = HttpResponse.BodySubscribers.ofFile(target,
        java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);
    }

    @Override public CompletionStage<Path> getBody() { return delegate.getBody(); }
    @Override public synchronized void onSubscribe(Flow.Subscription value) {
      subscription = value;
      if (failed) value.cancel();
      else delegate.onSubscribe(value);
    }
    @Override public synchronized void onNext(List<ByteBuffer> buffers) {
      if (failed) return;
      for (ByteBuffer buffer : buffers) size += buffer.remaining();
      if (size > LitematicStorage.MAX_FILE_BYTES) {
        failed = true;
        subscription.cancel();
        delegate.onError(new IOException("Precomp download exceeds size limit"));
      } else {
        delegate.onNext(buffers);
      }
    }
    @Override public synchronized void onError(Throwable error) {
      if (!failed) {
        failed = true;
        delegate.onError(error);
      }
    }
    @Override public synchronized void onComplete() {
      if (!failed) {
        failed = true;
        delegate.onComplete();
      }
    }
    synchronized void abort() {
      if (!failed) {
        failed = true;
        if (subscription != null) subscription.cancel();
        delegate.onError(new IOException("Precomp download cancelled or timed out"));
      }
    }
  }

  private static final class NativeLog {
    final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    final CompletableFuture<Void> drained = new CompletableFuture<>();
    final Thread reader;

    NativeLog(InputStream stream) {
      reader = Thread.ofVirtual().name("openst-precomp-log").start(() -> {
        try (InputStream input = stream) {
          byte[] buffer = new byte[4096];
          int count;
          while ((count = input.read(buffer)) >= 0) {
            int keep = Math.min(count, 65536 - bytes.size());
            if (keep > 0) bytes.write(buffer, 0, keep);
          }
          drained.complete(null);
        } catch (IOException error) {
          drained.completeExceptionally(error);
        }
      });
    }
  }

  void restore(Path executable, Path workspace, Path output, long expectedLength,
      BooleanSupplier cancelled) throws IOException, InterruptedException {
    LitematicStorage.checkCancelled(cancelled);
    Process process = new ProcessBuilder(executable.toString(), "-r", "-orestored.litematic",
      "input.pcf").directory(workspace.toFile()).start();
    var stdout = new NativeLog(process.getInputStream());
    var stderr = new NativeLog(process.getErrorStream());
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    try {
      process.getOutputStream().close();
      while (true) {
        LitematicStorage.checkCancelled(cancelled);
        if (System.nanoTime() >= deadline) throw new IOException("Precomp restoration timed out");
        if (Files.exists(output) && Files.size(output) > expectedLength) {
          throw new IOException("Precomp output exceeds original length");
        }
        try (var files = Files.walk(workspace)) {
          long total = 0;
          for (Path file : files.filter(Files::isRegularFile).toList()) {
            total += Files.size(file);
            if (total > LitematicStorage.MAX_FILE_BYTES * 3) {
              throw new IOException("Precomp workspace exceeds size limit");
            }
          }
        }
        if (process.waitFor(25, TimeUnit.MILLISECONDS)) break;
      }
      // 退出后仍需处理可能留在管道中的诊断信息。
      try {
        CompletableFuture.allOf(stdout.drained, stderr.drained).get(5, TimeUnit.SECONDS);
      } catch (ExecutionException | TimeoutException error) {
        throw new IOException("Unable to read Precomp diagnostics", error);
      }
      LitematicStorage.checkCancelled(cancelled);
      String diagnostics = stdout.bytes.toString(StandardCharsets.UTF_8);
      if (process.exitValue() != 0 || !diagnostics.contains("Precomp v0.4.7")) {
        throw new IOException("Precomp 0.4.7 restoration failed: " + diagnostics
          + stderr.bytes.toString(StandardCharsets.UTF_8));
      }
      if (!Files.isRegularFile(output)) throw new IOException("Precomp produced no original file");
    } finally {
      if (process.isAlive()) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
      }
      // 先确认终止再删除工作目录，Windows 不能删除仍被子进程打开的文件。
      boolean interrupted = Thread.interrupted();
      while (true) {
        try {
          process.waitFor();
          process.getInputStream().close();
          process.getErrorStream().close();
          stdout.reader.join();
          stderr.reader.join();
          break;
        } catch (InterruptedException error) {
          interrupted = true;
          process.destroyForcibly();
        }
      }
      if (interrupted) Thread.currentThread().interrupt();
    }
  }
}
