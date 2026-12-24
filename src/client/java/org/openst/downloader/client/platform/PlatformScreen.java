package org.openst.downloader.client.platform;

//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else if >=1.20 {
import net.minecraft.client.gui.GuiGraphics;
//?} else {
/*import com.mojang.blaze3d.vertex.PoseStack;
*///?}
//? if >=26.3 {
/*import com.mojang.blaze3d.platform.InputConstants;
*///?}
//? if >=1.21.9 {
/*import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
*///?}
//? if <1.19.4 {
/*import net.minecraft.client.gui.components.EditBox;
*///?}
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
//? if >=1.21.11 {
/*import net.minecraft.network.chat.Style;
*///?}

public abstract class PlatformScreen extends Screen {
  private final NativeCanvas canvas = new NativeCanvas(this);
  //? if >=1.21.9 {
  /*private MouseButtonEvent mouseEvent;
  private boolean doubleClick;
  private KeyEvent keyEvent;
  *///?}

  protected PlatformScreen(Component title) {
    super(title);
  }

  //? if >=26.4 {
  /*@Override
  public final void extractRenderState(GuiGraphicsExtractor graphics) {
    canvas.graphics = graphics;
    renderUi(canvas, graphics.mouseX(), graphics.mouseY(), graphics.partialTicks());
  }
  *///?} else if >=26.1 {
  /*@Override
  public final void extractRenderState(GuiGraphicsExtractor graphics, int x, int y, float delta) {
    canvas.graphics = graphics;
    renderUi(canvas, x, y, delta);
  }
  *///?} else if >=1.20 {
  @Override
  public final void render(GuiGraphics graphics, int x, int y, float delta) {
    canvas.graphics = graphics;
    renderUi(canvas, x, y, delta);
  }
  //?} else {
  /*@Override
  public final void render(PoseStack graphics, int x, int y, float delta) {
    canvas.graphics = graphics;
    renderUi(canvas, x, y, delta);
  }
  *///?}

  public void renderUi(UiCanvas graphics, int x, int y, float delta) {
    renderWidgets(graphics, x, y, delta);
  }

  protected final void renderWidgets(UiCanvas graphics, int x, int y, float delta) {
    NativeCanvas nativeCanvas = (NativeCanvas) graphics;
    //? if >=26.4 {
    /*super.extractRenderState(nativeCanvas.graphics);
    *///?} else if >=26.1 {
    /*super.extractRenderState(nativeCanvas.graphics, x, y, delta);
    *///?} else {
    super.render(nativeCanvas.graphics, x, y, delta);
    //?}
  }

  //? if >=1.21.9 {
  /*@Override
  public final boolean mouseClicked(MouseButtonEvent event, boolean repeated) {
    MouseButtonEvent previous = mouseEvent;
    boolean previousDouble = doubleClick;
    mouseEvent = event;
    doubleClick = repeated;
    try {
      return mouseClicked(event.x(), event.y(), legacyButton(event.button()));
    } finally {
      mouseEvent = previous;
      doubleClick = previousDouble;
    }
  }

  public boolean mouseClicked(double x, double y, int button) {
    MouseButtonEvent event = mouseEvent == null
      ? new MouseButtonEvent(x, y, new MouseButtonInfo(nativeButton(button), 0)) : mouseEvent;
    return super.mouseClicked(event, doubleClick);
  }

  @Override
  public final boolean keyPressed(KeyEvent event) {
    KeyEvent previous = keyEvent;
    keyEvent = event;
    try {
      return keyPressed(event.key(), scanCode(event), event.modifiers());
    } finally {
      keyEvent = previous;
    }
  }

  public boolean keyPressed(int key, int scan, int modifiers) {
    return super.keyPressed(keyEvent == null ? keyEvent(key, scan, modifiers) : keyEvent);
  }

  *///?}

  //? if >=26.3 {
  /*private static int legacyButton(int button) {
    if (button == InputConstants.MOUSE_BUTTON_LEFT) return 0;
    if (button == InputConstants.MOUSE_BUTTON_RIGHT) return 1;
    if (button == InputConstants.MOUSE_BUTTON_MIDDLE) return 2;
    return button - InputConstants.MOUSE_BUTTON_4 + 3;
  }

  private static int nativeButton(int button) {
    return switch (button) {
      case 0 -> InputConstants.MOUSE_BUTTON_LEFT;
      case 1 -> InputConstants.MOUSE_BUTTON_RIGHT;
      case 2 -> InputConstants.MOUSE_BUTTON_MIDDLE;
      default -> button - 3 + InputConstants.MOUSE_BUTTON_4;
    };
  }
  *///?} else if >=1.21.9 {
  /*private static int legacyButton(int button) {
    return button;
  }

  private static int nativeButton(int button) {
    return button;
  }
  *///?}

  //? if >=26.3 {
  /*private static int scanCode(KeyEvent event) {
    return event.keycode();
  }

  *///?} else if >=1.21.9 {
  /*private static int scanCode(KeyEvent event) {
    return event.scancode();
  }

  *///?}

  //? if >=26.4 {
  /*private static KeyEvent keyEvent(int key, int scan, int modifiers) {
    return new KeyEvent(key, scan, modifiers, false);
  }
  *///?} else if >=1.21.9 {
  /*private static KeyEvent keyEvent(int key, int scan, int modifiers) {
    return new KeyEvent(key, scan, modifiers);
  }
  *///?}

  //? if <1.20.2 {
  /*@Override
  public final boolean mouseScrolled(double x, double y, double vertical) {
    return mouseScrolled(x, y, 0, vertical);
  }

  public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
    return super.mouseScrolled(x, y, vertical);
  }
  *///?}

  protected final void focusWidget(GuiEventListener widget) {
    //? if >=1.19.4 {
    setInitialFocus(widget);
    //?} else {
    /*if (getFocused() instanceof EditBox previous) previous.setFocus(false);
    setFocused(widget);
    if (widget instanceof EditBox box) box.setFocus(true);
    *///?}
  }

  //? if >=1.21.11 {
  /*public boolean handleComponentClicked(Style style) {
    if (style.getClickEvent() == null) return false;
    defaultHandleClickEvent(style.getClickEvent(), minecraft, this);
    return true;
  }
  *///?}

  // 背景由共享界面绘制，不能让原生版本额外覆盖内容或添加模糊层。
  //? if >=26.4 {
  /*@Override
  public void extractBackground(GuiGraphicsExtractor graphics) {}
  *///?} else if >=26.1 {
  /*@Override
  public void extractBackground(GuiGraphicsExtractor graphics, int x, int y, float delta) {}
  *///?} else if >=1.20.2 {
  @Override
  public void renderBackground(GuiGraphics graphics, int x, int y, float delta) {}
  //?} else if >=1.20 {
  /*@Override
  public void renderBackground(GuiGraphics graphics) {}
  *///?} else {
  /*@Override
  public void renderBackground(PoseStack graphics) {}

  void legacyTooltip(PoseStack graphics, Component text, int x, int y) {
    super.renderTooltip(graphics, text, x, y);
  }
  *///?}

  //? if >=26.1 {
  /*@Override
  public void extractBlurredBackground(GuiGraphicsExtractor graphics) {}
  *///?} else if >=1.21.6 {
  /*@Override
  public void renderBlurredBackground(GuiGraphics graphics) {}
  *///?} else if >=1.21.2 {
  /*@Override
  public void renderBlurredBackground() {}
  *///?} else if >=1.20.5 {
  @Override
  public void renderBlurredBackground(float delta) {}
  //?}
}
