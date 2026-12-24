package org.openst.downloader.client.preview;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import okhttp3.CertificatePinner;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.tls.HandshakeCertificates;
import okhttp3.tls.HeldCertificate;
import org.openst.downloader.network.SocksProxyFixture;

public final class PinnedImageTlsContractTest {
  private static final String LOGICAL_HOST = "images.example.test";
  private static final String PINNED_IP = "1.1.1.1";

  public static void main(String[] args) throws Exception {
    String selected = args.length == 0 ? "all" : args[0];
    switch (selected) {
      case "all" -> {
        numericalAddressPreservesLogicalTlsIdentity();
        socksConnectsToNumericalAddressWithLogicalTlsIdentity();
        httpTunnelConnectsToNumericalAddressWithLogicalTlsIdentity();
        incorrectLogicalHostnameFailsBeforeHttp();
        unknownCertificateAuthorityFailsBeforeHttp();
        incorrectLogicalCertificatePinFailsBeforeHttp();
        baseHostnameVerifierCanStillRejectThePeer();
        literalLogicalHostsOmitSniAndVerifyIpCertificates();
        socketOverloadsKeepTheirActualConnectionAddress();
        trailingDotUsesDnsIdentityAndDoesNotBypassPins();
        logicalIpStillEnforcesItsOwnCertificatePin();
      }
      case "direct" -> numericalAddressPreservesLogicalTlsIdentity();
      case "socks" -> socksConnectsToNumericalAddressWithLogicalTlsIdentity();
      case "connect" -> httpTunnelConnectsToNumericalAddressWithLogicalTlsIdentity();
      case "hostname" -> incorrectLogicalHostnameFailsBeforeHttp();
      case "ca" -> unknownCertificateAuthorityFailsBeforeHttp();
      case "pin" -> incorrectLogicalCertificatePinFailsBeforeHttp();
      case "verifier" -> baseHostnameVerifierCanStillRejectThePeer();
      case "literals" -> literalLogicalHostsOmitSniAndVerifyIpCertificates();
      case "overloads" -> socketOverloadsKeepTheirActualConnectionAddress();
      case "trailing-dot" -> trailingDotUsesDnsIdentityAndDoesNotBypassPins();
      case "ip-pin" -> logicalIpStillEnforcesItsOwnCertificatePin();
      default -> throw new IllegalArgumentException("Unknown TLS contract: " + selected);
    }
  }

  private static void numericalAddressPreservesLogicalTlsIdentity() throws Exception {
    try (Origin origin = new Origin(LOGICAL_HOST)) {
      HeldCertificate unrelatedIpService = new HeldCertificate.Builder().build();
      OkHttpClient base = origin.trustedClient().newBuilder()
        .certificatePinner(new CertificatePinner.Builder()
          .add(LOGICAL_HOST, CertificatePinner.pin(origin.certificate.certificate()))
          .add("127.0.0.1", CertificatePinner.pin(unrelatedIpService.certificate())).build())
        .build();
      OkHttpClient client = pinned(base, LOGICAL_HOST);
      try {
        equal("tls-image", text(client, origin.url("127.0.0.1"), LOGICAL_HOST));
        equal(List.of(LOGICAL_HOST), origin.sni.get());
        equal(LOGICAL_HOST, origin.host.get());
        equal(1, origin.requests.get());
      } finally {
        close(client);
      }
    }
  }

