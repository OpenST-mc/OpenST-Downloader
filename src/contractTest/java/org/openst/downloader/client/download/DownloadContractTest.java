package org.openst.downloader.client.download;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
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
import okhttp3.OkHttpClient;
import okhttp3.tls.HandshakeCertificates;
import okhttp3.tls.HeldCertificate;
import org.openst.downloader.archive.MachineEntry;
import org.openst.downloader.client.download.litematic.LitematicStorage;
import org.openst.downloader.client.network.UrlBuilder;
import org.openst.downloader.config.DefaultConfig;
import org.openst.downloader.config.DownloaderConfig;
import org.openst.downloader.util.Threads;

public final class DownloadContractTest {
  private static final Gson GSON = new Gson();
  private static final String MIRROR = "https://mirror.invalid/archive/";
  private static final byte[] GZIP = HexFormat.of()
    .parseHex("1f8b080000000000000303000000000000000000");
  private static final byte[] ZIP = HexFormat.of()
    .parseHex("504b0506000000000000000000000000000000000000");

  public static void main(String[] args) throws Exception {
    if (args.length == 1 && "directory".equals(args[0])) {
      DownloadDirectoryContractTest.verify();
      return;
    }
    encodesRepositorySegments();
    projectionUsesDirectArchive();
    taskIdentityDoesNotDependOnPreview();
    validatesOriginalBytes();
    downloadsOriginalBytesThroughRedirect();
    DownloadDirectoryContractTest.verify();
    restoresStoredOriginal();
    rejectsPermanentResponsesWithoutRetry();
    rejectsHttpsDowngradeWithoutRetry();
    retriesTransientServerFailure();
    bodyDeadlineReleasesSlotAndPreservesOriginal();
    invalidDownloadsPreserveOriginal();
    cancellationPreservesOriginal();
    cancelsQueuedWorker();
    cancellationCallbacksDoNotWaitForDownloadSlots();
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
    equal(MIRROR + "content/%E8%A3%85%E7%BD%AE/a%20b%2Bc%23%25/"
        + "%E5%8E%9F%E5%9B%BE%20%2B%23%25.zip",
      UrlBuilder.buildDownloadUrl(zip, MIRROR));
    equal(MIRROR + "content/%E8%A3%85%E7%BD%AE/a%20b%2Bc%23%25/preview%20%2B%23%25.webp",
      UrlBuilder.buildPreviewUrl(zip, MIRROR));
    equal("", UrlBuilder.buildPreviewUrl(entry("sub-empty", "x.rar", ""), MIRROR));
    equal(MIRROR + "content/%E8%A3%85%E7%BD%AE/a%20b%2Bc%23%25/x.rar",
      UrlBuilder.buildDownloadUrl(entry("sub-empty", "x.rar", ""), MIRROR));
  }

