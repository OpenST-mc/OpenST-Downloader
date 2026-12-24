package org.openst.downloader.client.platform;

public interface PreviewTexture extends AutoCloseable {
  int width();
  int height();

  @Override
  void close();
}
