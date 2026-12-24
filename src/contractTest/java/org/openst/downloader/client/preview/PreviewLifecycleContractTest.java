package org.openst.downloader.client.preview;

import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import okhttp3.OkHttpClient;

public final class PreviewLifecycleContractTest {
  public static void main(String[] args) throws Exception {
    if (args.length > 0 && args[0].equals("decoder-helper")) {
      decoderHelper(args);
      return;
    }
    fixedOversizedViewportSettlesWithoutRedownloading();
    realDownloadsSettleAcrossRenderFrames();
    viewportChangesAndManualRetryReadmitDeferredImages();
    releasedCapacityReadmitsOnlyDeferredImagesThatFit();
    manualRetryEvictsOffscreenBeforeVisibleTextures();
    returningViewportReusesItsInFlightDownload();
    offscreenCompletionDoesNotDisplaceTheLatestViewport();
    shutdownDisposesQueuedAndLateResourcesWithoutRendering();
    clearInvalidatesQueuedUploadsWithoutStoppingFutureWork();
    uncheckedDecodeFailuresBecomeRetryableInsteadOfLoadingForever();
    failedRenderDispatchDisposesReadyResourceAndAllowsRetry();
    interruptedDecoderExitsBeforeCleanupAndPreservesInterrupt();
    timedOutDecoderExitsAndCleansBothFiles();
    cleanupFailureDoesNotReplaceDecoderFailure();
  }

  private static void fixedOversizedViewportSettlesWithoutRedownloading() {
    List<String> released = new ArrayList<>();
    PreviewCache<String> cache = new PreviewCache<>(16, 16_777_216, released::add);
    Set<String> viewport = Set.of("a", "b", "c");
    int requests = 0;
    long settledRevision = -1;
    for (int frame = 0; frame < 20; frame++) {
      cache.setVisibleUrls(viewport);
      for (String url : List.of("a", "b", "c")) {
        var token = cache.begin(url, null, false);
        if (token != null) {
          requests++;
          cache.succeed(url, token, url, 6_000_000);
        }
        cache.get(url);
      }
      if (frame == 0) settledRevision = cache.revision();
      else equal(settledRevision, cache.revision());
    }
    equal(3, requests);
    equal("a", cache.get("a"));
    equal("b", cache.get("b"));
    equal(null, cache.get("c"));
    equal(true, cache.hasDeferred("c"));
    equal(false, cache.hasFailed("c"));
    equal(List.of("c"), released);
    cache.clear();
    equal(Set.of("a", "b", "c"), new HashSet<>(released));
    equal(3, released.size());
  }

