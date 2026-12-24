package org.openst.downloader.client.platform;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

public interface UiCanvas {
  void fill(int left, int top, int right, int bottom, int color);
  void enableScissor(int left, int top, int right, int bottom);
  void disableScissor();
  void drawString(Font font, String text, int x, int y, int color);
  void drawString(Font font, Component text, int x, int y, int color);
  void drawString(Font font, FormattedCharSequence text, int x, int y, int color);
  void drawCenteredString(Font font, Component text, int x, int y, int color);
  void drawWordWrap(Font font, Component text, int x, int y, int width, int color);
  void renderTooltip(Font font, Component text, int x, int y);
  void image(PreviewTexture texture, int x, int y, int width, int height,
    int sourceWidth, int sourceHeight);
}
