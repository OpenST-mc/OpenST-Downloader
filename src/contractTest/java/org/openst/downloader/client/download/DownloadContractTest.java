package org.openst.downloader.client.download;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.openst.downloader.archive.MachineEntry;
import org.openst.downloader.client.download.litematic.LitematicStorage;
import org.openst.downloader.client.network.UrlBuilder;

public final class DownloadContractTest {
  private static final Gson GSON = new Gson();
  private static final String MIRROR = "https://mirror.invalid/archive/";
  private static final byte[] GZIP = HexFormat.of()
    .parseHex("1f8b080000000000000303000000000000000000");
  private static final byte[] ZIP = HexFormat.of()
    .parseHex("504b0506000000000000000000000000000000000000");

  public static void main(String[] args) throws Exception {
    encodesRepositorySegments();
    projectionUsesDirectArchive();
    taskIdentityDoesNotDependOnPreview();
    validatesOriginalBytes();
    downloadsOriginalBytesThroughRedirect();
    restoresStoredOriginal();
    rejectsPermanentResponsesWithoutRetry();
    retriesTransientServerFailure();
    invalidDownloadsPreserveOriginal();
    cancellationPreservesOriginal();
    cancelsQueuedWorker();
    shutdownCancelsWorker();
    simultaneousNamesUseSeparateTemps();
    System.out.println("Download contracts verified");
  }

  private static MachineEntry entry(String id, String filename, String preview) {
    return GSON.fromJson("""
      {"id":"%s","name":"test","filename":"%s",
       "folderPath":"装置/a b+c#%%","preview":"%s",
       "sha256":"1234567890abcdef"}
      """.formatted(id, filename, preview), MachineEntry.class);
  }

  private static void encodesRepositorySegments() {
    MachineEntry zip = entry("sub-zip", "原图 +#%.zip", "/content/装置/a b+c#%/preview +#%.webp");
    equal(MIRROR + "%E8%A3%85%E7%BD%AE/a%20b%2Bc%23%25/%E5%8E%9F%E5%9B%BE%20%2B%23%25.zip",
      UrlBuilder.buildDownloadUrl(zip, MIRROR));
    equal(MIRROR + "%E8%A3%85%E7%BD%AE/a%20b%2Bc%23%25/preview%20%2B%23%25.webp",
      UrlBuilder.buildPreviewUrl(zip, MIRROR));
    equal("", UrlBuilder.buildPreviewUrl(entry("sub-empty", "x.rar", ""), MIRROR));
    equal(MIRROR + "%E8%A3%85%E7%BD%AE/a%20b%2Bc%23%25/x.rar",
      UrlBuilder.buildDownloadUrl(entry("sub-empty", "x.rar", ""), MIRROR));
  }

  private static void projectionUsesDirectArchive() {
    MachineEntry projection = entry("sub-a +#%", "原图.LITEMATIC", "/content/unrelated/preview.webp");
    equal(MIRROR + "%E8%A3%85%E7%BD%AE/a%20b%2Bc%23%25/"
        + "%E5%8E%9F%E5%9B%BE.LITEMATIC",
      UrlBuilder.buildDownloadUrl(projection, MIRROR));
  }

  private static void taskIdentityDoesNotDependOnPreview() {
    DownloadTask a = new DownloadTask(entry("sub-stable", "file.zip", "/content/old/preview.webp"),
      MIRROR);
    DownloadTask b = new DownloadTask(entry("sub-stable", "file.zip", ""), MIRROR);
    equal("sub-stable", a.getMachineId());
    equal(a.getMachineId(), b.getMachineId());
    equal(a.getDownloadUrl(), b.getDownloadUrl());
    equal("file.zip", a.getFilename());
    equal("1234567890abcdef", a.getExpectedSha256());
  }

