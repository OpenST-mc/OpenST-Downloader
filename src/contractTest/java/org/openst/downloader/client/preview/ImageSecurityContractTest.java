package org.openst.downloader.client.preview;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import javax.net.SocketFactory;
import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.SNIHostName;
import okhttp3.CertificatePinner;
import okhttp3.tls.HandshakeCertificates;
import okhttp3.tls.HeldCertificate;
import org.openst.downloader.archive.MachineEntry;
import org.openst.downloader.client.markdown.MarkdownRenderer;
import org.openst.downloader.client.network.UrlBuilder;
import org.openst.downloader.network.SocksProxyFixture;
import org.openst.downloader.util.Threads;
import okhttp3.Dns;
import okhttp3.OkHttpClient;

public final class ImageSecurityContractTest {
  private static final InetAddress PUBLIC = literal("1.1.1.1");
  private static final InetAddress LOOPBACK = literal("127.0.0.1");

  public static void main(String[] args) throws Exception {
    rejectsPrivateAndReservedAddressFamilies();
    dnsTimeoutsBoundDetachedWorkAndRecover();
    pinsPublicResolutionAndPreservesHost();
    httpsImagesRetainLogicalIdentityThroughDirectAndProxyRoutes();
    rejectsMixedDnsAnswersAndPrivateRedirects();
    trustsOnlyExplicitMirrorOriginAndPath();
    followsPublicRedirectsAndBoundsCycles();
    shutdownCancelsActiveAndRejectsFutureRequests();
    System.out.println("Image destination security contracts verified");
  }

  private static void rejectsPrivateAndReservedAddressFamilies() throws Exception {
    for (String value : List.of("0.1.2.3", "10.1.2.3", "127.0.0.1", "100.100.100.200",
        "169.254.169.254", "172.16.0.1", "192.168.1.1", "192.0.2.1", "198.18.0.1",
        "198.51.100.1", "203.0.113.1", "224.0.0.1", "240.0.0.1", "168.63.129.16",
        "::", "::1", "fc00::1", "fd00:ec2::254", "fe80::1", "ff02::1",
        "::ffff:127.0.0.1", "::127.0.0.1", "2001:db8::1", "2001::1", "2002:7f00:1::",
        "3ffe::1", "3fff::1", "64:ff9b::7f00:1", "64:ff9b:1::808:808")) {
      check(!ImageTargetPolicy.isPublicAddress(literal(value)), "Reserved address allowed: " + value);
    }
    for (String value : List.of("1.1.1.1", "8.8.8.8", "2606:4700:4700::1111",
        "2001:4860:4860::8888", "2601::1", "64:ff9b::808:808")) {
      check(ImageTargetPolicy.isPublicAddress(literal(value)), "Public address rejected: " + value);
    }
    AtomicInteger lookups = new AtomicInteger();
    ImageTargetPolicy policy = new ImageTargetPolicy("", host -> {
      lookups.incrementAndGet();
      return List.of(LOOPBACK);
    });
    for (String url : List.of("file:///etc/passwd", "http://user:pass@images.invalid/a",
        "http://images.invalid/a%ZZ", "http://images.invalid/a%2Fb")) {
      rejected(() -> policy.resolve(url, deadline()), "Invalid image");
    }
    equal(0, lookups.get());
  }

