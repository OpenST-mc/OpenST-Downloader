package org.openst.downloader.network;

import com.sun.net.httpserver.HttpServer;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.openst.downloader.config.DefaultConfig;
import org.openst.downloader.config.DownloaderConfig;
import org.openst.downloader.util.Threads;

public final class NetworkContractTest {
  public static void main(String[] args) throws Exception {
    interruptedExecutorCloseWaitsForFinalFileCleanup();
    try (Configuration configuration = new Configuration()) {
      socksRequestsUseOnlyTheConfiguredProxy(configuration);
      httpRequestsUseOnlyTheConfiguredProxy(configuration);
      unavailableProxiesNeverFallBackToDirect(configuration);
      disabledProxyIgnoresSystemProxy(configuration);
      followsArchiveRedirects(configuration);
      doesNotRetryServiceUnavailableInsideTheTransport(configuration);
      closesResponsesAfterNormalAndExceptionalReaders(configuration);
      pausedBodyHonorsWholeCallDeadline(configuration);
      preservesShorterClientDeadline(configuration);
      cancellationSupplierFailureClosesTheBlockedRequest(configuration);
      abortingBodyStopsReaderBeforeReturning(configuration, false);
      abortingBodyStopsReaderBeforeReturning(configuration, true);
      cancellingOneRequestDoesNotCancelAnother(configuration);
    }
    System.out.println("Network contracts verified");
  }

  private static void interruptedExecutorCloseWaitsForFinalFileCleanup() throws Exception {
    Path output = Files.createTempFile("openst-executor-close-", ".part");
    var started = new CountDownLatch(1);
    var neverReleased = new CountDownLatch(1);
    var cleaning = new CountDownLatch(1);
    var finishCleanup = new CountDownLatch(1);
    var cleaned = new AtomicBoolean();
    var workerFailure = new AtomicReference<Throwable>();
    var worker = java.util.concurrent.Executors.newSingleThreadExecutor(
      Threads.daemonFactory("openst-close-contract-"));
    var restored = new AtomicBoolean();
    worker.execute(() -> {
      started.countDown();
      try {
        neverReleased.await();
      } catch (InterruptedException expected) {
        cleaning.countDown();
        try {
          finishCleanup.await();
          Files.writeString(output, "cleanup finished");
          cleaned.set(true);
        } catch (IOException | InterruptedException failure) {
          workerFailure.set(failure);
        }
      }
    });
    await(started, "Executor task never started");
    Thread owner = Threads.start("openst-close-owner", () -> {
      Thread.currentThread().interrupt();
      Threads.close(worker);
      restored.set(Thread.currentThread().isInterrupted());
    });
    try {
      await(cleaning, "Executor did not enter final file cleanup");
      awaitCloseWaiting(owner);
      owner.interrupt();
      awaitCloseWaiting(owner);
      finishCleanup.countDown();
      owner.join(3000);
      check(!owner.isAlive(), "Interrupted close did not finish");
      check(restored.get(), "Executor close lost its caller's interrupt");
      check(cleaned.get(), "Executor close returned before final file cleanup");
      equal(null, workerFailure.get());
      equal("cleanup finished", Files.readString(output));
    } finally {
      neverReleased.countDown();
      finishCleanup.countDown();
      worker.shutdownNow();
      owner.interrupt();
      owner.join(3000);
      Threads.close(worker);
      Files.deleteIfExists(output);
    }
  }

  private static void awaitCloseWaiting(Thread owner) {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
    while (owner.isInterrupted()
        || owner.getState() != Thread.State.WAITING
          && owner.getState() != Thread.State.TIMED_WAITING) {
      check(owner.isAlive(), "Executor close returned before cleanup was released");
      check(System.nanoTime() < deadline, "Executor close did not resume waiting for cleanup");
      java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
    }
  }

  private static void socksRequestsUseOnlyTheConfiguredProxy(Configuration configuration)
      throws Exception {
    try (Origin direct = new Origin("direct"); Origin upstream = new Origin("through-socks");
         SocksProxyFixture proxy = new SocksProxyFixture(
           new InetSocketAddress("127.0.0.1", upstream.port()))) {
      OkHttpClient client = configuration.client(true, "SOCKS", proxy.port());
      equal("through-socks", text(client, direct.url("/archive")));
      equal(0, direct.requests.get());
      equal(1, upstream.requests.get());
      equal(List.of("127.0.0.1"), proxy.requestedHosts());
    }
  }

