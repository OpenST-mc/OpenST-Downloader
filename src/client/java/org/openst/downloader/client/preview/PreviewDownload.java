package org.openst.downloader.client.preview;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.openst.downloader.config.DefaultConfig;
import org.openst.downloader.network.HttpRequests;

final class PreviewDownload {
  private record Fetched(byte[] bytes, String location) {}

  private static final class ImageContentException extends IOException {
    ImageContentException(String message) { super(message); }
  }

  private static final Object LIFECYCLE = new Object();
  private static final Set<Thread> ACTIVE = new HashSet<>();
  private static volatile boolean closed;

  private PreviewDownload() {}

  static byte[] download(String url) throws IOException, InterruptedException {
    OkHttpClient client = DefaultConfig.httpClientBuilder(30).build();
    String mirror = DefaultConfig.customDownloadBase().isBlank()
      ? "" : DefaultConfig.getDownloadBaseUrl();
    return download(client, new ImageTargetPolicy(mirror, client.dns()), url);
  }

  static byte[] download(OkHttpClient client, ImageTargetPolicy policy, String source)
      throws IOException, InterruptedException {
    Thread worker = Thread.currentThread();
    synchronized (LIFECYCLE) {
      checkStopped();
      ACTIVE.add(worker);
    }
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      String next = source;
      for (int redirects = 0; redirects < 6; redirects++) {
        checkStopped();
        ImageTargetPolicy.Target target = policy.resolve(next, deadline);
        Fetched fetched = fetch(client, target, deadline);
        if (fetched.bytes() != null) return fetched.bytes();
        HttpUrl redirected = target.url().resolve(fetched.location());
        if (redirected == null) throw new IOException("Invalid image redirect");
        if (target.url().isHttps() && !redirected.isHttps()) {
          throw new IOException("Image redirect would downgrade HTTPS");
        }
        next = redirected.toString();
      }
      throw new IOException("Too many image redirects");
    } finally {
      synchronized (LIFECYCLE) { ACTIVE.remove(worker); }
    }
  }

  private static Fetched fetch(OkHttpClient base, ImageTargetPolicy.Target target, long deadline)
      throws IOException, InterruptedException {
    IOException failure = null;
    for (InetAddress address : target.addresses()) {
      checkStopped();
      long remaining = deadline - System.nanoTime();
      if (remaining <= 0) throw new IOException("Image request timed out", failure);
      long configured = TimeUnit.MILLISECONDS.toNanos(base.callTimeoutMillis());
      if (configured > 0) remaining = Math.min(remaining, configured);
      HttpUrl pinned = target.url().newBuilder().host(address.getHostAddress()).build();
      OkHttpClient.Builder builder = target.url().isHttps()
        ? PinnedImageTls.forHost(base, target.url().host()) : base.newBuilder();
      // 代理也只接收数值目的地址，不能再次解析攻击者可控制的域名。
      OkHttpClient client = builder.followRedirects(false).followSslRedirects(false)
        .dns(host -> host.equals(pinned.host()) ? List.of(address) : base.dns().lookup(host))
        .callTimeout(remaining, TimeUnit.NANOSECONDS).build();
      Request request = new Request.Builder().url(pinned)
        .header("Host", target.url().uri().getRawAuthority())
        .header("User-Agent", "OpenST-Downloader").build();
      try {
        return HttpRequests.execute(client, request, 30, () -> closed, PreviewDownload::read);
      } catch (ImageContentException terminal) {
        throw terminal;
      } catch (IOException transport) {
        failure = transport;
      }
    }
    throw failure;
  }

  private static Fetched read(Response response) throws IOException, InterruptedException {
    int status = response.code();
    if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
      String location = response.header("Location");
      if (location == null) throw new ImageContentException("Image redirect has no Location");
      return new Fetched(null, location);
    }
    if (status != 200) throw new ImageContentException("Image HTTP " + status);
    long length = response.body().contentLength();
    if (length > PreviewDecoder.MAX_BYTES) {
      throw new ImageContentException("Image exceeds byte limit");
    }
    var output = new ByteArrayOutputStream(length < 0 ? 32 : (int) Math.min(length, 8192));
    byte[] buffer = new byte[8192];
    var input = response.body().byteStream();
    int count;
    while ((count = input.read(buffer)) != -1) {
      checkStopped();
      if ((long) output.size() + count > PreviewDecoder.MAX_BYTES) {
        throw new ImageContentException("Image exceeds byte limit");
      }
      output.write(buffer, 0, count);
    }
    return new Fetched(output.toByteArray(), null);
  }

  private static void checkStopped() throws InterruptedException {
    if (closed || Thread.currentThread().isInterrupted()) {
      throw new InterruptedException("Preview loading stopped");
    }
  }

  static void cancelAll() {
    synchronized (LIFECYCLE) {
      closed = true;
      for (Thread worker : ACTIVE) worker.interrupt();
    }
  }
}