  private static void socksConnectsToNumericalAddressWithLogicalTlsIdentity() throws Exception {
    try (Origin origin = new Origin(LOGICAL_HOST);
         SocksProxyFixture proxy = new SocksProxyFixture(origin.address())) {
      OkHttpClient base = origin.trustedClient().newBuilder()
        .proxy(new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", proxy.port())))
        .build();
      OkHttpClient client = pinned(base, LOGICAL_HOST);
      try {
        equal("tls-image", text(client, origin.url(PINNED_IP), LOGICAL_HOST));
        equal(List.of(PINNED_IP), proxy.requestedHosts());
        equal(List.of(LOGICAL_HOST), origin.sni.get());
        equal(LOGICAL_HOST, origin.host.get());
      } finally {
        close(client);
      }
    }
  }

  private static void httpTunnelConnectsToNumericalAddressWithLogicalTlsIdentity()
      throws Exception {
    try (Origin origin = new Origin(LOGICAL_HOST);
         HttpConnectProxyFixture proxy = new HttpConnectProxyFixture(origin.address())) {
      OkHttpClient base = origin.trustedClient().newBuilder()
        .proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", proxy.port())))
        .build();
      OkHttpClient client = pinned(base, LOGICAL_HOST);
      try {
        equal("tls-image", text(client, origin.url(PINNED_IP), LOGICAL_HOST));
        equal(List.of(PINNED_IP + ":" + origin.address().getPort()), proxy.requestedTargets());
        equal(List.of(LOGICAL_HOST), origin.sni.get());
        equal(LOGICAL_HOST, origin.host.get());
      } finally {
        close(client);
      }
    }
  }

  private static void incorrectLogicalHostnameFailsBeforeHttp() throws Exception {
    try (Origin origin = new Origin(LOGICAL_HOST)) {
      OkHttpClient client = pinned(origin.trustedClient(), "wrong.example.test");
      try {
        failsBeforeHttp(client, origin, "wrong.example.test", SSLPeerUnverifiedException.class);
      } finally {
        close(client);
      }
    }
  }

  private static void unknownCertificateAuthorityFailsBeforeHttp() throws Exception {
    try (Origin origin = new Origin(LOGICAL_HOST)) {
      HeldCertificate unrelated = new HeldCertificate.Builder().certificateAuthority(0).build();
      HandshakeCertificates trust = new HandshakeCertificates.Builder()
        .addTrustedCertificate(unrelated.certificate()).build();
      OkHttpClient base = clientBuilder()
        .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager()).build();
      OkHttpClient client = pinned(base, LOGICAL_HOST);
      try {
        failsBeforeHttp(client, origin, LOGICAL_HOST, SSLHandshakeException.class);
      } finally {
        close(client);
      }
    }
  }

  private static void incorrectLogicalCertificatePinFailsBeforeHttp() throws Exception {
    try (Origin origin = new Origin(LOGICAL_HOST)) {
      HeldCertificate unrelated = new HeldCertificate.Builder().build();
      OkHttpClient base = origin.trustedClient().newBuilder()
        .certificatePinner(new CertificatePinner.Builder()
          .add(LOGICAL_HOST, CertificatePinner.pin(unrelated.certificate())).build()).build();
      OkHttpClient client = pinned(base, LOGICAL_HOST);
      try {
        failsBeforeHttp(client, origin, LOGICAL_HOST, SSLPeerUnverifiedException.class);
      } finally {
        close(client);
      }
    }
  }

  private static void baseHostnameVerifierCanStillRejectThePeer() throws Exception {
    try (Origin origin = new Origin(LOGICAL_HOST)) {
      AtomicReference<String> verifiedHost = new AtomicReference<>();
      OkHttpClient base = origin.trustedClient().newBuilder().hostnameVerifier((host, session) -> {
        verifiedHost.set(host);
        return false;
      }).build();
      OkHttpClient client = pinned(base, LOGICAL_HOST);
      try {
        failsBeforeHttp(client, origin, LOGICAL_HOST, SSLPeerUnverifiedException.class);
        equal(LOGICAL_HOST, verifiedHost.get());
      } finally {
        close(client);
      }
    }
  }

  private static void literalLogicalHostsOmitSniAndVerifyIpCertificates() throws Exception {
    for (String logicalHost : List.of("127.0.0.1", "::1")) {
      try (Origin origin = new Origin(logicalHost)) {
        OkHttpClient client = pinned(origin.trustedClient(), logicalHost);
        try {
          equal("tls-image", text(client, origin.url("127.0.0.1"), logicalHost));
          equal(List.of(), origin.sni.get());
          equal(hostHeader(logicalHost), origin.host.get());
        } finally {
          close(client);
        }
      }
    }
  }

