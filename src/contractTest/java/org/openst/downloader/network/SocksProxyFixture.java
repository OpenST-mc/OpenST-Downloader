package org.openst.downloader.network;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.openst.downloader.util.Threads;

public final class SocksProxyFixture implements AutoCloseable {
  private final ServerSocket server = new ServerSocket();
  private final InetSocketAddress fixedBackend;
  private final List<String> requestedHosts = new ArrayList<>();
  private final List<Socket> sockets = new ArrayList<>();
  private final List<Thread> connections = new ArrayList<>();
  private final AtomicReference<Throwable> failure = new AtomicReference<>();
  private final Thread acceptor;
  private volatile boolean closed;

  public SocksProxyFixture(InetSocketAddress fixedBackend) throws IOException {
    this.fixedBackend = fixedBackend;
    server.bind(new InetSocketAddress("127.0.0.1", 0));
    acceptor = Threads.start("openst-socks-fixture", () -> {
      while (!closed) {
        try {
          Socket socket = server.accept();
          register(socket);
          connections.add(Threads.start("openst-socks-fixture", () -> serve(socket)));
        } catch (IOException problem) {
          if (!closed) {
            failure.compareAndSet(null, problem);
          }
        }
      }
    });
  }

  public int port() {
    return server.getLocalPort();
  }

  public List<String> requestedHosts() {
    synchronized (requestedHosts) {
      return List.copyOf(requestedHosts);
    }
  }

  private void register(Socket socket) throws IOException {
    synchronized (sockets) {
      if (closed) {
        socket.close();
      } else {
        sockets.add(socket);
      }
    }
  }

  private void serve(Socket client) {
    Thread upload = null;
    try (client; Socket backend = new Socket()) {
      register(backend);
      client.setSoTimeout(3000);
      InputStream input = client.getInputStream();
      OutputStream output = client.getOutputStream();
      require(octet(input) == 5, "Expected SOCKS5 greeting");
      int count = octet(input);
      byte[] methods = bytes(input, count);
      boolean noAuthentication = false;
      for (byte method : methods) {
        noAuthentication |= method == 0;
      }
      require(noAuthentication, "Client omitted SOCKS no-authentication method");
      output.write(new byte[] {5, 0});
      output.flush();
      require(octet(input) == 5, "Expected SOCKS5 CONNECT");
      require(octet(input) == 1, "Expected SOCKS CONNECT command");
      require(octet(input) == 0, "Expected reserved zero octet");
      int type = octet(input);
      String host = switch (type) {
        case 1 -> InetAddress.getByAddress(bytes(input, 4)).getHostAddress();
        case 3 -> new String(bytes(input, octet(input)), StandardCharsets.US_ASCII);
        case 4 -> InetAddress.getByAddress(bytes(input, 16)).getHostAddress();
        default -> throw new IOException("Unsupported SOCKS fixture address type");
      };
      octet(input);
      octet(input);
      synchronized (requestedHosts) {
        requestedHosts.add(host);
      }
      // why: 只转发到测试后端，不对客户端传来的公网地址或域名发起真实连接。
      backend.connect(fixedBackend, 1000);
      output.write(new byte[] {5, 0, 0, 1, 127, 0, 0, 1, 0, 0});
      output.flush();
      client.setSoTimeout(0);
      upload = Threads.start("openst-socks-fixture", () -> pipe(client, backend));
      pipe(backend, client);
    } catch (IOException | RuntimeException | AssertionError problem) {
      if (!closed) {
        failure.compareAndSet(null, problem);
      }
    } finally {
      if (upload != null) {
        try {
          upload.join(3000);
          if (upload.isAlive()) {
            failure.compareAndSet(null, new AssertionError("SOCKS fixture upload did not terminate"));
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          failure.compareAndSet(null, interrupted);
        }
      }
    }
  }

  private static void pipe(Socket source, Socket target) {
    try {
      source.getInputStream().transferTo(target.getOutputStream());
      target.shutdownOutput();
    } catch (IOException expected) {
      // why: 取消请求和 TLS 拒绝都会关闭隧道，两端 socket 由 serve 的 owner 统一释放。
    }
  }

  private static int octet(InputStream input) throws IOException {
    int value = input.read();
    if (value == -1) {
      throw new EOFException("SOCKS fixture peer closed during handshake");
    }
    return value;
  }

  private static byte[] bytes(InputStream input, int length) throws IOException {
    byte[] result = input.readNBytes(length);
    if (result.length != length) {
      throw new EOFException("SOCKS fixture peer closed during handshake");
    }
    return result;
  }

  private static void require(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  @Override public void close() throws Exception {
    synchronized (sockets) {
      closed = true;
      server.close();
      for (Socket socket : sockets) {
        socket.close();
      }
    }
    acceptor.join(3000);
    require(!acceptor.isAlive(), "SOCKS fixture acceptor did not terminate");
    for (Thread connection : connections) {
      connection.join(3000);
      require(!connection.isAlive(), "SOCKS fixture connection did not terminate");
    }
    if (failure.get() != null) {
      throw new AssertionError("SOCKS fixture failed", failure.get());
    }
  }
}