  private static void validatesOriginalBytes() throws Exception {
    Path file = Files.createTempFile("openst-download-contract-", ".tmp");
    try {
      accept(file, GZIP, "original.litematic");
      accept(file, ZIP, "world.litematic");
      accept(file, ZIP, "world.zip");
      accept(file, HexFormat.of().parseHex("526172211a070100"), "world.rar");
      Files.write(file, GZIP);
      reject(file, "original.litematic", "0".repeat(64), "SHA-256");
      byte[] stored = "OSTLTM01stored projection".getBytes(StandardCharsets.US_ASCII);
      Files.write(file, stored);
      reject(file, "stored.litematic", digest(stored), "OSTLTM01");
      byte[] html = " \n<!DOCTYPE html><html>gateway error</html>"
        .getBytes(StandardCharsets.UTF_8);
      Files.write(file, html);
      reject(file, "error.zip", digest(html), "HTML");
      reject(file, "error.rar", digest(html), "HTML");
      Files.writeString(file, "not an original projection");
      reject(file, "bad.litematic", digest(Files.readAllBytes(file)), "format");
    } finally {
      Files.deleteIfExists(file);
    }
  }

  private static void downloadsOriginalBytesThroughRedirect() throws Exception {
    try (Fixture fixture = new Fixture(2)) {
      fixture.server.createContext("/category/original.litematic", exchange -> {
        exchange.getResponseHeaders().set("Location", "/original");
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
      });
      fixture.serve("/original", GZIP);
      DownloadTask task = fixture.task("redirect", "original.litematic", "category", digest(GZIP));
      fixture.download(task);
      equal(DownloadTask.State.DONE, task.getState());
      equalBytes(GZIP, Files.readAllBytes(fixture.directory.resolve(task.getFilename())));
      fixture.onlyFiles("original.litematic");
      task.cancel();
      equal(DownloadTask.State.DONE, task.getState());
    }
  }

  private static void restoresStoredOriginal() throws Exception {
    JsonObject golden = golden();
    byte[] stored = Base64.getDecoder().decode(golden.get("stored").getAsString());
    byte[] original = Base64.getDecoder().decode(golden.get("original").getAsString());
    String nativeCache = System.getProperty("openst.test.nativeCache");
    if (nativeCache == null) {
      throw new AssertionError("prepareLitematicNative must supply openst.test.nativeCache");
    }
    try (Fixture fixture = new Fixture(1, Path.of(nativeCache))) {
      fixture.serve("/stored.litematic", stored);
      Files.write(fixture.directory.resolve("stored.litematic"), ZIP);
      DownloadTask task = fixture.task("stored", "stored.litematic", "", digest(original));
      fixture.download(task);
      equal(DownloadTask.State.DONE, task.getState());
      equalBytes(original, Files.readAllBytes(fixture.directory.resolve("stored.litematic")));
      fixture.onlyFiles("stored.litematic");
      byte[] corrupt = java.util.Arrays.copyOf(stored, 52);
      AtomicInteger failures = fixture.serve("/corrupt.litematic", corrupt);
      Files.write(fixture.directory.resolve("corrupt.litematic"), ZIP);
      DownloadTask broken = fixture.task("corrupt", "corrupt.litematic", "", digest(original));
      fixture.download(broken);
      equal(DownloadTask.State.FAILED, broken.getState());
      equal(1, failures.get());
      equalBytes(ZIP, Files.readAllBytes(fixture.directory.resolve("corrupt.litematic")));
      fixture.onlyFiles("corrupt.litematic", "stored.litematic");
    }
    // 摘要不符必须在安装或启动本机程序之前失败。
    try (Fixture fixture = new Fixture(1)) {
      AtomicInteger requests = fixture.serve("/stored.litematic", stored);
      DownloadTask task = fixture.task("wrong-hash", "stored.litematic", "", "0".repeat(64));
      fixture.download(task);
      equal(DownloadTask.State.FAILED, task.getState());
      equal(1, requests.get());
      fixture.onlyFiles();
    }
  }

  private static void rejectsPermanentResponsesWithoutRetry() throws Exception {
    for (int status : new int[] {429, 404}) {
      try (Fixture fixture = new Fixture(1)) {
        AtomicInteger requests = new AtomicInteger();
        fixture.server.createContext("/file.zip", exchange -> {
          requests.incrementAndGet();
          exchange.getResponseHeaders().set("Retry-After", "3600");
          exchange.sendResponseHeaders(status, -1);
          exchange.close();
        });
        DownloadTask task = fixture.task("http-error", "file.zip", "", digest(ZIP));
        fixture.download(task);
        equal(DownloadTask.State.FAILED, task.getState());
        equal(1, requests.get());
        contains(task.getErrorMessage(), "HTTP " + status);
        equal(false, task.getErrorMessage().contains("CDN"));
        fixture.onlyFiles();
        task.cancel();
        equal(DownloadTask.State.FAILED, task.getState());
      }
    }
  }

