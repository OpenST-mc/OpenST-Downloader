package org.openst.downloader.client.preview;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import org.openst.downloader.config.DefaultConfig;

final class PreviewDownload {
  private static final class ClientHolder {
    private static final HttpClient CLIENT = DefaultConfig.httpClientBuilder(30).build();
  }

  private PreviewDownload() {}

  static byte[] download(String url) throws Exception {
    return download(ClientHolder.CLIENT, url);
  }

  static byte[] download(HttpClient client, String url) throws Exception {
    URI uri = URI.create(url);
    if ((!"https".equalsIgnoreCase(uri.getScheme())
        && !"http".equalsIgnoreCase(uri.getScheme())) || uri.getHost() == null
        || uri.getUserInfo() != null) throw new IOException("Invalid image URL");
    HttpRequest request = HttpRequest.newBuilder(uri).GET()
      .header("User-Agent", "OpenST-Downloader")
      .timeout(Duration.ofSeconds(30)).build();
    LimitedBody body = new LimitedBody();
    var response = client.sendAsync(request, info -> {
      if (info.statusCode() != 200) {
        throw new UncheckedIOException(new IOException("Image HTTP " + info.statusCode()));
      }
      if (info.headers().firstValueAsLong("Content-Length").orElse(0)
          > PreviewDecoder.MAX_BYTES) {
        throw new UncheckedIOException(new IOException("Image exceeds byte limit"));
      }
      return body;
    });
    try {
      return response.get(30, TimeUnit.SECONDS).body();
    } finally {
      if (!response.isDone()) response.cancel(true);
      body.cancel();
    }
  }

  private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
    private final CompletableFuture<byte[]> result = new CompletableFuture<>();
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private Flow.Subscription subscription;
    private boolean cancelled;

    @Override
    public CompletionStage<byte[]> getBody() {
      return result;
    }

    @Override
    public synchronized void onSubscribe(Flow.Subscription value) {
      subscription = value;
      if (cancelled) value.cancel();
      else value.request(1);
    }

    @Override
    public synchronized void onNext(List<ByteBuffer> buffers) {
      for (ByteBuffer buffer : buffers) {
        int count = buffer.remaining();
        if ((long) output.size() + count > PreviewDecoder.MAX_BYTES) {
          cancel();
          result.completeExceptionally(new IOException("Image exceeds byte limit"));
          return;
        }
        if (buffer.hasArray()) {
          output.write(buffer.array(), buffer.arrayOffset() + buffer.position(), count);
          buffer.position(buffer.limit());
        } else {
          byte[] chunk = new byte[Math.min(count, 8192)];
          while (buffer.hasRemaining()) {
            int length = Math.min(buffer.remaining(), chunk.length);
            buffer.get(chunk, 0, length);
            output.write(chunk, 0, length);
          }
        }
      }
      subscription.request(1);
    }

    @Override
    public void onError(Throwable error) {
      result.completeExceptionally(error);
    }

    @Override
    public synchronized void onComplete() {
      result.complete(output.toByteArray());
    }

    synchronized void cancel() {
      cancelled = true;
      if (subscription != null) subscription.cancel();
    }
  }
}
