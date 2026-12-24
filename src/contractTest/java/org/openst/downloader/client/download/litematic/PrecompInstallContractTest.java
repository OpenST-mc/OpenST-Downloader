package org.openst.downloader.client.download.litematic;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import org.openst.downloader.util.Threads;

public final class PrecompInstallContractTest {
  public static void main(String[] args) throws Exception {
    Path root = Files.createTempDirectory("openst-install-contract-");
    Path prepared = Path.of(System.getProperty("openst.test.nativeCache"))
      .resolve("precomp-0.4.7/precomp.zip");
    Path repacked = root.resolve("repacked.zip");
    repackExecutable(prepared, repacked);
    var response = new AtomicReference<>("valid");
    var bodyStarted = new AtomicReference<>(new CountDownLatch(1));
    var releaseBody = new AtomicReference<>(new CountDownLatch(1));
    var redirectTarget = new AtomicReference<String>();
    var fragments = new AtomicInteger();
    var executor = Executors.newFixedThreadPool(8, Threads.daemonFactory("openst-test-release-"));
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(executor);
    server.createContext("/release", exchange -> {
      try (exchange) {
        switch (response.get()) {
          case "valid", "repacked" -> {
            Path archive = response.get().equals("valid") ? prepared : repacked;
            exchange.sendResponseHeaders(200, Files.size(archive));
            try (var input = Files.newInputStream(archive)) {
              input.transferTo(exchange.getResponseBody());
            }
          }
          case "corrupt" -> {
            exchange.sendResponseHeaders(200, 3);
            exchange.getResponseBody().write(new byte[] {1, 2, 3});
          }
          case "missing" -> exchange.sendResponseHeaders(404, -1);
          case "redirect", "redirect-twice", "redirect-trickle" -> {
            exchange.getResponseHeaders().set("Location",
              response.get().equals("redirect-twice") || response.get().equals("redirect-trickle")
                ? "https://release-assets.githubusercontent.com/pinned-precomp.zip"
                : redirectTarget.get());
            exchange.sendResponseHeaders(302, -1);
          }
          case "trickle" -> trickle(exchange, bodyStarted.get(), releaseBody.get(), fragments);
          case "stall", "stall-headers" -> {
            CountDownLatch release = releaseBody.get();
            if (response.get().equals("stall")) {
              exchange.sendResponseHeaders(200, 0);
              exchange.getResponseBody().write(1);
              exchange.getResponseBody().flush();
            }
            bodyStarted.get().countDown();
            try {
              release.await();
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
          }
          default -> throw new AssertionError("Unknown local response");
        }
      }
    });
    server.createContext("/asset", exchange -> {
      try (exchange) {
        if (response.get().equals("redirect-trickle")) {
          trickle(exchange, bodyStarted.get(), releaseBody.get(), fragments);
        } else if (response.get().equals("redirect-twice")) {
          exchange.getResponseHeaders().set("Location", redirectTarget.get());
          exchange.sendResponseHeaders(302, -1);
        } else {
          exchange.sendResponseHeaders(200, Files.size(prepared));
          try (var input = Files.newInputStream(prepared)) {
            input.transferTo(exchange.getResponseBody());
          }
        }
      }
    });
    server.start();
    URI local = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/release");
    var client = localReleaseClient(local);
    try {
      Path validCache = root.resolve("valid");
      Path executable = new PrecompTool(client, validCache).install(() -> false);
      var platform = PrecompTool.platform(System.getProperty("os.name"),
        System.getProperty("os.arch"));
      equal(platform.hash(), HexFormat.of().formatHex(
        LitematicStorage.digest(executable, () -> false)));
      if (platform.linux() && !Files.isExecutable(executable)) {
        throw new AssertionError("Linux installation is not executable");
      }
      assertNoTemporaryFiles(validCache);
      for (String failure : new String[] {"corrupt", "repacked", "missing"}) {
        response.set(failure);
        Path cache = root.resolve(failure);
        try {
          new PrecompTool(client, cache).install(() -> false);
          throw new AssertionError("Untrusted release was installed: " + failure);
        } catch (IOException expected) {
          if (Files.exists(cache.resolve("precomp-0.4.7").resolve(platform.name()))) {
            throw new AssertionError("Failed installation published executable");
          }
          assertNoTemporaryFiles(cache);
        }
      }
      response.set("redirect");
      redirectTarget.set("https://release-assets.githubusercontent.com/pinned-precomp.zip");
      Path redirected = new PrecompTool(client, root.resolve("redirected")).install(() -> false);
      equal(platform.hash(), HexFormat.of().formatHex(
        LitematicStorage.digest(redirected, () -> false)));
      for (String location : new String[] {
          "http://github.com/precomp.zip", "https://github.com.evil.invalid/precomp.zip",
          "https://user@github.com/precomp.zip", "https://127.0.0.1/precomp.zip",
          "https://github.com:444/precomp.zip", "https:///precomp.zip"}) {
        redirectTarget.set(location);
        for (String chain : new String[] {"redirect", "redirect-twice"}) {
          response.set(chain);
          Path cache = root.resolve("redirect-rejected");
          try {
            new PrecompTool(client, cache).install(() -> false);
            throw new AssertionError("Unsafe release redirect was followed: " + location);
          } catch (IOException expected) {
            if (Files.exists(cache.resolve("precomp-0.4.7").resolve(platform.name()))) {
              throw new AssertionError("Unsafe redirect published executable");
            }
            assertNoTemporaryFiles(cache);
          }
        }
      }
      preservesShortClientDeadline(client, root, platform, response, bodyStarted, releaseBody,
        fragments);
      // 等待响应头和正文停顿都必须响应布尔取消，不依赖线程中断或新字节。
      for (String stall : new String[] {"stall-headers", "stall"}) {
        response.set(stall);
        bodyStarted.set(new CountDownLatch(1));
        releaseBody.set(new CountDownLatch(1));
        Path cancelledCache = root.resolve(stall);
        var cancelled = new AtomicBoolean();
        var outcome = new AtomicReference<Throwable>();
        var stopped = new CountDownLatch(1);
        Thread worker = Threads.start("openst-release-contract", () -> {
          try {
            new PrecompTool(client, cancelledCache).install(cancelled::get);
            outcome.set(new AssertionError("Stalled download ignored cancellation"));
          } catch (Throwable error) {
            outcome.set(error);
          } finally {
            stopped.countDown();
          }
        });
        try {
          if (!bodyStarted.get().await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Local release body did not start");
          }
          cancelled.set(true);
          if (!stopped.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Stalled response prevented cancellation");
          }
          if (!(outcome.get() instanceof InterruptedException)) {
            throw new AssertionError("Wrong cancellation outcome", outcome.get());
          }
          assertNoTemporaryFiles(cancelledCache);
        } finally {
          releaseBody.get().countDown();
          worker.interrupt();
          worker.join(5000);
        }
      }
    } finally {
      releaseBody.get().countDown();
      client.dispatcher().executorService().shutdownNow();
      client.connectionPool().evictAll();
      server.stop(0);
      Threads.close(executor);
      try (var files = Files.walk(root)) {
        for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
      }
    }
  }

  private static void trickle(HttpExchange exchange, CountDownLatch started,
      CountDownLatch release, AtomicInteger fragments) throws IOException {
    exchange.sendResponseHeaders(200, 0);
    try {
      do {
        exchange.getResponseBody().write(1);
        exchange.getResponseBody().flush();
        fragments.incrementAndGet();
        started.countDown();
      } while (!release.await(100, TimeUnit.MILLISECONDS));
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private static void preservesShortClientDeadline(OkHttpClient client, Path root,
      PrecompTool.Platform platform, AtomicReference<String> response,
      AtomicReference<CountDownLatch> bodyStarted, AtomicReference<CountDownLatch> releaseBody,
      AtomicInteger fragments) throws Exception {
    var shortClient = client.newBuilder().callTimeout(1, TimeUnit.SECONDS)
      .readTimeout(5, TimeUnit.SECONDS).build();
    for (String mode : new String[] {"trickle", "redirect-trickle"}) {
      response.set(mode);
      bodyStarted.set(new CountDownLatch(1));
      releaseBody.set(new CountDownLatch(1));
      fragments.set(0);
      Path cache = root.resolve(mode);
      var cancelled = new AtomicBoolean();
      var outcome = new AtomicReference<Throwable>();
      var stopped = new CountDownLatch(1);
      Thread worker = Threads.start("openst-release-contract", () -> {
        try {
          new PrecompTool(shortClient, cache).install(cancelled::get);
          outcome.set(new AssertionError("Trickling release was installed"));
        } catch (Throwable error) {
          outcome.set(error);
        } finally {
          stopped.countDown();
        }
      });
      try {
        if (!bodyStarted.get().await(3, TimeUnit.SECONDS)) {
          throw new AssertionError("Trickling release body did not start");
        }
        // 正文每 100ms 前进，只有保留客户端总截止时间才能在读超时前终止。
        if (!stopped.await(3, TimeUnit.SECONDS)) {
          throw new AssertionError("Precomp installation extended the one-second client deadline");
        }
        if (!(outcome.get() instanceof IOException)) {
          throw new AssertionError("Wrong deadline outcome", outcome.get());
        }
        if (fragments.get() < 3) {
          throw new AssertionError("Deadline case did not exercise a continuously active body");
        }
        if (Files.exists(cache.resolve("precomp-0.4.7").resolve(platform.name()))
            || Files.exists(cache.resolve("precomp-0.4.7/precomp.zip"))) {
          throw new AssertionError("Timed-out installation published an executable or archive");
        }
        assertNoTemporaryFiles(cache);
      } finally {
        cancelled.set(true);
        releaseBody.get().countDown();
        worker.interrupt();
        worker.join(5000);
        if (worker.isAlive()) throw new AssertionError("Deadline worker did not stop");
      }
    }
  }

  private static void repackExecutable(Path original, Path destination) throws IOException {
    String member = PrecompTool.platform(System.getProperty("os.name"),
      System.getProperty("os.arch")).member();
    try (var archive = new java.util.zip.ZipFile(original.toFile());
        var output = new java.util.zip.ZipOutputStream(Files.newOutputStream(destination));
        var input = archive.getInputStream(archive.getEntry(member))) {
      // 正确的程序装入不同发布包仍须拒绝，避免测试只依赖 ZIP 格式校验。
      output.putNextEntry(new java.util.zip.ZipEntry(member));
      input.transferTo(output);
      output.closeEntry();
    }
  }

  private static void assertNoTemporaryFiles(Path cache) throws IOException {
    try (var files = Files.walk(cache)) {
      if (files.anyMatch(file -> file.getFileName().toString().startsWith(".precomp-"))) {
        throw new AssertionError("Installation left temporary download or executable");
      }
    }
  }

  private static void equal(Object expected, Object actual) {
    if (!expected.equals(actual)) throw new AssertionError(expected + " != " + actual);
  }

  // 仅重写固定发布端点；OkHttp 的真实传输、正文关闭及安装校验不变。
  private static OkHttpClient localReleaseClient(URI local) {
    return new OkHttpClient.Builder().followRedirects(true).addInterceptor(chain -> {
      var request = chain.request();
      String original = request.url().toString();
      URI destination;
      if (original.equals(PrecompTool.RELEASE_URL)) {
        destination = local;
      } else if (original.equals(
          "https://release-assets.githubusercontent.com/pinned-precomp.zip")) {
        destination = local.resolve("/asset");
      } else {
        throw new AssertionError("Unexpected external request " + original);
      }
      return chain.proceed(request.newBuilder().url(destination.toString()).build());
    }).build();
  }
}
