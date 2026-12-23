package org.openst.downloader.client.preview;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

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

  public static void draw(GuiGraphics graphics, ResourceLocation texture, int x, int y,
      Size size, int sourceWidth, int sourceHeight) {
    graphics.fill(x - 1, y - 1, x + size.width() + 1, y + size.height() + 1, 0xFF444444);
    // 图片使用即时绘制，先提交背景和文字，避免缓冲批次盖住图片。
    graphics.flush();
    RenderSystem.enableBlend();
    RenderSystem.defaultBlendFunc();
    graphics.blit(texture, x, y, size.width(), size.height(), 0.0F, 0.0F,
      sourceWidth, sourceHeight, sourceWidth, sourceHeight);
    RenderSystem.disableBlend();
  }
}