  private static void socketOverloadsKeepTheirActualConnectionAddress() throws Exception {
    try (Origin origin = new Origin(LOGICAL_HOST)) {
      OkHttpClient client = pinned(origin.trustedClient(), LOGICAL_HOST);
      try {
        SSLSocketFactory factory = client.sslSocketFactory();
        InetAddress loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        int port = origin.address().getPort();
        for (int overload = 0; overload < 6; overload++) {
          Socket connection;
          switch (overload) {
            case 0 -> {
              connection = factory.createSocket();
              connection.connect(origin.address(), 3_000);
            }
            case 1 -> connection = factory.createSocket("127.0.0.1", port);
            case 2 -> connection = factory.createSocket("127.0.0.1", port, loopback, 0);
            case 3 -> connection = factory.createSocket(loopback, port);
            case 4 -> connection = factory.createSocket(loopback, port, loopback, 0);
            default -> {
              Socket connected = new Socket();
              try {
                connected.connect(origin.address(), 3_000);
                connection = factory.createSocket(connected, "127.0.0.1", port, true);
              } catch (IOException | RuntimeException failure) {
                connected.close();
                throw failure;
              }
            }
          }
          try (SSLSocket tls = (SSLSocket) connection) {
            tls.setSoTimeout(3_000);
            if (overload == 5) {
              SSLParameters parameters = tls.getSSLParameters();
              parameters.setEndpointIdentificationAlgorithm("HTTPS");
              tls.setSSLParameters(parameters);
            }
            tls.startHandshake();
            if (overload == 5) equal(LOGICAL_HOST, tls.getSession().getPeerHost());
            tls.getOutputStream().write(("GET /image HTTP/1.1\r\nHost: " + LOGICAL_HOST
              + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            tls.getOutputStream().flush();
            String response = new String(tls.getInputStream().readAllBytes(),
              StandardCharsets.UTF_8);
            equal(true, response.startsWith("HTTP/1.1 200 "));
            equal(true, response.endsWith("tls-image"));
            equal(List.of(LOGICAL_HOST), origin.sni.get());
          }
        }
        equal(6, origin.requests.get());
      } finally {
        close(client);
      }
    }
  }

  private static void trailingDotUsesDnsIdentityAndDoesNotBypassPins() throws Exception {
    try (Origin origin = new Origin(LOGICAL_HOST)) {
      String dottedHost = LOGICAL_HOST + ".";
      OkHttpClient base = origin.trustedClient().newBuilder()
        .certificatePinner(new CertificatePinner.Builder()
          .add(LOGICAL_HOST, CertificatePinner.pin(origin.certificate.certificate())).build())
        .build();
      OkHttpClient client = pinned(base, dottedHost);
      try {
        equal("tls-image", text(client, origin.url("127.0.0.1"), dottedHost));
        equal(List.of(LOGICAL_HOST), origin.sni.get());
        equal(dottedHost, origin.host.get());
      } finally {
        close(client);
      }
    }
    for (String pinHost : List.of(LOGICAL_HOST, LOGICAL_HOST + ".")) {
      try (Origin origin = new Origin(LOGICAL_HOST)) {
        HeldCertificate unrelated = new HeldCertificate.Builder().build();
        OkHttpClient base = origin.trustedClient().newBuilder()
          .certificatePinner(new CertificatePinner.Builder()
            .add(pinHost, CertificatePinner.pin(unrelated.certificate())).build()).build();
        OkHttpClient client = pinned(base, LOGICAL_HOST + ".");
        try {
          failsBeforeHttp(client, origin, LOGICAL_HOST + ".", SSLPeerUnverifiedException.class);
        } finally {
          close(client);
        }
      }
    }
  }

  private static void logicalIpStillEnforcesItsOwnCertificatePin() throws Exception {
    try (Origin origin = new Origin("127.0.0.1")) {
      HeldCertificate unrelated = new HeldCertificate.Builder().build();
      OkHttpClient base = origin.trustedClient().newBuilder()
        .certificatePinner(new CertificatePinner.Builder()
          .add("127.0.0.1", CertificatePinner.pin(unrelated.certificate())).build()).build();
      OkHttpClient client = pinned(base, "127.0.0.1");
      try {
        failsBeforeHttp(client, origin, "127.0.0.1", SSLPeerUnverifiedException.class);
      } finally {
        close(client);
      }
    }
  }

  private static OkHttpClient pinned(OkHttpClient base, String logicalHost) {
    return PinnedImageTls.forHost(base, logicalHost)
      .followRedirects(false).followSslRedirects(false).build();
  }

  private static OkHttpClient.Builder clientBuilder() {
    return new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).retryOnConnectionFailure(false)
      .connectTimeout(3, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS)
      .callTimeout(5, TimeUnit.SECONDS);
  }

  private static String text(OkHttpClient client, String url, String logicalHost)
      throws IOException {
    Request request = new Request.Builder().url(url).header("Host", hostHeader(logicalHost)).build();
    try (Response response = client.newCall(request).execute()) {
      equal(200, response.code());
      return response.body().string();
    }
  }

  private static void failsBeforeHttp(OkHttpClient client, Origin origin, String logicalHost,
                                     Class<? extends SSLException> expected) throws IOException {
    try {
      text(client, origin.url("127.0.0.1"), logicalHost);
      throw new AssertionError("Untrusted TLS peer received an HTTP request");
    } catch (SSLException failure) {
      if (!expected.isInstance(failure)) {
        throw new AssertionError("Expected " + expected.getSimpleName(), failure);
      }
      equal(0, origin.requests.get());
    }
  }

  private static String hostHeader(String logicalHost) {
    return logicalHost.indexOf(':') >= 0 ? "[" + logicalHost + "]" : logicalHost;
  }

  private static void close(OkHttpClient client) {
    client.connectionPool().evictAll();
    client.dispatcher().executorService().shutdownNow();
  }

  private static void equal(Object expected, Object actual) {
    if (!Objects.equals(expected, actual)) {
      throw new AssertionError("Expected " + expected + ", got " + actual);
    }
  }

  private static final class Origin implements AutoCloseable {
    private final HeldCertificate certificate;
    private final HttpsServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> host = new AtomicReference<>();
    private final AtomicReference<List<String>> sni = new AtomicReference<>();

    private Origin(String logicalHost) throws IOException {
      certificate = new HeldCertificate.Builder().commonName(logicalHost)
        .addSubjectAlternativeName(logicalHost).build();
      HandshakeCertificates tls = new HandshakeCertificates.Builder()
        .heldCertificate(certificate).build();
      server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.setHttpsConfigurator(new HttpsConfigurator(tls.sslContext()));
      server.createContext("/image", exchange -> {
        try {
          requests.incrementAndGet();
          host.set(exchange.getRequestHeaders().getFirst("Host"));
          ExtendedSSLSession session = (ExtendedSSLSession) ((HttpsExchange) exchange)
            .getSSLSession();
          sni.set(session.getRequestedServerNames().stream()
            .map(name -> ((SNIHostName) name).getAsciiName()).toList());
          byte[] body = "tls-image".getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
        } finally {
          exchange.close();
        }
      });
      server.start();
    }

    private InetSocketAddress address() {
      return server.getAddress();
    }

    private String url(String host) {
      return "https://" + host + ":" + address().getPort() + "/image";
    }

    private OkHttpClient trustedClient() {
      HandshakeCertificates trust = new HandshakeCertificates.Builder()
        .addTrustedCertificate(certificate.certificate()).build();
      return clientBuilder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager()).build();
    }

    @Override public void close() {
      server.stop(0);
    }
  }
}