  private static void retriesTransientServerFailure() throws Exception {
    try (Fixture fixture = new Fixture(1)) {
      AtomicInteger requests = new AtomicInteger();
      fixture.server.createContext("/file.zip", exchange -> {
        if (requests.incrementAndGet() == 1) {
          exchange.sendResponseHeaders(503, -1);
          exchange.close();
          return;
        }
        exchange.sendResponseHeaders(200, ZIP.length);
        try (var body = exchange.getResponseBody()) {
          body.write(ZIP);
        }
      });
      DownloadTask task = fixture.task("retry", "file.zip", "", digest(ZIP));
      fixture.download(task);
      equal(DownloadTask.State.DONE, task.getState());
      equal(2, requests.get());
      equalBytes(ZIP, Files.readAllBytes(fixture.directory.resolve("file.zip")));
      fixture.onlyFiles("file.zip");
    }
  }

  private static void invalidDownloadsPreserveOriginal() throws Exception {
    byte[] html = "<!DOCTYPE html>Vercel Security Checkpoint".getBytes(StandardCharsets.UTF_8);
    for (byte[] bytes : new byte[][] {html, GZIP}) {
      try (Fixture fixture = new Fixture(1)) {
        Files.write(fixture.directory.resolve("file.zip"), ZIP);
        AtomicInteger requests = fixture.serve("/file.zip", bytes);
        DownloadTask task = fixture.task("invalid", "file.zip", "", digest(bytes));
        fixture.download(task);
        equal(DownloadTask.State.FAILED, task.getState());
        equal(1, requests.get());
        equalBytes(ZIP, Files.readAllBytes(fixture.directory.resolve("file.zip")));
        fixture.onlyFiles("file.zip");
      }
    }
    try (Fixture fixture = new Fixture(1)) {
      Files.write(fixture.directory.resolve("file.litematic"), GZIP);
      AtomicInteger requests = fixture.serve("/file.litematic", GZIP);
      DownloadTask task = fixture.task("digest", "file.litematic", "", "0".repeat(64));
      fixture.download(task);
      equal(DownloadTask.State.FAILED, task.getState());
      equal(1, requests.get());
      contains(task.getErrorMessage(), "SHA-256");
      equalBytes(GZIP, Files.readAllBytes(fixture.directory.resolve("file.litematic")));
      fixture.onlyFiles("file.litematic");
    }
    try (Fixture fixture = new Fixture(1)) {
      AtomicInteger requests = new AtomicInteger();
      fixture.server.createContext("/oversized.litematic", exchange -> {
        requests.incrementAndGet();
        exchange.sendResponseHeaders(200, LitematicStorage.MAX_FILE_BYTES + 1);
        exchange.close();
      });
      DownloadTask task = fixture.task("oversized", "oversized.litematic", "", digest(GZIP));
      fixture.download(task);
      equal(DownloadTask.State.FAILED, task.getState());
      equal(1, requests.get());
      contains(task.getErrorMessage(), "128 MiB");
      fixture.onlyFiles();
    }
  }

  private static void cancellationPreservesOriginal() throws Exception {
    for (DownloadTask.State phase : new DownloadTask.State[] {
        DownloadTask.State.DOWNLOADING, DownloadTask.State.VERIFYING}) {
      try (Fixture fixture = new Fixture(1)) {
        JsonObject golden = golden();
        byte[] source = phase == DownloadTask.State.VERIFYING
          ? Base64.getDecoder().decode(golden.get("stored").getAsString()) : GZIP;
        byte[] original = phase == DownloadTask.State.VERIFYING
          ? Base64.getDecoder().decode(golden.get("original").getAsString()) : GZIP;
        fixture.serve("/file.litematic", source);
        Files.write(fixture.directory.resolve("file.litematic"), ZIP);
        DownloadTask task = fixture.task("cancel", "file.litematic", "", digest(original));
        task.setOnProgress(progress -> {
          if (progress.getState() == phase && progress.getDownloadedBytes() > 0) {
            progress.cancel();
          }
        });
        fixture.download(task);
        equal(DownloadTask.State.CANCELLED, task.getState());
        equalBytes(ZIP, Files.readAllBytes(fixture.directory.resolve("file.litematic")));
        fixture.onlyFiles("file.litematic");
      }
    }
  }