  private static void dnsTimeoutsBoundDetachedWorkAndRecover() throws Exception {
    var release = new CountDownLatch(1);
    var completed = new java.util.concurrent.LinkedBlockingQueue<Boolean>();
    var started = new AtomicInteger();
    ImageTargetPolicy stalled = new ImageTargetPolicy("", host -> {
      started.incrementAndGet();
      boolean interrupted = false;
      try {
        while (true) {
          try {
            release.await();
            return List.of(PUBLIC);
          } catch (InterruptedException error) {
            // why: 模拟不能被中断的系统 DNS，调用截止时间仍不能无界创建平台线程。
            interrupted = true;
          }
        }
      } finally {
        completed.add(true);
        if (interrupted) Thread.currentThread().interrupt();
      }
    });
    try {
      for (int attempt = 0; attempt < 12; attempt++) {
        try {
          stalled.resolve("https://images.invalid/a",
            System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(100));
          throw new AssertionError("Blocked DNS unexpectedly returned");
        } catch (IOException expected) {
          check(expected.getMessage().contains("DNS"), "Wrong DNS failure: " + expected);
        }
      }
      check(started.get() > 0, "The stalled DNS resolver was never exercised");
      check(started.get() <= 4, "Timed-out DNS work created unbounded detached workers");
    } finally {
      release.countDown();
      for (int count = started.get(); count > 0; count--) {
        check(completed.poll(3, TimeUnit.SECONDS) != null, "Detached DNS work did not finish");
      }
    }
    ImageTargetPolicy recovered = new ImageTargetPolicy("", host -> List.of(PUBLIC));
    equal(List.of(PUBLIC), recovered.resolve("https://images.invalid/a", deadline()).addresses());
  }

  private static void pinsPublicResolutionAndPreservesHost() throws Exception {
    List<String> hosts = Collections.synchronizedList(new ArrayList<>());
    HttpServer server = server();
    server.createContext("/image", exchange -> {
      try (exchange) {
        hosts.add(exchange.getRequestHeaders().getFirst("Host"));
        byte[] bytes = "public image".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
      }
    });
    server.start();
    try {
      AtomicInteger lookups = new AtomicInteger();
      Dns rebinding = host -> {
        if (host.equals("images.invalid")) {
          return List.of(lookups.incrementAndGet() == 1 ? PUBLIC : LOOPBACK);
        }
        return List.of(literal(host));
      };
      RoutingSockets sockets = new RoutingSockets(server.getAddress());
      OkHttpClient client = client().dns(rebinding).socketFactory(sockets).build();
      String url = "http://images.invalid:" + server.getAddress().getPort() + "/image";
      byte[] bytes = PreviewDownload.download(client, new ImageTargetPolicy("", rebinding), url);
      equal("public image", new String(bytes, StandardCharsets.UTF_8));
      equal(1, lookups.get());
      equal(List.of(PUBLIC), sockets.destinations);
      equal(List.of("images.invalid:" + server.getAddress().getPort()), hosts);
    } finally {
      server.stop(0);
    }
  }

