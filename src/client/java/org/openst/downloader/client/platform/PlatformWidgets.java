package org.openst.downloader.client.platform;

import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

public final class PlatformWidgets {
  private PlatformWidgets() {}

  public static EditBox searchBox(Font font, int x, int y, int width, int height,
      Component hint) {
    //? if >=1.19.3 {
    EditBox box = new EditBox(font, x, y, width, height, hint);
    box.setHint(hint);
    return box;
    //?} else {
    /*return new LegacySearchBox(font, x, y, width, height, hint);
    *///?}
  }

  //? if <1.19.3 {
  /*private static final class LegacySearchBox extends EditBox {
    private final Font hintFont;
    private final Component hint;

    private LegacySearchBox(Font font, int x, int y, int width, int height, Component hint) {
      super(font, x, y, width, height, hint);
      this.hintFont = font;
      this.hint = hint;
    }

    @Override
    public void renderButton(com.mojang.blaze3d.vertex.PoseStack pose, int mouseX, int mouseY,
        float partialTick) {
      super.renderButton(pose, mouseX, mouseY, partialTick);
      // 只在未输入且未聚焦时绘制，占位文字不会遮挡原生光标或输入内容。
      if (!isVisible() || isFocused() || !getValue().isEmpty()) {
        return;
      }
      int textX = x + 4;
      int textY = y + (height - 8) / 2;
      var clipped = hintFont.substrByWidth(hint, getInnerWidth());
      hintFont.drawShadow(pose, net.minecraft.locale.Language.getInstance().getVisualOrder(clipped),
        textX, textY, 0xE0E0E0);
    }
  }
  *///?}

  public static <T> CycleButton.Builder<T> cycleBuilder(Function<T, Component> label, T initial) {
    //? if >=1.21.11 {
    /*return CycleButton.builder(label, initial);
    *///?} else {
    return CycleButton.builder(label).withInitialValue(initial);
    //?}
  }

  public static CycleButton.Builder<Boolean> booleanBuilder(Component on, Component off,
      boolean initial) {
    //? if >=1.21.11 {
    /*return CycleButton.booleanBuilder(on, off, initial);
    *///?} else {
    return CycleButton.booleanBuilder(on, off).withInitialValue(initial);
    //?}
  }

  public static Builder button(Component message, Consumer<Button> action) {
    return new Builder(message, action);
  }

  public static void visible(AbstractWidget widget, boolean visible) {
    //? if >=26.4 {
    /*widget.setVisible(visible);
    *///?} else {
    widget.visible = visible;
    //?}
  }

  public static void position(AbstractWidget widget, int x, int y) {
    //? if >=1.19.3 {
    widget.setX(x);
    widget.setY(y);
    //?} else {
    /*widget.x = x;
    widget.y = y;
    *///?}
  }

  public static void selectAll(EditBox box) {
    // 光标定位与高亮分离，避免版本间移动光标时自动清空选区。
    box.setCursorPosition(box.getValue().length());
    box.setHighlightPos(0);
  }

  public static final class Builder {
    private final Component message;
    private final Consumer<Button> action;
    private int x;
    private int y;
    private int width = 150;
    private int height = 20;

    private Builder(Component message, Consumer<Button> action) {
      this.message = message;
      this.action = action;
    }

    public Builder pos(int x, int y) {
      this.x = x;
      this.y = y;
      return this;
    }

    public Builder size(int width, int height) {
      this.width = width;
      this.height = height;
      return this;
    }

    public Builder bounds(int x, int y, int width, int height) {
      return pos(x, y).size(width, height);
    }

    public Button build() {
      //? if >=1.19.3 {
      return Button.builder(message, action::accept).bounds(x, y, width, height).build();
      //?} else {
      /*return new Button(x, y, width, height, message, action::accept);
      *///?}
    }
  }
}
