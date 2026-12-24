package org.openst.downloader.client.preview;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.security.cert.Certificate;
import java.util.Arrays;
import java.util.List;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import okhttp3.CertificatePinner;
import okhttp3.OkHttpClient;

final class PinnedImageTls {
  private static final CertificatePinner NO_ADDRESS_PINS = new CertificatePinner.Builder().build();

  private PinnedImageTls() {}

  static OkHttpClient.Builder forHost(OkHttpClient base, String logicalHost) {
    // 尾点只表示 DNS 绝对名，SNI 不允许尾点，但原始主机名的用户验证策略仍须保留。
    String tlsHost = logicalHost.endsWith(".")
      ? logicalHost.substring(0, logicalHost.length() - 1) : logicalHost;
    HostnameVerifier verifier = base.hostnameVerifier();
    CertificatePinner pinner = base.certificatePinner();
    return base.newBuilder()
      .sslSocketFactory(new LogicalHostSocketFactory(base.sslSocketFactory(), tlsHost),
        base.x509TrustManager())
      // 原 pin 在下方按逻辑身份验证，不能再把数值地址的其他服务 pin 套到此域名。
      .certificatePinner(NO_ADDRESS_PINS)
      .hostnameVerifier((address, session) -> {
        if (!verifier.verify(logicalHost, session)) return false;
        try {
          List<Certificate> certificates = Arrays.asList(session.getPeerCertificates());
          pinner.check(logicalHost, certificates);
          // 防止追加 DNS 尾点绕过无尾点域名上已有的 pin。
          if (!tlsHost.equals(logicalHost)) pinner.check(tlsHost, certificates);
          return true;
        } catch (SSLPeerUnverifiedException rejected) {
          return false;
        }
      });
  }

  private static final class LogicalHostSocketFactory extends SSLSocketFactory {
    private final SSLSocketFactory delegate;
    private final String logicalHost;
    private final List<SNIServerName> serverNames;

    private LogicalHostSocketFactory(SSLSocketFactory delegate, String logicalHost) {
      this.delegate = delegate;
      this.logicalHost = logicalHost;
      // 逻辑主机来自已规范化的 URL；IP 字面量不是合法的 host_name SNI。
      boolean literal = logicalHost.indexOf(':') >= 0
        || logicalHost.chars().allMatch(c -> c == '.' || c >= '0' && c <= '9');
      serverNames = literal ? List.of() : List.of(new SNIHostName(logicalHost));
    }

    @Override public String[] getDefaultCipherSuites() {
      return delegate.getDefaultCipherSuites();
    }

    @Override public String[] getSupportedCipherSuites() {
      return delegate.getSupportedCipherSuites();
    }

    @Override public Socket createSocket() throws IOException {
      return configure(delegate.createSocket());
    }

    @Override public Socket createSocket(Socket socket, String host, int port, boolean autoClose)
        throws IOException {
      // 已连接的 socket 保持固定 IP；peerHost 只恢复 TLS 会话的证书身份，不再次解析 DNS。
      return configure(delegate.createSocket(socket, logicalHost, port, autoClose));
    }

    @Override public Socket createSocket(Socket socket, InputStream consumed, boolean autoClose)
        throws IOException {
      return configure(delegate.createSocket(socket, consumed, autoClose));
    }

    @Override public Socket createSocket(String host, int port) throws IOException {
      return configure(delegate.createSocket(host, port));
    }

    @Override public Socket createSocket(String host, int port, InetAddress localHost, int localPort)
        throws IOException {
      return configure(delegate.createSocket(host, port, localHost, localPort));
    }

    @Override public Socket createSocket(InetAddress host, int port) throws IOException {
      return configure(delegate.createSocket(host, port));
    }

    @Override public Socket createSocket(InetAddress host, int port, InetAddress localHost,
                                         int localPort) throws IOException {
      return configure(delegate.createSocket(host, port, localHost, localPort));
    }

    private Socket configure(Socket socket) {
      SSLSocket tls = (SSLSocket) socket;
      SSLParameters parameters = tls.getSSLParameters();
      parameters.setServerNames(serverNames);
      tls.setSSLParameters(parameters);
      return tls;
    }
  }
}