  private static void httpsImagesRetainLogicalIdentityThroughDirectAndProxyRoutes()
      throws Exception {
    String logicalHost = "images.invalid";
    HeldCertificate certificate = new HeldCertificate.Builder()
      .commonName(logicalHost).addSubjectAlternativeName(logicalHost).build();
    HandshakeCertificates serverTls = new HandshakeCertificates.Builder()
      .heldCertificate(certificate).build();
    HandshakeCertificates clientTls = new HandshakeCertificates.Builder()
      .addTrustedCertificate(certificate.certificate()).build();
    HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setHttpsConfigurator(new HttpsConfigurator(serverTls.sslContext()));
    List<String> hosts = Collections.synchronizedList(new ArrayList<>());
    List<String> names = Collections.synchronizedList(new ArrayList<>());
    BufferedImage source = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
    source.setRGB(1, 0, 0xFF12AB34);
    ByteArrayOutputStream encoded = new ByteArrayOutputStream();
    ImageIO.write(source, "png", encoded);
    byte[] content = encoded.toByteArray();
    List<String> paths = Collections.synchronizedList(new ArrayList<>());
    server.createContext("/archive/content/装置/", exchange -> {
      try (exchange) {
        hosts.add(exchange.getRequestHeaders().getFirst("Host"));
        paths.add(exchange.getRequestURI().getPath() + "?" + exchange.getRequestURI().getRawQuery());
        var session = (ExtendedSSLSession) ((HttpsExchange) exchange).getSSLSession();
        for (var name : session.getRequestedServerNames()) {
          names.add(((SNIHostName) name).getAsciiName());
        }
        exchange.sendResponseHeaders(200, content.length);
        exchange.getResponseBody().write(content);
      }
    });
    server.start();
    try (SocksProxyFixture socks = new SocksProxyFixture(server.getAddress());
         HttpConnectProxyFixture connect = new HttpConnectProxyFixture(server.getAddress())) {
      HeldCertificate unrelated = new HeldCertificate.Builder().build();
      CertificatePinner pins = new CertificatePinner.Builder()
        .add(logicalHost, CertificatePinner.pin(certificate.certificate()))
        .add(PUBLIC.getHostAddress(), CertificatePinner.pin(unrelated.certificate())).build();
      String base = "https://" + logicalHost + ":" + server.getAddress().getPort() + "/archive/";
      MachineEntry entry = new Gson().fromJson("""
        {"folderPath":"装置/a b"}
        """, MachineEntry.class);
      List<String> urls = MarkdownRenderer.render("""
        ![relative](<raw space.png?raw=1&size=full>)

        <img src="../shared/escaped%20space.png?raw=1&amp;size=full" alt="HTML diagram">

        ![root](/content/装置/shared/diagram.png?raw=1&size=full)
        """).stream().filter(MarkdownRenderer.MdBlock.ImageBlock.class::isInstance)
        .map(MarkdownRenderer.MdBlock.ImageBlock.class::cast)
        .map(image -> UrlBuilder.resolveImageUrl(entry, image.url(), base)).toList();
      equal(3, urls.size());
      ImageTargetPolicy policy = new ImageTargetPolicy("", host -> List.of(PUBLIC));
      int index = 0;
      for (Proxy proxy : List.of(Proxy.NO_PROXY,
          new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", socks.port())),
          new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", connect.port())))) {
        OkHttpClient.Builder builder = client().proxy(proxy).certificatePinner(pins)
          .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager());
        if (proxy == Proxy.NO_PROXY) builder.socketFactory(new RoutingSockets(server.getAddress()));
        byte[] downloaded = PreviewDownload.download(builder.build(), policy, urls.get(index++));
        BufferedImage decoded = ImageIO.read(
          new ByteArrayInputStream(PreviewDecoder.prepare(downloaded)));
        equal(2, decoded.getWidth());
        equal(1, decoded.getHeight());
        equal(0xFF12AB34, decoded.getRGB(1, 0));
      }
      String authority = logicalHost + ":" + server.getAddress().getPort();
      equal(List.of(authority, authority, authority), hosts);
      equal(List.of(logicalHost, logicalHost, logicalHost), names);
      equal(List.of("/archive/content/装置/a b/raw space.png?raw=1&size=full",
        "/archive/content/装置/shared/escaped space.png?raw=1&size=full",
        "/archive/content/装置/shared/diagram.png?raw=1&size=full"), paths);
      equal(List.of(PUBLIC.getHostAddress()), socks.requestedHosts());
      equal(List.of(PUBLIC.getHostAddress() + ":" + server.getAddress().getPort()),
        connect.requestedTargets());
      OkHttpClient rejectedPin = client()
        .socketFactory(new RoutingSockets(server.getAddress()))
        .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager())
        .certificatePinner(new CertificatePinner.Builder()
          .add(logicalHost, CertificatePinner.pin(unrelated.certificate())).build()).build();
      rejected(() -> PreviewDownload.download(rejectedPin, policy, urls.get(0)), "Hostname");
      equal(3, hosts.size());
    } finally {
      server.stop(0);
    }
  }

  private static void rejectsMixedDnsAnswersAndPrivateRedirects() throws Exception {
    AtomicInteger secretHits = new AtomicInteger();
    HttpServer server = server();
    int port = server.getAddress().getPort();
    server.createContext("/redirect", exchange -> {
      try (exchange) {
        exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/secret");
        exchange.sendResponseHeaders(302, -1);
      }
    });
    server.createContext("/secret", exchange -> {
      secretHits.incrementAndGet();
      exchange.close();
    });
    server.start();
    try {
      Dns resolver = host -> List.of(host.equals("images.invalid") ? PUBLIC : literal(host));
      RoutingSockets sockets = new RoutingSockets(server.getAddress());
      OkHttpClient client = client().socketFactory(sockets).build();
      String source = "http://images.invalid:" + port;
      rejected(() -> PreviewDownload.download(client,
        new ImageTargetPolicy("", host -> List.of(PUBLIC, LOOPBACK)), source + "/image"),
        "non-public");
      equal(0, sockets.destinations.size());
      rejected(() -> PreviewDownload.download(client, new ImageTargetPolicy("", resolver),
        source + "/redirect"), "non-public");
      equal(1, sockets.destinations.size());
      equal(0, secretHits.get());
      rejected(() -> PreviewDownload.download(client, new ImageTargetPolicy("", resolver),
        "http://127.0.0.1:" + port + "/secret"), "non-public");
      equal(0, secretHits.get());
    } finally {
      server.stop(0);
    }
  }

  private static void trustsOnlyExplicitMirrorOriginAndPath() throws Exception {
    AtomicInteger forbidden = new AtomicInteger();
    HttpServer server = server();
    int port = server.getAddress().getPort();
    server.createContext("/archive/image", exchange -> {
      try (exchange) {
        exchange.sendResponseHeaders(200, 1);
        exchange.getResponseBody().write(7);
      }
    });
    server.createContext("/archive/redirect", exchange -> {
      try (exchange) {
        exchange.getResponseHeaders().add("Location", "/secret");
        exchange.sendResponseHeaders(302, -1);
      }
    });
    server.createContext("/secret", exchange -> {
      forbidden.incrementAndGet();
      exchange.close();
    });
    server.start();
    try {
      String base = "http://127.0.0.1:" + port;
      ImageTargetPolicy policy = new ImageTargetPolicy(base + "/archive/", Dns.SYSTEM);
      OkHttpClient client = client().build();
      equal(7, PreviewDownload.download(client, policy, base + "/archive/image")[0] & 255);
      for (String path : List.of("/secret", "/archive/../secret", "/archive/%2e%2e/secret",
          "/archive/redirect")) {
        rejected(() -> PreviewDownload.download(client, policy, base + path), "non-public");
      }
      rejected(() -> policy.resolve("http://127.0.0.1:" + (port == 1 ? 2 : 1)
        + "/archive/image", deadline()), "non-public");
      equal(0, forbidden.get());
    } finally {
      server.stop(0);
    }
  }

  private static void followsPublicRedirectsAndBoundsCycles() throws Exception {
    AtomicInteger cycles = new AtomicInteger();
    HttpServer server = server();
    server.createContext("/image", exchange -> {
      try (exchange) {
        String host = exchange.getRequestHeaders().getFirst("Host");
        byte[] bytes = host.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
      }
    });
    server.createContext("/relative", exchange -> {
      try (exchange) {
        exchange.getResponseHeaders().add("Location", "/image");
        exchange.sendResponseHeaders(307, -1);
      }
    });
    server.createContext("/cycle", exchange -> {
      cycles.incrementAndGet();
      try (exchange) {
        exchange.getResponseHeaders().add("Location", "/cycle");
        exchange.sendResponseHeaders(302, -1);
      }
    });
    server.start();
    try {
      Dns dns = host -> List.of(PUBLIC);
      RoutingSockets sockets = new RoutingSockets(server.getAddress());
      OkHttpClient client = client().socketFactory(sockets).build();
      String host = "images.invalid:" + server.getAddress().getPort();
      ImageTargetPolicy policy = new ImageTargetPolicy("", dns);
      equal(host, new String(PreviewDownload.download(client, policy, "http://" + host
        + "/relative"), StandardCharsets.UTF_8));
      rejected(() -> PreviewDownload.download(client, policy, "http://" + host + "/cycle"),
        "Too many");
      equal(6, cycles.get());
    } finally {
      server.stop(0);
    }
  }

  private static void shutdownCancelsActiveAndRejectsFutureRequests() throws Exception {
    HttpServer server = server();
    CountDownLatch headers = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    server.createContext("/hold", exchange -> {
      try (exchange) {
        exchange.sendResponseHeaders(200, 2);
        exchange.getResponseBody().write(1);
        exchange.getResponseBody().flush();
        headers.countDown();
        if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Fixture was not released");
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
      }
    });
    server.start();
    try {
      String base = "http://127.0.0.1:" + server.getAddress().getPort();
      ImageTargetPolicy policy = new ImageTargetPolicy(base + "/", Dns.SYSTEM);
      OkHttpClient client = client().build();
      var pending = new FutureTask<>(() -> PreviewDownload.download(client, policy, base + "/hold"));
      Thread worker = Threads.start("openst-image-security-contract", pending);
      check(headers.await(2, TimeUnit.SECONDS), "Image request never reached body");
      PreviewDownload.cancelAll();
      try {
        pending.get(2, TimeUnit.SECONDS);
        throw new AssertionError("Shutdown allowed image request to finish");
      } catch (ExecutionException expected) {
        check(expected.getCause() instanceof InterruptedException, "Wrong cancellation cause");
      }
      worker.join(2000);
      check(!worker.isAlive(), "Cancelled image worker survived shutdown");
      try {
        PreviewDownload.download(client, policy, base + "/hold");
        throw new AssertionError("Shutdown allowed a new image request");
      } catch (InterruptedException expected) {
        check(!Thread.currentThread().isInterrupted(), "Wrong thread was interrupted");
      }
    } finally {
      release.countDown();
      server.stop(0);
    }
  }

  private static HttpServer server() throws IOException {
    return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
  }

  private static OkHttpClient.Builder client() {
    return new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(true)
      .callTimeout(3, TimeUnit.SECONDS).retryOnConnectionFailure(false);
  }

  private static long deadline() {
    return System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
  }

  private static InetAddress literal(String value) {
    try {
      return InetAddress.getByName(value);
    } catch (IOException error) {
      throw new AssertionError(error);
    }
  }

  private static void rejected(Throwing action, String reason) throws Exception {
    try {
      action.run();
      throw new AssertionError("Unsafe image accepted: " + reason);
    } catch (IOException expected) {
      check(expected.getMessage().contains(reason), "Unexpected refusal: " + expected);
    }
  }

  @FunctionalInterface
  private interface Throwing { void run() throws Exception; }

  private static void equal(Object expected, Object actual) {
    check(java.util.Objects.equals(expected, actual), "Expected " + expected + ", got " + actual);
  }

  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  private static final class RoutingSockets extends SocketFactory {
    private final InetSocketAddress backend;
    final List<InetAddress> destinations = new ArrayList<>();

    RoutingSockets(InetSocketAddress backend) { this.backend = backend; }

    @Override public Socket createSocket() {
      return new Socket() {
        @Override public void connect(SocketAddress endpoint, int timeout) throws IOException {
          InetSocketAddress actual = (InetSocketAddress) endpoint;
          check(PUBLIC.equals(actual.getAddress()), "Actual route was not the validated public IP");
          destinations.add(actual.getAddress());
          super.connect(backend, timeout);
        }
      };
    }
    @Override public Socket createSocket(String host, int port) throws IOException {
      return connect(new InetSocketAddress(host, port), null);
    }
    @Override public Socket createSocket(String host, int port, InetAddress local, int localPort)
        throws IOException {
      return connect(new InetSocketAddress(host, port), new InetSocketAddress(local, localPort));
    }
    @Override public Socket createSocket(InetAddress host, int port) throws IOException {
      return connect(new InetSocketAddress(host, port), null);
    }
    @Override public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort)
        throws IOException {
      return connect(new InetSocketAddress(host, port), new InetSocketAddress(local, localPort));
    }
    private Socket connect(InetSocketAddress remote, InetSocketAddress local) throws IOException {
      Socket socket = createSocket();
      try {
        if (local != null) socket.bind(local);
        socket.connect(remote);
        return socket;
      } catch (IOException | RuntimeException | Error failure) {
        socket.close();
        throw failure;
      }
    }
  }
}
