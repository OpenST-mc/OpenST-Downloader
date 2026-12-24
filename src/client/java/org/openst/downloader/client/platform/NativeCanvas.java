package org.openst.downloader.client.platform;

//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else if >=1.20 {
import net.minecraft.client.gui.GuiGraphics;
//?} else {
/*import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.client.renderer.GameRenderer;
*///?}
//? if <1.21.5 {
import com.mojang.blaze3d.systems.RenderSystem;
//?}
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

final class NativeCanvas implements UiCanvas {
  private final PlatformScreen owner;
  //? if >=26.1 {
  /*GuiGraphicsExtractor graphics;
  *///?} else if >=1.20 {
  GuiGraphics graphics;
  //?} else {
  /*PoseStack graphics;
  *///?}

  NativeCanvas(PlatformScreen owner) {
    this.owner = owner;
  }

  @Override
  public void fill(int left, int top, int right, int bottom, int color) {
    //? if >=1.20 {
    graphics.fill(left, top, right, bottom, color);
    //?} else {
    /*GuiComponent.fill(graphics, left, top, right, bottom, color);
    *///?}
  }

  @Override
  public void enableScissor(int left, int top, int right, int bottom) {
    //? if >=1.20 {
    graphics.enableScissor(left, top, right, bottom);
    //?} else {
    /*var window = Minecraft.getInstance().getWindow();
    double scale = window.getGuiScale();
    RenderSystem.enableScissor((int) (left * scale), (int) (window.getHeight() - bottom * scale),
      (int) ((right - left) * scale), (int) ((bottom - top) * scale));
    *///?}
  }

  @Override
  public void disableScissor() {
    //? if >=1.20 {
    graphics.disableScissor();
    //?} else {
    /*RenderSystem.disableScissor();
    *///?}
  }

  @Override
  public void drawString(Font font, String text, int x, int y, int color) {
    //? if >=26.1 {
    /*graphics.text(font, text, x, y, color);
    *///?} else if >=1.20 {
    graphics.drawString(font, text, x, y, color);
    //?} else {
    /*font.drawShadow(graphics, text, x, y, color);
    *///?}
  }

  @Override
  public void drawString(Font font, Component text, int x, int y, int color) {
    //? if >=26.1 {
    /*graphics.text(font, text, x, y, color);
    *///?} else if >=1.20 {
    graphics.drawString(font, text, x, y, color);
    //?} else {
    /*font.drawShadow(graphics, text, x, y, color);
    *///?}
  }

  @Override
  public void drawString(Font font, FormattedCharSequence text, int x, int y, int color) {
    //? if >=26.1 {
    /*graphics.text(font, text, x, y, color);
    *///?} else if >=1.20 {
    graphics.drawString(font, text, x, y, color);
    //?} else {
    /*font.drawShadow(graphics, text, x, y, color);
    *///?}
  }

  @Override
  public void drawCenteredString(Font font, Component text, int x, int y, int color) {
    drawString(font, text, x - font.width(text) / 2, y, color);
  }

  @Override
  public void drawWordWrap(Font font, Component text, int x, int y, int width, int color) {
    //? if >=26.1 {
    /*graphics.textWithWordWrap(font, text, x, y, width, color);
    *///?} else if >=1.20 {
    graphics.drawWordWrap(font, text, x, y, width, color);
    //?} else if >=1.19.4 {
    /*font.drawWordWrap(graphics, text, x, y, width, color);
    *///?} else {
    /*font.drawWordWrap(text, x, y, width, color);
    *///?}
  }

  @Override
  public void renderTooltip(Font font, Component text, int x, int y) {
    //? if >=1.21.6 {
    /*graphics.setTooltipForNextFrame(font, text, x, y);
    *///?} else if >=1.20 {
    graphics.renderTooltip(font, text, x, y);
    //?} else {
    /*owner.legacyTooltip(graphics, text, x, y);
    *///?}
  }

  @Override
  public void image(PreviewTexture texture, int x, int y, int width, int height,
      int sourceWidth, int sourceHeight) {
    //? if >=1.21.6 {
    /*// 声明式 GUI 会重排不同管线，图片和背景必须分层才不会互相遮挡。
    graphics.nextStratum();
    graphics.blit(PlatformTextures.id(texture), x, y, x + width, y + height,
      0.0F, 1.0F, 0.0F, 1.0F);
    graphics.nextStratum();
    *///?} else {
    // 图片使用即时绘制，先提交背景和文字，避免缓冲批次盖住图片。
    //? if >=1.20 {
    graphics.flush();
    //?}
    //? if <1.21.5 {
    RenderSystem.enableBlend();
    RenderSystem.defaultBlendFunc();
    //?}
    //? if >=1.21.2 {
    /*graphics.blit(net.minecraft.client.renderer.RenderType::guiTextured,
      PlatformTextures.id(texture), x, y, 0.0F, 0.0F, width, height,
      sourceWidth, sourceHeight, sourceWidth, sourceHeight);
    *///?} else if >=1.20 {
    graphics.blit(PlatformTextures.id(texture), x, y, width, height, 0.0F, 0.0F,
      sourceWidth, sourceHeight, sourceWidth, sourceHeight);
    //?} else {
    /*RenderSystem.setShader(GameRenderer::getPositionTexShader);
    RenderSystem.setShaderTexture(0, PlatformTextures.id(texture));
    GuiComponent.blit(graphics, x, y, width, height, 0.0F, 0.0F,
      sourceWidth, sourceHeight, sourceWidth, sourceHeight);
    *///?}
    //? if <1.21.5 {
    RenderSystem.disableBlend();
    //?}
    //?}
  }
}
