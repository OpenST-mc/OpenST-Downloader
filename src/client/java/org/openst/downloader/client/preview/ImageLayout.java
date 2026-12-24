package org.openst.downloader.client.preview;

import org.openst.downloader.client.platform.PreviewTexture;
import org.openst.downloader.client.platform.UiCanvas;

public final class ImageLayout {
  public record Size(int width, int height) {
  }

  private ImageLayout() {
  }

  public static Size fit(int sourceWidth, int sourceHeight, int maxWidth, int maxHeight) {
    double scale = Math.min(1.0, Math.min((double) maxWidth / sourceWidth,
      (double) maxHeight / sourceHeight));
    return new Size(Math.max(1, (int) Math.round(sourceWidth * scale)),
      Math.max(1, (int) Math.round(sourceHeight * scale)));
  }

  public static boolean intersects(int y, int height, int top, int bottom) {
    return y < bottom && y + height > top;
  }

  public static void draw(UiCanvas graphics, PreviewTexture texture, int x, int y,
      Size size, int sourceWidth, int sourceHeight) {
    graphics.fill(x - 1, y - 1, x + size.width() + 1, y + size.height() + 1, 0xFF444444);
    graphics.image(texture, x, y, size.width(), size.height(), sourceWidth, sourceHeight);
  }
}