  private static void httpRequestsUseOnlyTheConfiguredProxy(Configuration configuration)
      throws Exception {
    AtomicReference<String> requestLine = new AtomicReference<>();
    try (Origin direct = new Origin("direct"); Endpoint proxy = new Endpoint(socket -> {
      String headers = headers(socket.getInputStream());
      requestLine.set(headers.substring(0, headers.indexOf("\r\n")));
      respond(socket.getOutputStream(), "through-http");
    })) {
      OkHttpClient client = configuration.client(true, "HTTP", proxy.port());
      String url = direct.url("/archive?q=1");
      equal("through-http", text(client, url));
      equal("GET " + url + " HTTP/1.1", requestLine.get());
      equal(0, direct.requests.get());
      proxy.check();
    }
  }

  private static void unavailableProxiesNeverFallBackToDirect(Configuration configuration)
      throws Exception {
    try (Origin direct = new Origin("must-not-be-read")) {
      int unavailable;
      try (ServerSocket reserved = listener()) {
        unavailable = reserved.getLocalPort();
      }
      for (String type : List.of("SOCKS", "HTTP")) {
        OkHttpClient client = configuration.client(true, type, unavailable);
        try {
          text(client, direct.url("/private"));
          throw new AssertionError(type + " proxy unexpectedly succeeded");
        } catch (IOException expected) {
          equal(0, direct.requests.get());
        }
      }
    }
  }