  private static void realDownloadsSettleAcrossRenderFrames() throws Exception {
    BufferedImage source = new BufferedImage(30, 20, BufferedImage.TYPE_INT_RGB);
    ByteArrayOutputStream encoded = new ByteArrayOutputStream();
    ImageIO.write(source, "PNG", encoded);
    source.flush();
    byte[] bytes = encoded.toByteArray();
    AtomicInteger requests = new AtomicInteger();
    AtomicInteger released = new AtomicInteger();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      requests.incrementAndGet();
      try {
        exchange.getResponseHeaders().set("Content-Type", "image/png");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
      } finally {
        exchange.close();
      }
    });
    String base = "http://127.0.0.1:" + server.getAddress().getPort();
    var http = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build();
    var policy = new ImageTargetPolicy(base + "/", http.dns());
    List<String> urls = List.of(base + "/a", base + "/b", base + "/c");
    Set<String> viewport = Set.copyOf(urls);
    BlockingQueue<Runnable> render = new LinkedBlockingQueue<>();
    java.util.function.Consumer<BufferedImage> dispose = image -> {
      image.flush();
      released.incrementAndGet();
    };
    PreviewCache<BufferedImage> cache = new PreviewCache<>(16, 1_677, dispose);
    PreviewWork<BufferedImage> work = new PreviewWork<>(cache, dispose, render::add, () -> {});
    server.start();
    try {
      long settledRevision = -1;
      for (int frame = 0; frame < 20; frame++) {
        cache.setVisibleUrls(viewport);
        for (String url : urls) {
          var pending = cache.begin(url, null, false);
          if (pending == null) continue;
          work.submit(url, pending, () -> ImageIO.read(new ByteArrayInputStream(
            PreviewDecoder.prepare(PreviewDownload.download(http, policy, url)))), image ->
              cache.succeed(url, pending, image, (long) image.getWidth() * image.getHeight()),
            error -> { throw new AssertionError(error); });
        }
        while (urls.stream().anyMatch(cache::isLoading)) {
          Runnable upload = render.poll(3, TimeUnit.SECONDS);
          require(upload != null, "Pending preview did not reach the render queue");
          upload.run();
        }
        int drawn = 0;
        for (String url : urls) {
          BufferedImage texture = cache.get(url);
          if (texture != null) {
            equal(30, texture.getWidth());
            equal(20, texture.getHeight());
            drawn++;
          } else {
            equal(true, cache.hasDeferred(url));
            equal(false, cache.hasFailed(url));
          }
        }
        equal(2, drawn);
        if (frame == 0) settledRevision = cache.revision();
        else equal(settledRevision, cache.revision());
      }
      equal(3, requests.get());
      equal(1, released.get());
    } finally {
      work.shutdown();
      server.stop(0);
    }
    equal(3, released.get());
  }

  private static void viewportChangesAndManualRetryReadmitDeferredImages() {
    List<String> released = new ArrayList<>();
    PreviewCache<String> cache = new PreviewCache<>(16, 16_777_216, released::add);
    cache.setVisibleUrls(Set.of("a", "b", "c"));
    for (String url : List.of("a", "b", "c")) {
      cache.succeed(url, cache.begin(url, null, false), url + "-old", 6_000_000);
    }
    var retry = cache.begin("c", null, true);
    require(retry != null, "Capacity-deferred images must accept manual retry");
    cache.succeed("c", retry, "c-retried", 6_000_000);
    equal("c-retried", cache.get("c"));
    equal(null, cache.get("a"));
    equal(true, cache.hasDeferred("a"));
    equal(null, cache.begin("a", null, false));
    equal(false, cache.hasFailed("a"));
    cache.setVisibleUrls(Set.of("a"));
    var returning = cache.begin("a", null, false);
    require(returning != null, "A changed viewport must reconsider cache admission");
    cache.succeed("a", returning, "a-returned", 6_000_000);
    equal("a-returned", cache.get("a"));
    equal(false, cache.hasDeferred("a"));
    cache.setVisibleUrls(Set.of("other"));
    var other = cache.begin("other", null, false);
    cache.succeed("other", other, "other", 6_000_000);
    cache.setVisibleUrls(Set.of("a", "c"));
    var c = cache.begin("c", null, false);
    require(c != null, "Previously offscreen evicted images must load again");
    cache.succeed("c", c, "c-returned", 6_000_000);
    equal("c-returned", cache.get("c"));
    cache.clear();
    equal(7, released.size());
    equal(7, new HashSet<>(released).size());
  }

  private static void releasedCapacityReadmitsOnlyDeferredImagesThatFit() {
    List<String> released = new ArrayList<>();
    PreviewCache<String> cache = new PreviewCache<>(16, 16_777_216, released::add);
    List<String> urls = List.of("a", "b", "c", "d");
    Set<String> viewport = Set.copyOf(urls);
    Map<String, Long> sizes = Map.of("a", 8_000_000L, "b", 7_000_000L,
      "c", 3_000_000L, "d", 2_000_000L);
    cache.setVisibleUrls(viewport);
    int requests = 0;
    for (String url : urls) {
      cache.succeed(url, cache.begin(url, null, false), url + "-old", sizes.get(url));
      requests++;
    }
    equal(true, cache.hasDeferred("c"));
    equal(true, cache.hasDeferred("d"));
    cache.succeed("c", cache.begin("c", null, true), "c-retried", sizes.get("c"));
    requests++;
    equal(null, cache.get("a"));
    equal("b-old", cache.get("b"));
    equal("c-retried", cache.get("c"));
    equal(false, cache.hasDeferred("d"));
    for (int frame = 0; frame < 20; frame++) {
      cache.setVisibleUrls(viewport);
      for (String url : urls) {
        var pending = cache.begin(url, null, false);
        if (pending != null) {
          requests++;
          cache.succeed(url, pending, url + "-readmitted", sizes.get(url));
        }
        cache.get(url);
      }
    }
    equal(6, requests);
    equal("d-readmitted", cache.get("d"));
    equal(true, cache.hasDeferred("a"));
    equal(false, cache.hasFailed("d"));
    cache.clear();
    equal(6, released.size());
    equal(6, new HashSet<>(released).size());
  }

  private static void manualRetryEvictsOffscreenBeforeVisibleTextures() {
    List<String> released = new ArrayList<>();
    PreviewCache<String> cache = new PreviewCache<>(16, 16_777_216, released::add);
    cache.setVisibleUrls(Set.of("a", "b"));
    cache.succeed("a", cache.begin("a", null, false), "a-visible", 6_000_000);
    cache.succeed("b", cache.begin("b", null, false), "b-offscreen", 6_000_000);
    cache.setVisibleUrls(Set.of("a", "c"));
    cache.succeed("c", cache.begin("c", null, true), "c-retried", 6_000_000);
    equal("a-visible", cache.get("a"));
    equal(null, cache.get("b"));
    equal("c-retried", cache.get("c"));
    equal(List.of("b-offscreen"), released);
    equal(false, cache.hasDeferred("a"));
    cache.clear();
    equal(3, released.size());
  }

  private static void returningViewportReusesItsInFlightDownload() throws Exception {
    BufferedImage source = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
    ByteArrayOutputStream encoded = new ByteArrayOutputStream();
    ImageIO.write(source, "PNG", encoded);
    source.flush();
    byte[] bytes = encoded.toByteArray();
    AtomicInteger requests = new AtomicInteger();
    AtomicInteger published = new AtomicInteger();
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch respond = new CountDownLatch(1);
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      requests.incrementAndGet();
      started.countDown();
      try {
        try {
          if (!respond.await(3, TimeUnit.SECONDS)) throw new IOException("Response not released");
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException(e);
        }
        exchange.getResponseHeaders().set("Content-Type", "image/png");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
      } finally {
        exchange.close();
      }
    });
    String base = "http://127.0.0.1:" + server.getAddress().getPort();
    String url = base + "/image";
    var http = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build();
    var policy = new ImageTargetPolicy(base + "/", http.dns());
    BlockingQueue<Runnable> render = new LinkedBlockingQueue<>();
    PreviewCache<BufferedImage> cache = new PreviewCache<>(2, 20, BufferedImage::flush);
    PreviewWork<BufferedImage> work = new PreviewWork<>(cache, BufferedImage::flush,
      render::add, () -> {});
    server.start();
    try {
      cache.setVisibleUrls(Set.of(url));
      var original = cache.begin(url, null, false);
      work.submit(url, original, () -> ImageIO.read(new ByteArrayInputStream(
        PreviewDownload.download(http, policy, url))), image -> {
          cache.succeed(url, original, image, 6);
          published.incrementAndGet();
        }, error -> { throw new AssertionError(error); });
      require(started.await(3, TimeUnit.SECONDS), "Original download did not start");
      cache.setVisibleUrls(Set.of());
      cache.setVisibleUrls(Set.of(url));
      var returning = cache.begin(url, null, false);
      if (returning != null) {
        work.submit(url, returning, () -> ImageIO.read(new ByteArrayInputStream(
          PreviewDownload.download(http, policy, url))), image -> {
            cache.succeed(url, returning, image, 6);
            published.incrementAndGet();
          }, error -> { throw new AssertionError(error); });
      }
      respond.countDown();
      while (cache.isLoading(url)) {
        Runnable upload = render.poll(3, TimeUnit.SECONDS);
        require(upload != null, "Returning viewport did not receive its texture");
        upload.run();
      }
      equal(1, requests.get());
      equal(1, published.get());
      equal(null, returning);
      equal(3, cache.get(url).getWidth());
      equal(2, cache.get(url).getHeight());
    } finally {
      respond.countDown();
      work.shutdown();
      server.stop(0);
    }
  }

  private static void offscreenCompletionDoesNotDisplaceTheLatestViewport() {
    List<String> released = new ArrayList<>();
    PreviewCache<String> cache = new PreviewCache<>(2, 10, released::add);
    cache.setVisibleUrls(Set.of("a"));
    var pending = cache.begin("a", null, true);
    cache.setVisibleUrls(Set.of("b"));
    cache.succeed("b", cache.begin("b", null, false), "latest", 10);
    cache.succeed("a", pending, "offscreen", 10);
    equal("latest", cache.get("b"));
    equal(null, cache.get("a"));
    equal(false, cache.isLoading("a"));
    equal(List.of("offscreen"), released);
    cache.setVisibleUrls(Set.of("a"));
    require(cache.begin("a", null, false) != null, "Returning image must load after offscreen finish");
    cache.clear();
    equal(List.of("offscreen", "latest"), released);
  }

  private static void shutdownDisposesQueuedAndLateResourcesWithoutRendering() throws Exception {
    Path directory = Files.createTempDirectory("preview-lifetime-");
    BlockingQueue<Runnable> render = new LinkedBlockingQueue<>();
    AtomicInteger cancel = new AtomicInteger();
    AtomicInteger uploads = new AtomicInteger();
    PreviewCache<Path> cache = new PreviewCache<>(2, 20, PreviewLifecycleContractTest::delete);
    PreviewWork<Path> work = new PreviewWork<>(cache, PreviewLifecycleContractTest::delete,
      render::add, cancel::incrementAndGet);
    Path cached = Files.createFile(directory.resolve("cached"));
    cache.succeed("cached", cache.begin("cached", null, false), cached, 1);
    Path queued = Files.createFile(directory.resolve("queued"));
    Path late = Files.createFile(directory.resolve("late"));
    CountDownLatch started = new CountDownLatch(1);
    AtomicBoolean interrupted = new AtomicBoolean();
    try {
      var pending = cache.begin("queued", null, false);
      work.submit("queued", pending, () -> queued, image -> uploads.incrementAndGet(),
        error -> { throw new AssertionError(error); });
      Runnable oldUpload = render.poll(3, TimeUnit.SECONDS);
      require(oldUpload != null, "Decoded image must reach the render queue");
      var loading = cache.begin("late", null, false);
      work.submit("late", loading, () -> {
        started.countDown();
        try {
          new CountDownLatch(1).await();
        } catch (InterruptedException expected) {
          interrupted.set(true);
        }
        return late;
      }, image -> uploads.incrementAndGet(), error -> { throw new AssertionError(error); });
      require(started.await(3, TimeUnit.SECONDS), "Worker did not start");
      work.shutdown();
      equal(true, interrupted.get());
      equal(1, cancel.get());
      equal(false, Files.exists(cached));
      equal(false, Files.exists(queued));
      equal(false, Files.exists(late));
      equal(null, cache.get("cached"));
      equal(null, cache.begin("after-stop", null, false));
      equal(null, cache.begin("after-stop", null, true));
      oldUpload.run();
      equal(0, uploads.get());
      work.submit("queued", pending, () -> {
        throw new AssertionError("Shutdown accepted new decoding work");
      }, image -> uploads.incrementAndGet(), error -> { throw new AssertionError(error); });
      work.shutdown();
      equal(1, cancel.get());
    } finally {
      work.shutdown();
      removeDirectory(directory);
    }
  }

  private static void clearInvalidatesQueuedUploadsWithoutStoppingFutureWork() throws Exception {
    Path directory = Files.createTempDirectory("preview-clear-");
    BlockingQueue<Runnable> render = new LinkedBlockingQueue<>();
    PreviewCache<Path> cache = new PreviewCache<>(2, 20, PreviewLifecycleContractTest::delete);
    PreviewWork<Path> work = new PreviewWork<>(cache, PreviewLifecycleContractTest::delete,
      render::add, () -> {});
    Path stale = Files.createFile(directory.resolve("stale"));
    Path fresh = Files.createFile(directory.resolve("fresh"));
    AtomicInteger uploads = new AtomicInteger();
    try {
      work.submit("url", cache.begin("url", null, false), () -> stale,
        image -> uploads.incrementAndGet(), error -> { throw new AssertionError(error); });
      Runnable oldUpload = render.poll(3, TimeUnit.SECONDS);
      require(oldUpload != null, "Decoded image must reach the render queue");
      work.clear();
      equal(false, Files.exists(stale));
      oldUpload.run();
      equal(0, uploads.get());
      var pending = cache.begin("url", null, false);
      work.submit("url", pending, () -> fresh,
        image -> cache.succeed("url", pending, image, 1),
        error -> { throw new AssertionError(error); });
      Runnable upload = render.poll(3, TimeUnit.SECONDS);
      require(upload != null, "Clear must not permanently stop future decoding");
      upload.run();
      equal(fresh, cache.get("url"));
      require(Files.exists(fresh), "The newly published resource must remain live");
    } finally {
      work.shutdown();
      equal(false, Files.exists(fresh));
      removeDirectory(directory);
    }
  }

  private static void uncheckedDecodeFailuresBecomeRetryableInsteadOfLoadingForever()
      throws Exception {
    Path directory = Files.createTempDirectory("preview-errors-");
    BlockingQueue<Runnable> render = new LinkedBlockingQueue<>();
    PreviewCache<Path> cache = new PreviewCache<>(2, 20, PreviewLifecycleContractTest::delete);
    PreviewWork<Path> work = new PreviewWork<>(cache, PreviewLifecycleContractTest::delete,
      render::add, () -> {});
    try {
      List<Throwable> failures = List.of(new IllegalStateException("decode runtime failure"),
        new AssertionError("decode assertion failure"), new LinkageError("decode native failure"));
      for (int index = 0; index < failures.size(); index++) {
        Throwable expected = failures.get(index);
        String url = "image-" + index;
        AtomicReference<Throwable> observed = new AtomicReference<>();
        var pending = cache.begin(url, null, false);
        work.submit(url, pending, () -> {
          if (expected instanceof Error error) throw error;
          throw (RuntimeException) expected;
        }, image -> { throw new AssertionError("Failed decode reached upload"); }, observed::set);
        Runnable failure = render.poll(3, TimeUnit.SECONDS);
        require(failure != null, "Unchecked decode failure left the preview loading forever");
        failure.run();
        equal(expected, observed.get());
        equal(false, cache.isLoading(url));
        equal(true, cache.hasFailed(url));
        equal(null, cache.get(url));
        equal(null, cache.begin(url, null, false));
        var retry = cache.begin(url, null, true);
        require(retry != null, "Unchecked decode failure must permit manual retry");
        Path resource = Files.createFile(directory.resolve(url));
        work.submit(url, retry, () -> resource,
          image -> cache.succeed(url, retry, image, 1),
          error -> { throw new AssertionError("Retry failed", error); });
        Runnable upload = render.poll(3, TimeUnit.SECONDS);
        require(upload != null, "Retry did not reach upload after unchecked decode failure");
        upload.run();
        equal(resource, cache.get(url));
        equal(false, cache.isLoading(url));
        equal(false, cache.hasFailed(url));
      }
    } finally {
      work.shutdown();
      removeDirectory(directory);
    }
  }

  private static void failedRenderDispatchDisposesReadyResourceAndAllowsRetry() throws Exception {
    Path directory = Files.createTempDirectory("preview-dispatch-");
    BlockingQueue<Runnable> render = new LinkedBlockingQueue<>();
    PreviewCache<Path> cache = new PreviewCache<>(2, 20, PreviewLifecycleContractTest::delete);
    LinkageError expected = new LinkageError("Render dispatch unavailable");
    AtomicBoolean reject = new AtomicBoolean(true);
    PreviewWork<Path> work = new PreviewWork<>(cache, PreviewLifecycleContractTest::delete,
      task -> {
        if (reject.getAndSet(false)) throw expected;
        render.add(task);
      }, () -> {});
    Path resource = Files.createFile(directory.resolve("ready"));
    AtomicReference<Throwable> observed = new AtomicReference<>();
    try {
      var pending = cache.begin("url", null, false);
      work.submit("url", pending, () -> resource,
        image -> { throw new AssertionError("Rejected dispatch reached upload"); }, observed::set);
      Runnable failure = render.poll(3, TimeUnit.SECONDS);
      require(failure != null, "Render dispatch failure left the preview loading forever");
      failure.run();
      equal(expected, observed.get());
      equal(false, Files.exists(resource));
      equal(false, cache.isLoading("url"));
      equal(true, cache.hasFailed("url"));
      var retry = cache.begin("url", null, true);
      require(retry != null, "Dispatch failure must permit retry");
      Path replacement = Files.createFile(directory.resolve("replacement"));
      work.submit("url", retry, () -> replacement,
        image -> cache.succeed("url", retry, image, 1),
        error -> { throw new AssertionError("Retry failed", error); });
      Runnable upload = render.poll(3, TimeUnit.SECONDS);
      require(upload != null, "Dispatch failure prevented a subsequent successful upload");
      upload.run();
      equal(replacement, cache.get("url"));
      equal(false, cache.hasFailed("url"));
    } finally {
      work.shutdown();
      removeDirectory(directory);
    }
  }

  private static void interruptedDecoderExitsBeforeCleanupAndPreservesInterrupt() throws Exception {
    exerciseDecoder(true);
  }

  private static void timedOutDecoderExitsAndCleansBothFiles() throws Exception {
    exerciseDecoder(false);
  }

  private static void exerciseDecoder(boolean interrupt) throws Exception {
    Path directory = Files.createTempDirectory("preview-decoder-");
    Path marker = directory.resolve("started");
    AtomicReference<Throwable> failure = new AtomicReference<>();
    AtomicBoolean interrupted = new AtomicBoolean();
    Thread worker = new Thread(() -> {
      try {
        PreviewDecoder.decodeWebp(webpHeader(), helperCommand(marker, "hold"),
          interrupt ? 30_000 : 5_000, directory);
        failure.set(new AssertionError("Blocked decoder unexpectedly succeeded"));
      } catch (IOException expected) {
        failure.set(expected);
      } finally {
        interrupted.set(Thread.currentThread().isInterrupted());
      }
    }, "decoder-contract");
    ProcessHandle process = null;
    try (WatchService watch = directory.getFileSystem().newWatchService()) {
      directory.register(watch, StandardWatchEventKinds.ENTRY_CREATE);
      worker.start();
      awaitMarker(marker, watch);
      List<String> started = Files.readAllLines(marker);
      process = ProcessHandle.of(Long.parseLong(started.get(0))).orElseThrow();
      Path input = Path.of(started.get(1));
      Path output = Path.of(started.get(2));
      require(Files.exists(input) && Files.exists(output), "Decoder must own both temporary files");
      if (interrupt) worker.interrupt();
      worker.join(8_000);
      require(!worker.isAlive(), "Decoder cancellation must finish within its bounded wait");
      require(failure.get() instanceof IOException, "Expected a decoder IOException");
      require(failure.get().getMessage().contains(interrupt ? "interrupted" : "timed out"),
        "Cancellation reason must survive cleanup: " + failure.get());
      equal(interrupt, interrupted.get());
      equal(false, process.isAlive());
      equal(false, Files.exists(input));
      equal(false, Files.exists(output));
    } finally {
      worker.interrupt();
      if (process != null && process.isAlive()) process.destroyForcibly();
      worker.join(3_000);
      removeDirectory(directory);
    }
  }

  private static void cleanupFailureDoesNotReplaceDecoderFailure() throws Exception {
    Path directory = Files.createTempDirectory("preview-cleanup-");
    Path marker = directory.resolve("started");
    try {
      try {
        PreviewDecoder.decodeWebp(webpHeader(), helperCommand(marker, "dirty-input"),
          5_000, directory);
        throw new AssertionError("Failed decoder unexpectedly succeeded");
      } catch (IOException expected) {
        require(expected.getMessage().contains("decoder failed"), "Cleanup replaced decoder error");
        equal(1, expected.getSuppressed().length);
      }
      List<String> started = Files.readAllLines(marker);
      equal(false, Files.exists(Path.of(started.get(2))));
      require(Files.isDirectory(Path.of(started.get(1))), "Expected deliberate cleanup obstruction");
    } finally {
      removeDirectory(directory);
    }
  }

  private static List<String> helperCommand(Path marker, String mode) {
    boolean windows = System.getProperty("os.name").startsWith("Windows");
    Path java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
    return List.of(java.toString(), "-cp", System.getProperty("java.class.path"),
      PreviewLifecycleContractTest.class.getName(), "decoder-helper", marker.toString(), mode);
  }

  private static byte[] webpHeader() {
    return java.util.HexFormat.of().parseHex(
      "524946461600000057454250565038580a00000000000000010000010000");
  }

  private static void decoderHelper(String[] args) throws Exception {
    Path marker = Path.of(args[1]);
    Path input = Path.of(args[3]);
    Path output = Path.of(args[6]);
    List<String> started = List.of(Long.toString(ProcessHandle.current().pid()),
      input.toString(), output.toString());
    if (args[2].equals("dirty-input")) {
      Files.delete(input);
      Files.createDirectory(input);
      Files.writeString(input.resolve("prevent-delete"), "busy");
      Files.write(marker, started);
      System.exit(7);
    }
    try (var in = FileChannel.open(input, StandardOpenOption.READ, StandardOpenOption.WRITE);
         var out = FileChannel.open(output, StandardOpenOption.WRITE);
         var inputLock = in.lock();
         var outputLock = out.lock()) {
      Path staging = marker.resolveSibling("starting");
      Files.write(staging, started);
      Files.move(staging, marker);
      new CountDownLatch(1).await();
    }
  }

  private static void awaitMarker(Path marker, WatchService watch) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
    while (!Files.exists(marker)) {
      long remaining = deadline - System.nanoTime();
      require(remaining > 0, "Decoder helper did not start");
      var key = watch.poll(remaining, TimeUnit.NANOSECONDS);
      require(key != null, "Decoder helper did not publish its process and files");
      key.pollEvents();
      key.reset();
    }
  }

  private static void removeDirectory(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void delete(Path path) {
    try {
      Files.delete(path);
    } catch (IOException e) {
      throw new AssertionError(e);
    }
  }

  private static void require(boolean condition, String reason) {
    if (!condition) throw new AssertionError(reason);
  }

  private static void equal(Object expected, Object actual) {
    if (!java.util.Objects.equals(expected, actual)) {
      throw new AssertionError("Expected " + expected + ", got " + actual);
    }
  }
}
