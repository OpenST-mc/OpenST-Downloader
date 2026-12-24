package org.openst.downloader.client.preview;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.openst.downloader.util.Threads;

final class HttpConnectProxyFixture implements AutoCloseable {
  private final ServerSocket listener = new ServerSocket();
  private final InetSocketAddress fixedBackend;
  private final List<String> requestedTargets = new CopyOnWriteArrayList<>();
  private final List<Socket> sockets = new CopyOnWriteArrayList<>();
  private final List<Thread> workers = new CopyOnWriteArrayList<>();
  private final AtomicReference<Throwable> failure = new AtomicReference<>();
  private final Thread acceptor;
  private volatile boolean closed;

  HttpConnectProxyFixture(InetSocketAddress fixedBackend) throws IOException {
    this.fixedBackend = fixedBackend;
    listener.bind(new InetSocketAddress("127.0.0.1", 0));
    acceptor = Threads.start("openst-connect-fixture", () -> {
      while (!closed) {
        try {
          Socket client = listener.accept();
          register(client);
          workers.add(Threads.start("openst-connect-fixture", () -> serve(client)));
        } catch (IOException exception) {
          if (!closed) failure.compareAndSet(null, exception);
          return;
        }
      }
    });
  }

  int port() {
    return listener.getLocalPort();
  }

  List<String> requestedTargets() {
    return List.copyOf(requestedTargets);
  }

  private void register(Socket socket) throws IOException {
    sockets.add(socket);
    if (closed) {
      socket.close();
      throw new IOException("HTTP proxy is closed");
    }
  }

  private void serve(Socket client) {
    try (client; Socket backend = new Socket()) {
      register(backend);
      client.setSoTimeout(5_000);
      String headers = headers(client.getInputStream());
      String[] request = headers.substring(0, headers.indexOf("\r\n")).split(" ");
      if (request.length != 3 || !request[0].equals("CONNECT")
          || !request[2].equals("HTTP/1.1")) {
        throw new IOException("Expected HTTP CONNECT request");
      }
      requestedTargets.add(request[1]);
      // 只把客户端声明的目的地留作断言，夹具绝不连接任何公网地址。
      backend.connect(fixedBackend, 3_000);
      backend.setSoTimeout(5_000);
      client.getOutputStream().write(
        "HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
      client.getOutputStream().flush();
      Thread upstream = Threads.start("openst-connect-fixture", () -> pipe(client, backend));
      workers.add(upstream);
      pipe(backend, client);
    } catch (IOException exception) {
      if (!closed) failure.compareAndSet(null, exception);
    }
  }

  private static String headers(InputStream input) throws IOException {
    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    int suffix = 0;
    byte[] terminator = {'\r', '\n', '\r', '\n'};
    while (buffer.size() < 16_384) {
      int next = input.read();
      if (next == -1) throw new EOFException("Incomplete HTTP CONNECT headers");
      buffer.write(next);
      suffix = next == terminator[suffix] ? suffix + 1 : next == '\r' ? 1 : 0;
      if (suffix == terminator.length) return buffer.toString(StandardCharsets.US_ASCII);
    }
    throw new IOException("Oversized HTTP CONNECT headers");
  }

  private static void pipe(Socket source, Socket target) {
    try {
      source.getInputStream().transferTo(target.getOutputStream());
      target.shutdownOutput();
    } catch (IOException ignored) {
      // TLS 连接关闭会同时终止另一方向的转发，不是代理协议失败。
    }
  }

  @Override public void close() throws Exception {
    closed = true;
    listener.close();
    acceptor.join(5_000);
    if (acceptor.isAlive()) throw new AssertionError("HTTP proxy acceptor did not stop");
    for (Socket socket : sockets) socket.close();
    for (Thread worker : workers) {
      worker.join(5_000);
      if (worker.isAlive()) throw new AssertionError("HTTP proxy tunnel did not stop");
    }
    Throwable problem = failure.get();
    if (problem != null) throw new AssertionError("HTTP CONNECT proxy failed", problem);
  }
}