  private static void disabledProxyIgnoresSystemProxy(Configuration configuration)
      throws Exception {
    ProxySelector previous = ProxySelector.getDefault();
    try (Origin origin = new Origin("direct"); Endpoint proxy = new Endpoint(socket -> {
      headers(socket.getInputStream());
      respond(socket.getOutputStream(), "system-proxy-must-not-be-used");
    })) {
      ProxySelector.setDefault(new ProxySelector() {
        @Override public List<Proxy> select(URI uri) {
          return List.of(new Proxy(Proxy.Type.HTTP,
            new InetSocketAddress("127.0.0.1", proxy.port())));
        }

        @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) {
          throw new AssertionError("Unexpected system proxy attempt", failure);
        }
      });
      equal("direct", text(configuration.client(false, "HTTP", proxy.port()), origin.url("/")));
      equal(0, proxy.connections.get());
      equal(1, origin.requests.get());
    } finally {
      ProxySelector.setDefault(previous);
    }
  }

  private static void followsArchiveRedirects(Configuration configuration) throws Exception {
    try (Origin origin = new Origin("archive")) {
      origin.server.createContext("/redirect", exchange -> {
        exchange.getResponseHeaders().set("Location", "/final");
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
      });
      equal("archive", text(configuration.direct(), origin.url("/redirect")));
      equal(1, origin.requests.get());
    }
  }

  private static void doesNotRetryServiceUnavailableInsideTheTransport(
      Configuration configuration) throws Exception {
    AtomicInteger requests = new AtomicInteger();
    try (Origin origin = new Origin("unused")) {
      origin.server.createContext("/busy", exchange -> {
        requests.incrementAndGet();
        exchange.getResponseHeaders().set("Retry-After", "0");
        exchange.sendResponseHeaders(503, -1);
        exchange.close();
      });
      int status = HttpRequests.execute(configuration.direct(), request(origin.url("/busy")),
        2, () -> false, response -> {
          equal("0", response.header("Retry-After"));
          return response.code();
        });
      equal(503, status);
      equal(1, requests.get());
    }
  }

  private static void closesResponsesAfterNormalAndExceptionalReaders(Configuration configuration)
      throws Exception {
    try (Origin origin = new Origin("body")) {
      OkHttpClient client = configuration.direct();
      AtomicReference<Response> normal = new AtomicReference<>();
      String value = HttpRequests.execute(client, request(origin.url("/normal")), 2, () -> false,
        response -> {
          normal.set(response);
          return new String(response.body().byteStream().readNBytes(1),
            StandardCharsets.US_ASCII);
        });
      equal("b", value);
      assertClosed(normal.get());
      IOException sentinel = new IOException("reader sentinel");
      AtomicReference<Response> exceptional = new AtomicReference<>();
      try {
        HttpRequests.execute(client, request(origin.url("/exception")), 2, () -> false,
          response -> {
            exceptional.set(response);
            equal((int) 'b', response.body().byteStream().read());
            throw sentinel;
          });
        throw new AssertionError("Reader exception was lost");
      } catch (IOException actual) {
        if (actual != sentinel) {
          throw new AssertionError("Reader IOException identity was lost", actual);
        }
      }
      assertClosed(exceptional.get());
      equal("body", text(client, origin.url("/after-exception")));
    }
  }

  private static void pausedBodyHonorsWholeCallDeadline(Configuration configuration)
      throws Exception {
    try (PausedBody body = new PausedBody()) {
      AtomicBoolean cleaned = new AtomicBoolean();
      long start = System.nanoTime();
      try {
        HttpRequests.execute(configuration.direct(), request(body.url()), 1, () -> false,
          response -> {
            try {
              return response.body().string();
            } finally {
              cleaned.set(true);
            }
          });
        throw new AssertionError("Paused response exceeded deadline without failing");
      } catch (IOException expected) {
        check(cleaned.get(), "Deadline returned before reader cleanup");
        check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3),
          "Whole-call deadline did not cover the response body");
      }
    }
  }

  private static void preservesShorterClientDeadline(Configuration configuration) throws Exception {
    try (PausedBody body = new PausedBody()) {
      OkHttpClient client = configuration.direct().newBuilder()
        .callTimeout(200, TimeUnit.MILLISECONDS).build();
      long start = System.nanoTime();
      try {
        HttpRequests.execute(client, request(body.url()), 10, () -> false,
          response -> response.body().string());
        throw new AssertionError("Short client deadline was replaced by the helper timeout");
      } catch (IOException expected) {
        check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2),
          "Helper ignored the shorter existing client deadline");
      }
    }
  }

  private static void cancellationSupplierFailureClosesTheBlockedRequest(
      Configuration configuration) throws Exception {
    try (PausedBody body = new PausedBody()) {
      AtomicBoolean reading = new AtomicBoolean();
      AtomicBoolean cleaned = new AtomicBoolean();
      IllegalStateException sentinel = new IllegalStateException("cancellation supplier failed");
      try {
        HttpRequests.execute(configuration.direct(), request(body.url()), 10, () -> {
          if (reading.get()) {
            throw sentinel;
          }
          return false;
        }, response -> {
          reading.set(true);
          try {
            return response.body().string();
          } finally {
            cleaned.set(true);
          }
        });
        throw new AssertionError("Cancellation supplier failure was swallowed");
      } catch (IllegalStateException actual) {
        check(actual == sentinel, "Cancellation supplier failure identity was lost");
        check(cleaned.get(), "Cancellation supplier failure left its reader running");
      }
    }
  }

  private static void abortingBodyStopsReaderBeforeReturning(Configuration configuration,
      boolean interrupt) throws Exception {
    Path output = Files.createTempFile("openst-network-", ".part");
    try (PausedBody body = new PausedBody()) {
      AtomicBoolean cancelled = new AtomicBoolean();
      AtomicBoolean cleaned = new AtomicBoolean();
      AtomicReference<Throwable> outcome = new AtomicReference<>();
      AtomicBoolean restoredInterrupt = new AtomicBoolean();
      CountDownLatch firstWrite = new CountDownLatch(1);
      OkHttpClient client = configuration.direct();
      Thread caller = Threads.start("openst-network-contract", () -> {
        try {
          HttpRequests.execute(client, request(body.url()), 10, cancelled::get, response -> {
            try (InputStream input = response.body().byteStream();
                 OutputStream file = Files.newOutputStream(output)) {
              int value = input.read();
              equal((int) 'a', value);
              file.write(value);
              file.flush();
              firstWrite.countDown();
              while ((value = input.read()) != -1) {
                file.write(value);
              }
              return null;
            } finally {
              cleaned.set(true);
            }
          });
          outcome.set(new AssertionError("Aborted request succeeded"));
        } catch (Throwable failure) {
          outcome.set(failure);
          restoredInterrupt.set(Thread.currentThread().isInterrupted());
        }
      });
      try {
        await(firstWrite, "Reader never wrote initial body byte");
        if (interrupt) {
          caller.interrupt();
        } else {
          cancelled.set(true);
        }
        caller.join(3000);
        check(!caller.isAlive(), "Aborted body reader did not terminate");
        check(outcome.get() instanceof InterruptedException,
          "Aborted request did not retain interruption semantics: " + outcome.get());
        check(cleaned.get(), "execute returned while reader still owned its output");
        if (interrupt) {
          check(restoredInterrupt.get(), "Caller interrupt status was not restored");
        }
        equal("a", Files.readString(output));
        body.release.countDown();
        await(body.finished, "Paused server did not finish");
        equal("a", Files.readString(output));
      } finally {
        cancelled.set(true);
        caller.interrupt();
        body.release.countDown();
        caller.join(3000);
      }
    } finally {
      Files.deleteIfExists(output);
    }
  }

  private static void cancellingOneRequestDoesNotCancelAnother(Configuration configuration)
      throws Exception {
    try (PausedBody body = new PausedBody(); PausedBody unrelated = new PausedBody()) {
      AtomicBoolean cancelled = new AtomicBoolean();
      AtomicReference<Throwable> outcome = new AtomicReference<>();
      AtomicReference<Object> survivor = new AtomicReference<>();
      CountDownLatch reading = new CountDownLatch(1);
      CountDownLatch unrelatedReading = new CountDownLatch(1);
      OkHttpClient client = configuration.direct();
      Thread caller = Threads.start("openst-network-contract", () -> {
        try {
          HttpRequests.execute(client, request(body.url()), 10, cancelled::get, response -> {
            reading.countDown();
            return response.body().string();
          });
        } catch (Throwable failure) {
          outcome.set(failure);
        }
      });
      OkHttpClient otherClient = configuration.direct();
      Thread other = Threads.start("openst-network-contract", () -> {
        try {
          survivor.set(HttpRequests.execute(otherClient, request(unrelated.url()), 10,
            () -> false, response -> {
              unrelatedReading.countDown();
              return response.body().string();
            }));
        } catch (Throwable failure) {
          survivor.set(failure);
        }
      });
      try {
        await(reading, "First request did not start reading");
        await(unrelatedReading, "Unrelated request did not start reading");
        cancelled.set(true);
        caller.join(3000);
        check(!caller.isAlive(), "Cancelled request remained active");
        check(outcome.get() instanceof InterruptedException, "Cancellation was not reported");
        unrelated.release.countDown();
        other.join(3000);
        check(!other.isAlive(), "Unrelated request remained active");
        equal("ab", survivor.get());
      } finally {
        cancelled.set(true);
        caller.interrupt();
        other.interrupt();
        body.release.countDown();
        unrelated.release.countDown();
        caller.join(3000);
        other.join(3000);
      }
    }
  }

  private static String text(OkHttpClient client, String url) throws Exception {
    return HttpRequests.execute(client, request(url), 2, () -> false,
      response -> response.body().string());
  }

  private static Request request(String url) {
    return new Request.Builder().url(url).build();
  }

  private static void assertClosed(Response response) throws IOException {
    try {
      response.body().source().readByte();
      throw new AssertionError("Response body remained readable after execute");
    } catch (IllegalStateException expected) {
      // why: 已关闭的真实 Okio source 必须拒绝继续读取，不能只检查回调是否被调用。
    }
  }

  private static String headers(InputStream input) throws IOException {
    StringBuilder result = new StringBuilder();
    while (result.length() < 16384) {
      result.append((char) octet(input));
      int size = result.length();
      if (size >= 4 && result.charAt(size - 4) == '\r' && result.charAt(size - 3) == '\n'
          && result.charAt(size - 2) == '\r' && result.charAt(size - 1) == '\n') {
        return result.toString();
      }
    }
    throw new IOException("Fixture HTTP headers exceed limit");
  }

  private static int octet(InputStream input) throws IOException {
    int value = input.read();
    if (value == -1) {
      throw new EOFException("Fixture connection ended early");
    }
    return value;
  }

  private static void respond(OutputStream output, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.US_ASCII);
    output.write(("HTTP/1.1 200 OK\r\nContent-Length: " + bytes.length
      + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    output.write(bytes);
    output.flush();
  }

  private static ServerSocket listener() throws IOException {
    ServerSocket socket = new ServerSocket();
    socket.bind(new InetSocketAddress("127.0.0.1", 0));
    return socket;
  }

  private static void await(CountDownLatch latch, String message) throws InterruptedException {
    check(latch.await(3, TimeUnit.SECONDS), message);
  }

  private static void check(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void equal(Object expected, Object actual) {
    if (!Objects.equals(expected, actual)) {
      throw new AssertionError("Expected " + expected + ", got " + actual);
    }
  }

  private static final class Configuration implements AutoCloseable {
    private final Path directory = Files.createTempDirectory("openst-network-config-");
    private final DownloaderConfig store = DownloaderConfig.load(directory.resolve("config.json"));

    private Configuration() throws IOException {
      DefaultConfig.init(store);
    }

    private OkHttpClient direct() throws IOException {
      return client(false, "HTTP", 1080);
    }

    private OkHttpClient client(boolean enabled, String type, int port) throws IOException {
      DownloaderConfig.Values defaults = DownloaderConfig.defaults();
      store.save(new DownloaderConfig.Values(10, defaults.useCdn(), "", defaults.downloadPath(),
        enabled, type, "127.0.0.1", port));
      return DefaultConfig.httpClientBuilder(10).build();
    }

    @Override public void close() throws IOException {
      try (var files = Files.walk(directory)) {
        for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
          Files.delete(file);
        }
      }
    }
  }

  private static final class Origin implements AutoCloseable {
    private final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    private final AtomicInteger requests = new AtomicInteger();

    private Origin(String body) throws IOException {
      server.createContext("/", exchange -> {
        requests.incrementAndGet();
        byte[] bytes = body.getBytes(StandardCharsets.US_ASCII);
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
          output.write(bytes);
        }
      });
      server.start();
    }

    private int port() {
      return server.getAddress().getPort();
    }

    private String url(String path) {
      return "http://127.0.0.1:" + port() + path;
    }

    @Override public void close() {
      server.stop(0);
    }
  }

  private static final class PausedBody implements AutoCloseable {
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch finished = new CountDownLatch(1);
    private final Endpoint endpoint = new Endpoint(socket -> {
      headers(socket.getInputStream());
      OutputStream output = socket.getOutputStream();
      output.write(("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n"
        + "Connection: close\r\n\r\na").getBytes(StandardCharsets.US_ASCII));
      output.flush();
      try {
        check(release.await(5, TimeUnit.SECONDS), "Paused fixture was never released");
        output.write('b');
        output.flush();
      } catch (IOException expected) {
        // why: 客户端取消后 socket 可以已经关闭，测试仍须等待服务端的最后写入尝试结束。
      } finally {
        finished.countDown();
      }
    });

    private PausedBody() throws IOException {
    }

    private String url() {
      return "http://127.0.0.1:" + endpoint.port() + "/paused";
    }

    @Override public void close() throws Exception {
      release.countDown();
      endpoint.close();
    }
  }

  @FunctionalInterface
  private interface SocketHandler {
    void handle(Socket socket) throws Exception;
  }

  private static final class Endpoint implements AutoCloseable {
    private final ServerSocket server = listener();
    private final List<Socket> sockets = new ArrayList<>();
    private final List<Thread> workers = new ArrayList<>();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final AtomicInteger connections = new AtomicInteger();
    private final Thread acceptor;
    private volatile boolean closed;

    private Endpoint(SocketHandler handler) throws IOException {
      acceptor = Threads.start("openst-network-contract", () -> {
        while (!closed) {
          try {
            Socket socket = server.accept();
            socket.setSoTimeout(3000);
            synchronized (sockets) {
              sockets.add(socket);
            }
            connections.incrementAndGet();
            workers.add(Threads.start("openst-network-contract", () -> {
              try (socket) {
                handler.handle(socket);
              } catch (Throwable problem) {
                if (!closed) {
                  failure.compareAndSet(null, problem);
                }
              }
            }));
          } catch (IOException problem) {
            if (!closed) {
              failure.compareAndSet(null, problem);
            }
          }
        }
      });
    }

    private int port() {
      return server.getLocalPort();
    }

    private void check() {
      if (failure.get() != null) {
        throw new AssertionError("Proxy fixture failed", failure.get());
      }
    }

    @Override public void close() throws Exception {
      closed = true;
      server.close();
      acceptor.join(3000);
      NetworkContractTest.check(!acceptor.isAlive(), "Fixture acceptor did not terminate");
      synchronized (sockets) {
        for (Socket socket : sockets) {
          socket.close();
        }
      }
      for (Thread worker : workers) {
        worker.join(3000);
        NetworkContractTest.check(!worker.isAlive(), "Fixture worker did not terminate");
      }
      check();
    }
  }
}
