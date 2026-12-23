package org.openst.downloader.config;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

public final class DefaultConfig {
  private DefaultConfig() {
  }

  private static DownloaderConfig cfg;

  public static void init(DownloaderConfig config) {
    cfg = config;
  }

  public static int requestTimeout() {
    return cfg.values().requestTimeout();
  }

  public static String downloadPath() {
    return cfg.values().downloadPath();
  }

  public static String getDownloadBaseUrl() {
    String custom = cfg.values().customDownloadBase();
    if (!custom.isBlank()) {
      return custom.strip().replaceAll("/+$", "") + "/";
    }
    return archiveBaseUrl();
  }

  private static String archiveBaseUrl() {
    return useCdn()
      ? "https://cdn.openstmc.com/https:/raw.githubusercontent.com/OpenST-mc/archive/main/"
      : "https://raw.githubusercontent.com/OpenST-mc/archive/main/";
  }

  public static String databaseUrl() {
    return archiveBaseUrl() + "data/release.json";
  }

  public static String tagsUrl() {
    return archiveBaseUrl() + "scripts/config.snapshot.json";
  }

  public static boolean useCdn() {
    return cfg.values().useCdn();
  }

  public static int maxConcurrentDownloads() {
    return 10;
  }

  public static int pageSize() {
    return 20;
  }

  public static HttpClient.Builder httpClientBuilder(int timeoutSeconds) {
    HttpClient.Builder builder = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(timeoutSeconds))
      .followRedirects(HttpClient.Redirect.NORMAL);
    var settings = cfg.values();
    if (settings.proxyEnabled()) {
      InetSocketAddress addr = new InetSocketAddress(settings.proxyHost(), settings.proxyPort());
      if ("SOCKS".equalsIgnoreCase(settings.proxyType())) {
        builder.proxy(new ProxySelector() {
          @Override public List<Proxy> select(URI uri) {
            return List.of(new Proxy(Proxy.Type.SOCKS, addr));
          }
          @Override public void connectFailed(URI uri, SocketAddress sa,
              java.io.IOException e) {}
        });
      } else {
        builder.proxy(ProxySelector.of(addr));
      }
    }
    return builder;
  }
}
