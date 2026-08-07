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

  private static OpenSTDownloaderConfig cfg;

  public static void init(OpenSTDownloaderConfig config) {
    cfg = config;
  }

  public static int requestTimeout() {
    return cfg.requestTimeout();
  }

  public static String downloadPath() {
    return cfg.downloadPath();
  }

  public static String getDownloadBaseUrl() {
    String custom = cfg.customDownloadBase();
    if (custom != null && !custom.isBlank())
      return custom.endsWith("/") ? custom : custom + "/";
    if (cfg.useCdn()) {
      return "https://cdn.openstmc.com/https:/raw.githubusercontent.com"
        + "/OpenST-mc/website/main/archive/archive/";
    }
    return "https://raw.githubusercontent.com/OpenST-mc/website"
      + "/main/archive/archive/";
  }

  public static String databaseUrl() {
    String custom = cfg.customDownloadBase();
    if (custom != null && !custom.isBlank()) {
      String base = custom.endsWith("/") ? custom.substring(0, custom.length() - 1) : custom;
      return base.substring(0, base.lastIndexOf('/')) + "/data/database.json";
    }
    String base = useCDN()
      ? "https://cdn.openstmc.com/https:/raw.githubusercontent.com"
        + "/OpenST-mc/website/main/archive"
      : "https://raw.githubusercontent.com/OpenST-mc/website"
        + "/main/archive";
    return base + "/data/database.json";
  }

  public static String tagsUrl() {
    String custom = cfg.customDownloadBase();
    if (custom != null && !custom.isBlank()) {
      String base = custom.endsWith("/") ? custom.substring(0, custom.length() - 1) : custom;
      return base.substring(0, base.lastIndexOf('/')) + "/data/tags.json";
    }
    String base = useCDN()
      ? "https://cdn.openstmc.com/https:/raw.githubusercontent.com"
        + "/OpenST-mc/website/main/archive"
      : "https://raw.githubusercontent.com/OpenST-mc/website"
        + "/main/archive";
    return base + "/data/tags.json";
  }

  private static boolean useCDN() {
    return cfg.useCdn();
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
    if (cfg.proxyEnabled()) {
      InetSocketAddress addr = new InetSocketAddress(cfg.proxyHost(), cfg.proxyPort());
      if ("SOCKS".equalsIgnoreCase(cfg.proxyType())) {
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
