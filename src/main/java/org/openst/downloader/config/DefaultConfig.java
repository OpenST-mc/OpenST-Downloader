package org.openst.downloader.config;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import okhttp3.Dispatcher;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.openst.downloader.network.HttpsDowngradeException;
import org.openst.downloader.util.Threads;

public final class DefaultConfig {
  private DefaultConfig() {
  }

  private static DownloaderConfig cfg;
  // why: 共享连接和线程；业务取消只针对自己的 Call，不能取消整个 Dispatcher。
  private static final OkHttpClient HTTP = sharedHttpClient();

  public static void init(DownloaderConfig config) {
    cfg = config;
  }

  public static int requestTimeout() {
    return cfg.values().requestTimeout();
  }

  public static String downloadPath() {
    return cfg.values().downloadPath();
  }

  public static String customDownloadBase() {
    return cfg.values().customDownloadBase();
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

  public static OkHttpClient.Builder httpClientBuilder(int timeoutSeconds) {
    OkHttpClient.Builder builder = HTTP.newBuilder()
      .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
      .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
      .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
      .callTimeout(timeoutSeconds, TimeUnit.SECONDS);
    var settings = cfg.values();
    Proxy proxy = Proxy.NO_PROXY;
    if (settings.proxyEnabled()) {
      InetSocketAddress address =
        new InetSocketAddress(settings.proxyHost(), settings.proxyPort());
      Proxy.Type type = "SOCKS".equalsIgnoreCase(settings.proxyType())
        ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
      proxy = new Proxy(type, address);
    }
    // why: 显式 Proxy 不会在失败后回退直连；禁用代理时也不继承系统 ProxySelector。
    return builder.proxy(proxy);
  }

  private static OkHttpClient sharedHttpClient() {
    Dispatcher dispatcher = new Dispatcher(Executors.newCachedThreadPool(
      Threads.daemonFactory("openst-http-")));
    return new OkHttpClient.Builder()
      .dispatcher(dispatcher)
      .proxy(Proxy.NO_PROXY)
      .retryOnConnectionFailure(false)
      .followRedirects(true)
      .followSslRedirects(true)
      .addInterceptor(chain -> restoreRetryAfter(chain.proceed(chain.request())))
      .addNetworkInterceptor(chain -> {
        Response response = chain.proceed(chain.request());
        HttpUrl location = response.header("Location") == null ? null
          : response.request().url().resolve(response.header("Location"));
        if (response.isRedirect() && response.request().url().isHttps()
            && location != null && !location.isHttps()) {
          // why: 保留原 NORMAL 语义，允许升级 HTTPS，拒绝重定向降级泄漏请求内容。
          response.close();
          throw new HttpsDowngradeException();
        }
        if (response.code() == 503 && response.header("Retry-After") != null) {
          // why: OkHttp 的 503/Retry-After:0 重试不受 retryOnConnectionFailure 控制。
          Request tagged = response.request().newBuilder()
            .tag(RetryAfter.class, new RetryAfter(response.headers("Retry-After"))).build();
          return response.newBuilder().request(tagged).removeHeader("Retry-After").build();
        }
        return response;
      }).build();
  }

  private static Response restoreRetryAfter(Response response) {
    Response network = response.networkResponse();
    RetryAfter retryAfter = network == null ? null : network.request().tag(RetryAfter.class);
    if (retryAfter == null) {
      return response;
    }
    Response.Builder builder = response.newBuilder()
      .request(response.request().newBuilder().tag(RetryAfter.class, null).build());
    for (String value : retryAfter.values()) {
      builder.addHeader("Retry-After", value);
    }
    return builder.build();
  }

  private record RetryAfter(List<String> values) {
  }
}
