package org.openst.downloader.client.preview;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import org.openst.downloader.util.Threads;

final class ImageTargetPolicy {
  private static final ThreadPoolExecutor LOOKUPS = new ThreadPoolExecutor(4, 4,
    30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16),
    Threads.daemonFactory("openst-image-dns-"));

  static {
    LOOKUPS.allowCoreThreadTimeOut(true);
  }

  record Target(HttpUrl url, List<InetAddress> addresses) {}

  private final HttpUrl mirror;
  private final Dns dns;

  ImageTargetPolicy(String trustedMirror, Dns dns) throws IOException {
    mirror = trustedMirror.isBlank() ? null : parse(trustedMirror);
    this.dns = dns;
  }

  Target resolve(String source, long deadline) throws IOException, InterruptedException {
    HttpUrl url = parse(source);
    var lookup = new FutureTask<>(() -> dns.lookup(url.host()));
    List<InetAddress> addresses;
    try {
      long remaining = deadline - System.nanoTime();
      if (remaining <= 0) throw new IOException("Image request timed out");
      // why: 系统 DNS 可能忽略中断，独立限量线程与队列不能随超时请求无限增长。
      LOOKUPS.execute(lookup);
      remaining = deadline - System.nanoTime();
      if (remaining <= 0) throw new IOException("Image DNS lookup timed out");
      addresses = lookup.get(remaining, TimeUnit.NANOSECONDS);
    } catch (RejectedExecutionException error) {
      throw new IOException("Image DNS lookup capacity exhausted", error);
    } catch (ExecutionException error) {
      if (error.getCause() instanceof IOException cause) throw cause;
      throw new IOException("Image DNS lookup failed", error.getCause());
    } catch (TimeoutException error) {
      throw new IOException("Image DNS lookup timed out", error);
    } finally {
      if (!lookup.isDone()) lookup.cancel(true);
      LOOKUPS.remove(lookup);
    }
    if (addresses.isEmpty()) throw new UnknownHostException(url.host());
    if (!isTrustedMirror(url)) {
      for (InetAddress address : addresses) {
        if (!isPublicAddress(address)) throw new IOException("Blocked non-public image target");
      }
    }
    return new Target(url, addresses);
  }

  private boolean isTrustedMirror(HttpUrl url) {
    if (mirror == null || !mirror.scheme().equals(url.scheme())
        || !mirror.host().equals(url.host()) || mirror.port() != url.port()) return false;
    String prefix = mirror.encodedPath();
    if (!prefix.endsWith("/")) prefix += "/";
    return url.encodedPath().startsWith(prefix);
  }

  private static HttpUrl parse(String source) throws IOException {
    try {
      URI uri = URI.create(source);
      if ((!"https".equalsIgnoreCase(uri.getScheme())
          && !"http".equalsIgnoreCase(uri.getScheme())) || uri.getHost() == null
          || uri.getRawUserInfo() != null || source.indexOf('\\') >= 0
          || source.chars().anyMatch(Character::isISOControl)) {
        throw new IOException("Invalid image URL");
      }
      HttpUrl url = HttpUrl.get(uri.toASCIIString()).newBuilder().fragment(null).build();
      for (String segment : url.pathSegments()) {
        if (segment.indexOf('/') >= 0 || segment.indexOf('\\') >= 0
            || segment.chars().anyMatch(Character::isISOControl)) {
          throw new IOException("Invalid image path");
        }
      }
      return url;
    } catch (IllegalArgumentException error) {
      throw new IOException("Invalid image URL", error);
    }
  }

  static boolean isPublicAddress(InetAddress address) {
    byte[] bytes = address.getAddress();
    if (bytes.length == 4) return isPublicIpv4(bytes, 0);
    if (bytes.length != 16) return false;
    // 仅允许全球单播；NAT64 的标准前缀还必须验证其实际 IPv4 目的地。
    boolean nat64 = bytes[0] == 0 && bytes[1] == 0x64
      && (bytes[2] & 255) == 0xFF && (bytes[3] & 255) == 0x9B;
    if (nat64) {
      for (int i = 4; i < 12; i++) {
        if (bytes[i] != 0) return false;
      }
      return isPublicIpv4(bytes, 12);
    }
    if ((bytes[0] & 0xE0) != 0x20) return false;
    int prefix = ((bytes[0] & 255) << 8) | (bytes[1] & 255);
    int third = bytes[2] & 255;
    int fourth = bytes[3] & 255;
    if (prefix == 0x2001 && (third < 2 || third == 0x0D && fourth == 0xB8)) return false;
    if (prefix == 0x2002) return false;
    return !(prefix == 0x3FFE || prefix == 0x3FFF && (third & 0xF0) == 0);
  }

  private static boolean isPublicIpv4(byte[] bytes, int offset) {
    int a = bytes[offset] & 255;
    int b = bytes[offset + 1] & 255;
    int c = bytes[offset + 2] & 255;
    int d = bytes[offset + 3] & 255;
    if (a == 0 || a == 10 || a == 127 || a >= 224) return false;
    if (a == 100 && b >= 64 && b <= 127 || a == 169 && b == 254
        || a == 172 && b >= 16 && b <= 31) return false;
    if (a == 192 && (b == 168 || b == 0 && (c == 0 || c == 2) || b == 88 && c == 99)) {
      return false;
    }
    if (a == 198 && (b == 18 || b == 19 || b == 51 && c == 100)
        || a == 203 && b == 0 && c == 113) return false;
    // Azure 控制端点使用公网外观地址，但仍属于实例内网控制面。
    return !(a == 168 && b == 63 && c == 129 && d == 16);
  }
}
