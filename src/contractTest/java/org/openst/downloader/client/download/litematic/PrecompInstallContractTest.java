package org.openst.downloader.client.download.litematic;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;

public final class PrecompInstallContractTest {
  public static void main(String[] args) throws Exception {
    Path root = Files.createTempDirectory("openst-install-contract-");
    Path prepared = Path.of(System.getProperty("openst.test.nativeCache"))
      .resolve("precomp-0.4.7/precomp.zip");
    Path repacked = root.resolve("repacked.zip");
    repackExecutable(prepared, repacked);
    var response = new AtomicReference<>("valid");
    var bodyStarted = new CountDownLatch(1);
    var releaseBody = new CountDownLatch(1);
    var executor = Executors.newVirtualThreadPerTaskExecutor();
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
          case "stall" -> {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(1);
            exchange.getResponseBody().flush();
            bodyStarted.countDown();
            try {
              releaseBody.await();
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
            }
          }
          default -> throw new AssertionError("Unknown local response");
        }
      }
    });
    server.start();
    URI local = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/release");
    try (var client = new LocalReleaseClient(local)) {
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
      // 正文停顿时仍能取消；不能只依赖收到响应头之前的 HTTP 超时。
      response.set("stall");
      Path cancelledCache = root.resolve("cancelled");
      var cancelled = new AtomicBoolean();
      var outcome = new AtomicReference<Throwable>();
      var stopped = new CountDownLatch(1);
      Thread worker = Thread.ofVirtual().start(() -> {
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
        if (!bodyStarted.await(5, TimeUnit.SECONDS)) {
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
        releaseBody.countDown();
        worker.interrupt();
        worker.join(5000);
      }
    } finally {
      releaseBody.countDown();
      server.stop(0);
      executor.close();
      try (var files = Files.walk(root)) {
        for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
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

  // 仅替换外部发布服务地址；正文订阅、缓存校验及文件安装均运行真实代码。
  private static final class LocalReleaseClient extends HttpClient {
    private final HttpClient delegate = HttpClient.newHttpClient();
    private final URI local;

    LocalReleaseClient(URI local) { this.local = local; }
    @Override public Optional<CookieHandler> cookieHandler() { return delegate.cookieHandler(); }
    @Override public Optional<Duration> connectTimeout() { return delegate.connectTimeout(); }
    @Override public Redirect followRedirects() { return delegate.followRedirects(); }
    @Override public Optional<ProxySelector> proxy() { return delegate.proxy(); }
    @Override public SSLContext sslContext() { return delegate.sslContext(); }
    @Override public SSLParameters sslParameters() { return delegate.sslParameters(); }
    @Override public Optional<Authenticator> authenticator() { return delegate.authenticator(); }
    @Override public Version version() { return delegate.version(); }
    @Override public Optional<Executor> executor() { return delegate.executor(); }
    @Override public void close() { delegate.close(); }
    @Override public <T> HttpResponse<T> send(HttpRequest request,
        HttpResponse.BodyHandler<T> handler) throws IOException, InterruptedException {
      return delegate.send(localRequest(request), handler);
    }
    @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request,
        HttpResponse.BodyHandler<T> handler) {
      return delegate.sendAsync(localRequest(request), handler);
    }
    @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request,
        HttpResponse.BodyHandler<T> handler, HttpResponse.PushPromiseHandler<T> push) {
      return delegate.sendAsync(localRequest(request), handler, push);
    }
    private HttpRequest localRequest(HttpRequest request) {
      if (!request.uri().toString().equals(PrecompTool.RELEASE_URL)) {
        throw new AssertionError("Unexpected external request " + request.uri());
      }
      return HttpRequest.newBuilder(local).GET().timeout(Duration.ofSeconds(10)).build();
    }
  }
}