  private static void projectionUsesDirectArchive() {
    MachineEntry projection = entry("sub-a +#%", "原图.LITEMATIC", "/content/unrelated/preview.webp");
    equal(MIRROR + "content/%E8%A3%85%E7%BD%AE/a%20b%2Bc%23%25/"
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
      fixture.server.createContext("/content/category/original.litematic", exchange -> {
        exchange.getResponseHeaders().set("Location", "/content/original");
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
        fixture.server.createContext("/content/file.zip", exchange -> {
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

  private static void rejectsHttpsDowngradeWithoutRetry() throws Exception {
    Path root = Files.createTempDirectory("openst-download-tls-contract-");
    Path directory = Files.createDirectory(root.resolve("downloads"));
    Path original = directory.resolve("file.zip");
    Files.write(original, ZIP);
    var ca = new HeldCertificate.Builder().certificateAuthority(1).build();
    var certificate = new HeldCertificate.Builder().commonName("127.0.0.1")
      .addSubjectAlternativeName("127.0.0.1").signedBy(ca).build();
    var serverTls = new HandshakeCertificates.Builder()
      .heldCertificate(certificate, ca.certificate()).build();
    var trust = new HandshakeCertificates.Builder()
      .addTrustedCertificate(ca.certificate()).build();
    var source = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var target = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var handlers = Executors.newFixedThreadPool(8, Threads.daemonFactory("openst-test-http-"));
    var sourceRequests = new AtomicInteger();
    var targetRequests = new AtomicInteger();
    source.setHttpsConfigurator(new HttpsConfigurator(serverTls.sslContext()));
    source.setExecutor(handlers);
    target.setExecutor(handlers);
    target.createContext("/content/file.zip", exchange -> {
      try (exchange) {
        targetRequests.incrementAndGet();
        exchange.sendResponseHeaders(200, ZIP.length);
        exchange.getResponseBody().write(ZIP);
      }
    });
    source.createContext("/content/file.zip", exchange -> {
      try (exchange) {
        sourceRequests.incrementAndGet();
        exchange.getResponseHeaders().set("Location",
          "http://127.0.0.1:" + target.getAddress().getPort() + "/content/file.zip");
        exchange.sendResponseHeaders(302, -1);
      }
    });
    DefaultConfig.init(DownloaderConfig.load(root.resolve("config.json")));
    // 信任本地 CA，但保留真正的生产网络拦截器，避免只验证人工注入的异常。
    var client = DefaultConfig.httpClientBuilder(3)
      .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager()).build();
    var manager = new DownloadManager(directory, client, 3);
    source.start();
    target.start();
    var complete = new CompletableFuture<Boolean>();
    try {
      MachineEntry machine = GSON.fromJson("""
        {"id":"downgrade","filename":"file.zip","folderPath":"","preview":"","sha256":"%s"}
        """.formatted(digest(ZIP)), MachineEntry.class);
      var task = new DownloadTask(machine,
        "https://127.0.0.1:" + source.getAddress().getPort() + "/");
      manager.startDownload(task,
        () -> complete.complete(Thread.currentThread().isInterrupted()));
      equal(false, complete.get(5, TimeUnit.SECONDS));
      equal(DownloadTask.State.FAILED, task.getState());
      equal(1, sourceRequests.get());
      equal(0, targetRequests.get());
      contains(task.getErrorMessage(), "Refusing HTTPS to HTTP redirect");
      equalBytes(ZIP, Files.readAllBytes(original));
      try (var files = Files.list(directory)) {
        equal(List.of(original), files.toList());
      }
    } finally {
      try {
        manager.shutdown();
        if (!complete.isDone()) complete.get(3, TimeUnit.SECONDS);
      } finally {
        source.stop(0);
        target.stop(0);
        Threads.close(handlers);
        client.connectionPool().evictAll();
        try (var paths = Files.walk(root)) {
          for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
      }
    }
  }

  private static void retriesTransientServerFailure() throws Exception {
    try (Fixture fixture = new Fixture(1)) {
      AtomicInteger requests = new AtomicInteger();
      fixture.server.createContext("/content/file.zip", exchange -> {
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

  private static void bodyDeadlineReleasesSlotAndPreservesOriginal() throws Exception {
    for (String mode : new String[] {"headers", "partial", "drip"}) {
      try (Fixture fixture = new Fixture(1, null, 1)) {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        var fragments = Executors.newSingleThreadScheduledExecutor();
        fixture.server.createContext("/content/stalled.zip", exchange -> {
          requests.incrementAndGet();
          exchange.sendResponseHeaders(200, 0);
          var body = exchange.getResponseBody();
          java.util.concurrent.ScheduledFuture<?> drip = null;
          try {
            if (!mode.equals("headers")) {
              body.write(ZIP, 0, 4);
              body.flush();
            }
            if (mode.equals("drip")) {
              drip = fragments.scheduleAtFixedRate(() -> {
                try {
                  body.write(0);
                  body.flush();
                } catch (IOException closed) {
                  // 截止时间会关闭真实连接，服务器仍由测试统一释放。
                }
              }, 100, 100, TimeUnit.MILLISECONDS);
            }
            started.countDown();
            release.await();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          } finally {
            if (drip != null) drip.cancel(false);
            exchange.close();
          }
        });
        fixture.serve("/next.zip", ZIP);
        Files.write(fixture.directory.resolve("stalled.zip"), ZIP);
        DownloadTask stalled = fixture.task("deadline-" + mode, "stalled.zip", "", digest(ZIP));
        DownloadTask next = fixture.task("next-" + mode, "next.zip", "", digest(ZIP));
        CompletableFuture<Boolean> failed = fixture.start(stalled);
        CompletableFuture<Boolean> completed = null;
        try {
          await(started);
          completed = fixture.start(next);
          // 服务器不释放正文：无总截止时间或每个片段重置截止时间都会卡住此处。
          equal(false, failed.get(8, TimeUnit.SECONDS));
          equal(DownloadTask.State.FAILED, stalled.getState());
          equal(3, requests.get());
          if (!mode.equals("headers") && stalled.getDownloadedBytes() == 0) {
            throw new AssertionError("Deadline case did not read the partial response: " + mode);
          }
          equalBytes(ZIP, Files.readAllBytes(fixture.directory.resolve("stalled.zip")));
          equal(false, completed.get(3, TimeUnit.SECONDS));
          equal(DownloadTask.State.DONE, next.getState());
          equalBytes(ZIP, Files.readAllBytes(fixture.directory.resolve("next.zip")));
          fixture.onlyFiles("next.zip", "stalled.zip");
        } finally {
          release.countDown();
          fragments.shutdownNow();
          if (!failed.isDone()) {
            stalled.cancel();
            failed.get(3, TimeUnit.SECONDS);
          }
          if (completed != null && !completed.isDone()) {
            next.cancel();
            completed.get(3, TimeUnit.SECONDS);
          }
        }
      }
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
      fixture.server.createContext("/content/oversized.litematic", exchange -> {
        requests.incrementAndGet();
        exchange.sendResponseHeaders(200, LitematicStorage.MAX_FILE_BYTES + 1);
        // JDK 25 会缓冲响应头，必须实际发送后才能验证客户端的长度预检。
        exchange.getResponseBody().flush();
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
        fixture.server.removeContext("/content/file.litematic");
        fixture.serve("/file.litematic", GZIP);
        DownloadTask replacement = fixture.task("retry-cancel", "file.litematic", "", digest(GZIP));
        fixture.download(replacement);
        equal(DownloadTask.State.DONE, replacement.getState());
        equalBytes(GZIP, Files.readAllBytes(fixture.directory.resolve("file.litematic")));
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

  private static void cancellationCallbacksDoNotWaitForDownloadSlots() throws Exception {
    try (Fixture fixture = new Fixture(1)) {
      var started = new CountDownLatch(1);
      var release = new CountDownLatch(1);
      fixture.blockResponse("/active.zip", started, release);
      AtomicInteger queuedRequests = fixture.serve("/queued.zip", ZIP);
      DownloadTask active = fixture.task("active-batch", "active.zip", "", digest(ZIP));
      CompletableFuture<Boolean> activeComplete = fixture.start(active);
      var queued = new java.util.ArrayList<DownloadTask>();
      var completed = new java.util.ArrayList<CompletableFuture<Boolean>>();
      var blockedCallback = new CountDownLatch(1);
      var releaseCallback = new CountDownLatch(1);
      DownloadTask first = fixture.task("queued-blocker", "queued.zip", "", digest(ZIP));
      var firstComplete = new CompletableFuture<Boolean>();
      try {
        await(started);
        fixture.manager.startDownload(first, () -> {
          blockedCallback.countDown();
          boolean interrupted = Thread.interrupted();
          try {
            await(releaseCallback);
            firstComplete.complete(interrupted);
          } catch (InterruptedException error) {
            firstComplete.completeExceptionally(error);
          } finally {
            if (interrupted) Thread.currentThread().interrupt();
          }
        });
        first.cancel();
        await(blockedCallback);
        for (int i = 0; i < 32; i++) {
          DownloadTask task = fixture.task("queued-" + i, "queued.zip", "", digest(ZIP));
          queued.add(task);
          completed.add(fixture.start(task));
        }
        queued.forEach(DownloadTask::cancel);
        // 完成通道忙碌时也必须先中断在途下载，并完成其真实文件清理。
        active.cancel();
        equal(true, activeComplete.get(3, TimeUnit.SECONDS));
        fixture.onlyFiles();
        releaseCallback.countDown();
        equal(true, firstComplete.get(3, TimeUnit.SECONDS));
        for (int i = 0; i < queued.size(); i++) {
          equal(true, completed.get(i).get(3, TimeUnit.SECONDS));
          equal(DownloadTask.State.CANCELLED, queued.get(i).getState());
        }
        equal(0, queuedRequests.get());
      } finally {
        releaseCallback.countDown();
        release.countDown();
        first.cancel();
        active.cancel();
        queued.forEach(DownloadTask::cancel);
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
        DownloadTask queued = fixture.task("shutdown-queued", "queued.zip", "", digest(ZIP));
        CompletableFuture<Boolean> queuedComplete = fixture.start(queued);
        fixture.manager.shutdown();
        equal(true, complete.get(3, TimeUnit.SECONDS));
        equal(true, queuedComplete.get(3, TimeUnit.SECONDS));
        equal(DownloadTask.State.CANCELLED, task.getState());
        equal(DownloadTask.State.CANCELLED, queued.getState());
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
      for (int round = 0; round < 16; round++) {
        publishConcurrentPair(fixture, other);
      }
    }
  }

  private static void publishConcurrentPair(Fixture fixture, byte[] other) throws Exception {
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

  static final class Fixture implements AutoCloseable {
    final Path directory = Files.createTempDirectory("openst-download-contract-");
    final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    final java.util.concurrent.ExecutorService handlers = Executors.newFixedThreadPool(8,
      Threads.daemonFactory("openst-test-http-"));
    final OkHttpClient client = new OkHttpClient();
    final DownloadManager manager;
    final DownloaderConfig configuration;
    final AtomicInteger callbacks = new AtomicInteger();
    int submitted;

    Fixture(int concurrent) throws IOException {
      this(concurrent, null);
    }

    Fixture(int concurrent, Path cache) throws IOException {
      this(concurrent, cache, 3);
    }

    Fixture(int concurrent, Path cache, int timeoutSeconds) throws IOException {
      this(concurrent, cache, timeoutSeconds, null);
    }

    Fixture(int concurrent, Path cache, int timeoutSeconds, String initialDirectory)
        throws IOException {
      server.setExecutor(handlers);
      server.start();
      Path tools = cache == null ? directory.resolve(".tools") : cache;
      if (initialDirectory == null) {
        configuration = null;
        manager = new DownloadManager(directory, client, timeoutSeconds, tools, concurrent);
      } else {
        configuration = DownloaderConfig.load(directory.resolve("settings.json5"));
        DownloadDirectoryContractTest.saveDirectory(configuration, initialDirectory);
        manager = new DownloadManager(
          () -> directory.resolve(configuration.values().downloadPath()), client,
          timeoutSeconds, tools, concurrent);
      }
    }

    DownloadTask task(String id, String filename, String folder, String hash) {
      MachineEntry machine = GSON.fromJson("""
        {"id":"%s","filename":"%s","folderPath":"%s","preview":"","sha256":"%s"}
        """.formatted(id, filename, folder, hash), MachineEntry.class);
      return new DownloadTask(machine, "http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    AtomicInteger serve(String path, byte[] bytes) {
      AtomicInteger requests = new AtomicInteger();
      server.createContext("/content" + path, exchange -> {
        requests.incrementAndGet();
        exchange.sendResponseHeaders(200, bytes.length);
        try (var body = exchange.getResponseBody()) {
          body.write(bytes);
        }
      });
      return requests;
    }

    void blockResponse(String path, CountDownLatch started, CountDownLatch release) {
      server.createContext("/content" + path, exchange -> {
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
      client.dispatcher().executorService().shutdownNow();
      client.connectionPool().evictAll();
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
