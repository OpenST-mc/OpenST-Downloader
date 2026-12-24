package org.openst.downloader.client.download.litematic;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipFile;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.openst.downloader.network.HttpRequests;
import org.openst.downloader.util.Threads;

final class PrecompTool {
  static final String RELEASE_URL =
    "https://github.com/schnaader/precomp-cpp/releases/download/v0.4.7/precomp.zip";
  static final String ARCHIVE_HASH =
    "fcd308310135cdc1ae25b45288bcc5201f9cabf5a9e707cfb33b0f99c548de0b";
  private static final Semaphore INSTALLER = new Semaphore(1, true);
  private final OkHttpClient client;
  private final Path cache;

  PrecompTool(OkHttpClient client, Path cache) {
    // 固定发布源的每一跳均自行校验，不能继承调用方的自动重定向策略。
    this.client = java.util.Objects.requireNonNull(client).newBuilder()
      .followRedirects(false).followSslRedirects(false).build();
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
      long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
      if (remaining <= 0) throw new IOException("Precomp download timed out");
      int seconds = (int) ((remaining + 999) / 1000);
      var request = new Request.Builder().url(uri.toString()).get().build();
      // 整体剩余预算只能缩短客户端截止时间，不能延长用户设置的较短超时。
      long configured = client.callTimeoutMillis();
      long callBudget = configured > 0 ? Math.min(configured, remaining) : remaining;
      var bounded = callBudget == configured ? client
        : client.newBuilder().callTimeout(callBudget, TimeUnit.MILLISECONDS).build();
      URI current = uri;
      URI next = HttpRequests.execute(bounded, request, seconds, cancelled, response -> {
        if (response.code() == 200) {
          long length = response.body().contentLength();
          if (length > LitematicStorage.MAX_FILE_BYTES) {
            throw new IOException("Precomp download exceeds size limit");
          }
          try (var output = Files.newOutputStream(destination)) {
            LitematicStorage.copy(response.body().byteStream(), output,
              LitematicStorage.MAX_FILE_BYTES, cancelled);
          }
          return null;
        }
        if (response.code() >= 300 && response.code() <= 399) {
          String location = response.header("Location");
          if (location == null) throw new IOException("Precomp redirect has no Location");
          URI target;
          try {
            target = current.resolve(location);
          } catch (IllegalArgumentException malformed) {
            throw new IOException("Unexpected Precomp release redirect", malformed);
          }
          if (!"https".equalsIgnoreCase(target.getScheme()) || target.getUserInfo() != null
              || target.getHost() == null || target.getPort() != -1 && target.getPort() != 443
              || !Set.of("github.com", "release-assets.githubusercontent.com",
                "objects.githubusercontent.com").contains(target.getHost())) {
            throw new IOException("Unexpected Precomp release redirect");
          }
          return target;
        }
        throw new IOException("Precomp download HTTP " + response.code());
      });
      if (next == null) return;
      uri = next;
    }
    throw new IOException("Too many Precomp release redirects");
  }

  private static final class NativeLog {
    final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    final CompletableFuture<Void> drained = new CompletableFuture<>();
    final Thread reader;

    NativeLog(InputStream stream) {
      reader = Threads.start("openst-precomp-log", () -> {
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
