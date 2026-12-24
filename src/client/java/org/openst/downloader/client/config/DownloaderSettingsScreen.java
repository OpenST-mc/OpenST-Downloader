package org.openst.downloader.client.config;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.util.function.Consumer;

import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import org.openst.downloader.client.platform.PlatformScreen;
import org.openst.downloader.client.platform.PlatformWidgets;
import org.openst.downloader.client.platform.UiCanvas;
import org.openst.downloader.client.platform.PlatformClient;
import org.openst.downloader.config.DownloaderConfig;
import org.openst.downloader.config.DownloaderConfig.Values;

public final class DownloaderSettingsScreen extends PlatformScreen {
  private static final String OPTION = "text.config.openst-downloader.option.";
  private static final String SETTINGS = "screen.openst_downloader.settings.";
  private static final String[] FIELDS = {
    "requestTimeout", "useCdn", "customDownloadBase", "downloadPath",
    "proxyEnabled", "proxyType", "proxyHost", "proxyPort"
  };

  private final Screen parent;
  private final DownloaderConfig config;
  private final Component[] labels = new Component[FIELDS.length];
  private final Component[] explanations = new Component[FIELDS.length];
  private String requestTimeout, customDownloadBase, downloadPath;
  private String proxyType, proxyHost, proxyPort;
  private boolean useCdn, proxyEnabled;
  private Component error;
  private EditBox timeoutBox, pathBox, portBox;
  private int left, formWidth, labelWidth, top;

  public DownloaderSettingsScreen(Screen parent, DownloaderConfig config) {
    super(Component.translatable("text.config.openst-downloader.title"));
    this.parent = parent;
    this.config = config;
    for (int row = 0; row < FIELDS.length; row++) {
      labels[row] = Component.translatable(OPTION + FIELDS[row]);
      explanations[row] = labels[row].copy().append("\n")
        .append(Component.translatable(OPTION + FIELDS[row] + ".tooltip"));
    }
    setDraft(config.values());
  }

  private void setDraft(Values values) {
    requestTimeout = Integer.toString(values.requestTimeout());
    useCdn = values.useCdn();
    customDownloadBase = values.customDownloadBase();
    downloadPath = values.downloadPath();
    proxyEnabled = values.proxyEnabled();
    proxyType = values.proxyType();
    proxyHost = values.proxyHost();
    proxyPort = Integer.toString(values.proxyPort());
  }

  @Override
  protected void init() {
    formWidth = Math.min(540, width - 20);
    left = (width - formWidth) / 2;
    labelWidth = Math.min(180, (formWidth - 8) / 2);
    top = Math.max(20, (height - 240) / 2 + 20);

    // 草稿独立于控件保存，窗口缩放重建时也不丢失尚未通过校验的文本。
    timeoutBox = text(0, requestTimeout, value -> requestTimeout = value);
    toggle(1, useCdn, value -> useCdn = value);
    text(2, customDownloadBase, value -> customDownloadBase = value);
    pathBox = text(3, downloadPath, value -> downloadPath = value);
    toggle(4, proxyEnabled, value -> proxyEnabled = value);
    // 旧配置的未知代理类型仍按 HTTP 使用；未操作此控件时保留原始值。
    addRenderableWidget(PlatformWidgets.<String>cycleBuilder(Component::literal,
        "SOCKS".equalsIgnoreCase(proxyType) ? "SOCKS" : "HTTP")
      .withValues("HTTP", "SOCKS")
      .displayOnlyValue()
      .create(inputX(), rowY(5), inputWidth(), 20, explanation(5),
        (button, value) -> proxyType = value));
    text(6, proxyHost, value -> proxyHost = value);
    portBox = text(7, proxyPort, value -> proxyPort = value);

    int buttonWidth = (formWidth - 8) / 3;
    int buttonY = top + 194;
    addRenderableWidget(PlatformWidgets.button(Component.translatable(SETTINGS + "save"), b -> save())
      .bounds(left, buttonY, buttonWidth, 20).build());
    addRenderableWidget(PlatformWidgets.button(Component.translatable("gui.cancel"), b -> onClose())
      .bounds(left + buttonWidth + 4, buttonY, buttonWidth, 20).build());
    addRenderableWidget(PlatformWidgets.button(Component.translatable(SETTINGS + "defaults"), b -> {
      setDraft(DownloaderConfig.defaults());
      error = null;
      rebuildWidgets();
    }).bounds(left + 2 * (buttonWidth + 4), buttonY, buttonWidth, 20).build());
  }