  private static void cancelsQueuedWorker() throws Exception {
    try (Fixture fixture = new Fixture(1)) {
      CountDownLatch started = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);
      AtomicInteger queuedRequests = fixture.serve("/queued.zip", ZIP);
      fixture.blockResponse("/active.zip", started, release);
      DownloadTask active = fixture.task("active", "active.zip", "", digest(ZIP));
      DownloadTask queued = fixture.task("queued", "queued.zip", "", digest(ZIP));
      CompletableFuture<Boolean> activeComplete = fixture.start(active);
      try {
        await(started);
        CompletableFuture<Boolean> queuedComplete = fixture.start(queued);
        queued.cancel();
        equal(true, queuedComplete.get(3, TimeUnit.SECONDS));
        equal(DownloadTask.State.CANCELLED, queued.getState());
        equal(0, queuedRequests.get());
        active.cancel();
        equal(true, activeComplete.get(3, TimeUnit.SECONDS));
        equal(DownloadTask.State.CANCELLED, active.getState());
        fixture.onlyFiles();
      } finally {
        release.countDown();
      }
    }
  }

  private static void shutdownCancelsWorker() throws Exception {
    try (Fixture fixture = new Fixture(1)) {
      CountDownLatch started = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);
      fixture.blockResponse("/active.zip", started, release);
      DownloadTask task = fixture.task("shutdown", "active.zip", "", digest(ZIP));
      CompletableFuture<Boolean> complete = fixture.start(task);
      try {
        await(started);
        fixture.manager.shutdown();
        equal(true, complete.get(3, TimeUnit.SECONDS));
        equal(DownloadTask.State.CANCELLED, task.getState());
        DownloadTask rejected = fixture.task("rejected", "rejected.zip", "", digest(ZIP));
        equal(false, fixture.start(rejected).get(3, TimeUnit.SECONDS));
        equal(DownloadTask.State.CANCELLED, rejected.getState());
        fixture.onlyFiles();
      } finally {
        release.countDown();
      }
    }
  }

  private static void simultaneousNamesUseSeparateTemps() throws Exception {
    try (Fixture fixture = new Fixture(2)) {
      byte[] other = ZIP.clone();
      other[other.length - 1] = 1;
      fixture.serve("/first/shared.zip", ZIP);
      fixture.serve("/second/shared.zip", other);
      DownloadTask first = fixture.task("first", "shared.zip", "first", digest(ZIP));
      DownloadTask second = fixture.task("second", "shared.zip", "second", digest(other));
      CountDownLatch received = new CountDownLatch(2);
      java.util.function.Consumer<DownloadTask> barrier = task -> {
        if (task.getState() == DownloadTask.State.DOWNLOADING
            && task.getDownloadedBytes() == ZIP.length) {
          received.countDown();
          try {
            await(received);
          } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
          }
        }
      };
      first.setOnProgress(barrier);
      second.setOnProgress(barrier);
      CompletableFuture<Boolean> one = fixture.start(first);
      CompletableFuture<Boolean> two = fixture.start(second);
      one.get(5, TimeUnit.SECONDS);
      two.get(5, TimeUnit.SECONDS);
      equal(DownloadTask.State.DONE, first.getState());
      equal(DownloadTask.State.DONE, second.getState());
      String actual = digest(Files.readAllBytes(fixture.directory.resolve("shared.zip")));
      if (!actual.equals(digest(ZIP)) && !actual.equals(digest(other))) {
        throw new AssertionError("Concurrent publication corrupted the original archive");
      }
      fixture.onlyFiles("shared.zip");
    }
  }

  private static final class Fixture implements AutoCloseable {
    final Path directory = Files.createTempDirectory("openst-download-contract-");
    final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    final java.util.concurrent.ExecutorService handlers = Executors.newVirtualThreadPerTaskExecutor();
    final DownloadManager manager;
    final AtomicInteger callbacks = new AtomicInteger();
    int submitted;

    Fixture(int concurrent) throws IOException {
      this(concurrent, null);
    }

    Fixture(int concurrent, Path cache) throws IOException {
      server.setExecutor(handlers);
      server.start();
      manager = new DownloadManager(directory,
        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build(), 3,
        cache == null ? directory.resolve(".tools") : cache, concurrent);
    }

    DownloadTask task(String id, String filename, String folder, String hash) {
      MachineEntry machine = GSON.fromJson("""
        {"id":"%s","filename":"%s","folderPath":"%s","preview":"","sha256":"%s"}
        """.formatted(id, filename, folder, hash), MachineEntry.class);
      return new DownloadTask(machine, "http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    AtomicInteger serve(String path, byte[] bytes) {
      AtomicInteger requests = new AtomicInteger();
      server.createContext(path, exchange -> {
        requests.incrementAndGet();
        exchange.sendResponseHeaders(200, bytes.length);
        try (var body = exchange.getResponseBody()) {
          body.write(bytes);
        }
      });
      return requests;
    }

    void blockResponse(String path, CountDownLatch started, CountDownLatch release) {
      server.createContext(path, exchange -> {
        exchange.sendResponseHeaders(200, ZIP.length);
        started.countDown();
        try {
          await(release);
        } catch (InterruptedException error) {
          Thread.currentThread().interrupt();
        } finally {
          exchange.close();
        }
      });
    }

    CompletableFuture<Boolean> start(DownloadTask task) {
      submitted++;
      CompletableFuture<Boolean> complete = new CompletableFuture<>();
      manager.startDownload(task, () -> {
        callbacks.incrementAndGet();
        complete.complete(Thread.currentThread().isInterrupted());
      });
      return complete;
    }

    void download(DownloadTask task) throws Exception {
      start(task).get(10, TimeUnit.SECONDS);
    }

    void onlyFiles(String... names) throws IOException {
      try (var files = Files.list(directory)) {
        equal(List.of(names).stream().sorted().toList(),
          files.map(path -> path.getFileName().toString()).sorted().toList());
      }
    }

    @Override
    public void close() throws IOException {
      manager.shutdown();
      server.stop(0);
      handlers.shutdownNow();
      try (var paths = Files.walk(directory)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
          Files.delete(path);
        }
      }
      equal(submitted, callbacks.get());
    }
  }

  private static JsonObject golden() throws IOException {
    try (var in = DownloadContractTest.class.getResourceAsStream(
        "/download/litematic/litematic-golden.json")) {
      if (in == null) {
        throw new AssertionError("Missing official litematic golden fixture");
      }
      return GSON.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8), JsonObject.class);
    }
  }

  private static void await(CountDownLatch latch) throws InterruptedException {
    if (!latch.await(3, TimeUnit.SECONDS)) {
      throw new AssertionError("Timed out waiting for download coordination");
    }
  }

  private static void accept(Path file, byte[] bytes, String filename) throws Exception {
    Files.write(file, bytes);
    DownloadManager.validateArchive(file, filename, digest(bytes));
  }

  private static void reject(Path file, String filename, String hash, String reason) throws Exception {
    try {
      DownloadManager.validateArchive(file, filename, hash);
    } catch (IOException expected) {
      contains(expected.getMessage(), reason);
      return;
    }
    throw new AssertionError("Accepted invalid download: " + reason);
  }

  private static String digest(byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  private static void equalBytes(byte[] expected, byte[] actual) {
    equal(HexFormat.of().formatHex(expected), HexFormat.of().formatHex(actual));
  }

  private static void contains(String actual, String expected) {
    if (actual == null || !actual.contains(expected)) {
      throw new AssertionError("Expected <" + actual + "> to contain <" + expected + ">");
    }
  }

  private static void equal(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("Expected <" + expected + ">, got <" + actual + ">");
    }
  }
}
