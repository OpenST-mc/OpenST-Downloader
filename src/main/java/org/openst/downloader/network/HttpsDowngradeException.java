package org.openst.downloader.network;

import java.net.ProtocolException;

public final class HttpsDowngradeException extends ProtocolException {
  public HttpsDowngradeException() {
    super("Refusing HTTPS to HTTP redirect");
  }
}