  private EditBox text(int row, String value, Consumer<String> responder) {
    EditBox box = new EditBox(font, inputX(), rowY(row), inputWidth(), 20, explanation(row));
    // 原有长地址和路径不能被 EditBox 默认的 32 字符上限静默截断。
    box.setMaxLength(Integer.MAX_VALUE);
    box.setValue(value);
    box.setResponder(responder);
    return addRenderableWidget(box);
  }

  private CycleButton<Boolean> toggle(int row, boolean value, Consumer<Boolean> responder) {
    return addRenderableWidget(PlatformWidgets.booleanBuilder(
        Component.translatable("text.config.openst-downloader.boolean.true"),
        Component.translatable("text.config.openst-downloader.boolean.false"), value)
      .displayOnlyValue()
      .create(inputX(), rowY(row), inputWidth(), 20, explanation(row),
        (button, next) -> responder.accept(next)));
  }

  private int inputX() {
    return left + labelWidth + 8;
  }

  private int inputWidth() {
    return formWidth - labelWidth - 8;
  }

  private int rowY(int row) {
    return top + row * 20;
  }

  private Component label(int row) {
    return labels[row];
  }

  private Component explanation(int row) {
    return explanations[row];
  }

  private Integer number(EditBox box, String field, int maximum) {
    try {
      int value = Integer.parseInt(box.getValue().strip());
      if (value >= 1 && value <= maximum) return value;
    } catch (NumberFormatException ignored) {
      // 保留输入并指向具体字段，让用户直接修正而不是丢弃整个草稿。
    }
    fieldError(box, field);
    return null;
  }

  private void fieldError(EditBox box, String field) {
    error = Component.translatable(SETTINGS + "error." + field);
    focusWidget(box);
    PlatformWidgets.selectAll(box);
    triggerImmediateNarration(false);
  }

  private void save() {
    Integer timeout = number(timeoutBox, "requestTimeout", 600);
    if (timeout == null) return;
    Integer port = number(portBox, "proxyPort", 65535);
    if (port == null) return;
    try {
      config.save(new Values(timeout, useCdn, customDownloadBase, downloadPath,
        proxyEnabled, proxyType, proxyHost, port));
      onClose();
    } catch (InvalidPathException exception) {
      fieldError(pathBox, "downloadPath");
    } catch (IOException exception) {
      error = Component.translatable(SETTINGS + "error.save");
      triggerImmediateNarration(false);
    }
  }

  @Override
  public Component getNarrationMessage() {
    Component message = title.copy().append(". ")
      .append(Component.translatable(SETTINGS + "restart"));
    return error == null ? message : message.copy().append(". ").append(error);
  }

  @Override
  public void onClose() {
    PlatformClient.setScreen(minecraft, parent);
  }

  @Override
  public void renderUi(UiCanvas graphics, int mouseX, int mouseY, float delta) {
    super.renderUi(graphics, mouseX, mouseY, delta);
    graphics.drawCenteredString(font, title, width / 2, top - 14, 0xFFFFFFFF);
    int hoveredRow = -1;
    for (int row = 0; row < FIELDS.length; row++) {
      String text = label(row).getString();
      if (font.width(text) > labelWidth) {
        text = font.plainSubstrByWidth(text, labelWidth - font.width("...")) + "...";
      }
      graphics.drawString(font, text, left, rowY(row) + 6, 0xFFFFFFFF);
      if (mouseX >= left && mouseX < left + formWidth
          && mouseY >= rowY(row) && mouseY < rowY(row) + 20) {
        hoveredRow = row;
      }
    }
    graphics.drawWordWrap(font, Component.translatable(SETTINGS + "restart"),
      left, top + 162, formWidth, 0xFFCCCCCC);
    if (error != null) {
      graphics.drawString(font, error, left, top + 183, 0xFFFF7777);
    }
    if (hoveredRow >= 0) {
      graphics.renderTooltip(font, explanation(hoveredRow), mouseX, mouseY);
    }
  }
}
