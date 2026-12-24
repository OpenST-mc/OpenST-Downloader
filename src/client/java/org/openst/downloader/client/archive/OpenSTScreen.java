package org.openst.downloader.client.archive;

import org.openst.downloader.client.config.DownloaderSettingsScreen;
import org.openst.downloader.client.download.DownloadManager;
import org.openst.downloader.client.download.DownloadTask;
import org.openst.downloader.client.markdown.MarkdownRenderer;
import org.openst.downloader.client.markdown.MarkdownView;
import org.openst.downloader.client.network.UrlBuilder;
import org.openst.downloader.client.preview.ImageLayout;
import org.openst.downloader.client.preview.PreviewLoader;
import org.openst.downloader.client.platform.PlatformInput;
import org.openst.downloader.client.platform.PlatformScreen;
import org.openst.downloader.client.platform.PlatformText;
import org.openst.downloader.client.platform.PlatformWidgets;
import org.openst.downloader.client.platform.PreviewTexture;
import org.openst.downloader.client.platform.UiCanvas;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;

import org.openst.downloader.client.platform.PlatformClient;
import org.openst.downloader.OpenSTDownloader;
import org.openst.downloader.archive.MachineEntry;
import org.openst.downloader.archive.TagNode;

public class OpenSTScreen extends PlatformScreen {
  private static final int SIDEBAR_W = 160;
  private static final int ITEM_H = 26;

  private final ScreenState state;
  private final DownloadManager downloadManager;
  private final Set<String> visibleImages = new HashSet<>();

  private EditBox searchField;
  private Button prevBtn, nextBtn, downloadBtn, feedbackBtn, closeBtn, retryBtn, clearTagBtn, settingsBtn;
  private int rightScroll, leftScroll, detailScroll;
  private MachineEntry lastDetail;
  private MarkdownView markdownView;
  private String previewUrl = "";
  private PreviewTexture lastPreviewTexture;
  private ImageLayout.Size previewSize;
  private int detailWidth = -1;
  private List<String> titleLines = List.of();
  private List<String> tagLines = List.of();
  private int markdownX, markdownY, viewportTop, viewportBottom;
  private boolean detailOpen;
  private ScheduledExecutorService debouncer;
  private ScheduledFuture<?> pendingSearch;

  public OpenSTScreen(ScreenState state, DownloadManager downloadManager) {
    super(Component.literal("OpenST Downloader"));
    this.state = state;
    this.downloadManager = downloadManager;
    state.getTagRoot().setExpanded(true);
  }

  @Override
  protected void init() {
    // why: 从设置返回时按新目录恢复下载权限，不能沿用启动时的可写性快照。
    state.setDownloadsAllowed(downloadManager.isDirectoryWritable());
    if (debouncer != null) debouncer.shutdownNow();
    markdownView = null;
    detailWidth = -1;
    int btm = height - 26;
    int sx = SIDEBAR_W + 5;
    int rw = width - sx - 5;

    debouncer = Executors.newSingleThreadScheduledExecutor();
    searchField = PlatformWidgets.searchBox(font, sx, btm, rw - 120, 16,
      Component.translatable("screen.openst_downloader.search"));
    searchField.setValue(state.getSearchQuery());
    searchField.setResponder(q -> {
      if (pendingSearch != null) pendingSearch.cancel(false);
      pendingSearch = debouncer.schedule(() ->
        minecraft.execute(() -> { state.filter(q); rightScroll = 0; }),
        300, TimeUnit.MILLISECONDS);
    });
    addRenderableWidget(searchField);

    prevBtn = PlatformWidgets.button(Component.literal("<"), b -> {
      state.prevPage(); rightScroll = 0;
    }).pos(width - 55, btm).size(16, 16).build();
    nextBtn = PlatformWidgets.button(Component.literal(">"), b -> {
      state.nextPage(); rightScroll = 0;
    }).pos(width - 37, btm).size(16, 16).build();
    addRenderableWidget(prevBtn); addRenderableWidget(nextBtn);

    clearTagBtn = PlatformWidgets.button(
      Component.translatable("screen.openst_downloader.clear_filter"), b -> state.clearTags())
      .pos(5, btm).size(60, 16).build();
    PlatformWidgets.visible(clearTagBtn, false);
    addRenderableWidget(clearTagBtn);

    downloadBtn = PlatformWidgets.button(
      Component.translatable("screen.openst_downloader.download"), b -> onDownload())
      .size(0, 20).build();
    PlatformWidgets.visible(downloadBtn, false); addRenderableWidget(downloadBtn);

    feedbackBtn = PlatformWidgets.button(
      Component.translatable("screen.openst_downloader.feedback"), b -> onFeedback())
      .size(0, 20).build();
    PlatformWidgets.visible(feedbackBtn, false); addRenderableWidget(feedbackBtn);

    closeBtn = PlatformWidgets.button(Component.literal("X"), b -> closeDetail())
      .size(20, 20).build();
    PlatformWidgets.visible(closeBtn, false); addRenderableWidget(closeBtn);

    retryBtn = PlatformWidgets.button(
      Component.translatable("screen.openst_downloader.reload"), b -> {
        if (!previewUrl.isEmpty()) PreviewLoader.retry(previewUrl);
      }).size(50, 20).build();
    PlatformWidgets.visible(retryBtn, false); addRenderableWidget(retryBtn);

    settingsBtn = PlatformWidgets.button(Component.literal("\u2699"), b -> openSettings())
      .pos(width - 20, 5).size(16, 16).build();
    addRenderableWidget(settingsBtn);
  }

  private void closeDetail() {
    PreviewLoader.setVisibleUrls(Set.of());
    state.setSelectedEntry(null); detailScroll = 0; detailOpen = false;
    lastDetail = null;
    markdownView = null;
    previewUrl = "";
    hideDetailButtons();
  }

  @Override
  public void renderUi(UiCanvas g, int mx, int my, float d) {
    g.fill(0, 0, width, height, 0xE0101010);
    renderSidebar(g);
    renderRight(g, mx, my);

    boolean inDetail = detailOpen;
    PlatformWidgets.visible(searchField, !inDetail);
    PlatformWidgets.visible(prevBtn, !inDetail);
    PlatformWidgets.visible(nextBtn, !inDetail);
    PlatformWidgets.visible(settingsBtn, !inDetail);
    PlatformWidgets.visible(clearTagBtn, !inDetail && state.hasSelectedTags());
    if (!inDetail) {
      hideDetailButtons();
    }

    renderBottomBar(g);
    if (inDetail) renderDetailOverlay(g);
    renderWidgets(g, mx, my, d);
    Style hovered = markdownStyleAt(mx, my);
    if (hovered != null && hovered.getClickEvent() != null) {
      String target = PlatformText.linkTarget(hovered.getClickEvent());
      if (target != null) g.renderTooltip(font, Component.literal(target), mx, my);
    }
  }

  private void renderBottomBar(UiCanvas g) {
    if (detailOpen) return;
    int barY = height - 28;
    g.fill(0, barY, width, height, 0xCC111111);
    g.fill(0, barY, width, barY + 1, 0x44FFFFFF);
    String s = "Pg " + (state.getCurrentPage() + 1) + "/" + state.getTotalPages()
      + " (" + state.getTotalFiltered() + ")";
    g.drawString(font, s, width - 55 - font.width(s) - 8, height - 23, 0xFFAAAAAA);
  }

  private void renderSidebar(UiCanvas g) {
    if (detailOpen) return;
    g.fill(0, 0, SIDEBAR_W, height - 28, 0x66000000);
    int vh = height - 35;
    int ch = nodeH(state.getTagRoot());
    leftScroll = clamp(leftScroll, 0, Math.max(0, ch + 5 - vh));
    g.enableScissor(0, 0, SIDEBAR_W, height - 28);
    drawNode(g, state.getTagRoot(), 5, 5 - leftScroll, 0, vh);
    g.disableScissor();
  }

  private int nodeH(TagNode n) {
    int h = 12;
    if (n.isExpanded()) {
      h += n.getTags().size() * 12;
      for (TagNode c : n.getChildren()) h += nodeH(c);
    }
    return h;
  }

  private void drawNode(UiCanvas g, TagNode n, int x, int y, int dp, int vh) {
    if (y > vh + 12 || y + 12 < -12) return;
    String pref = "";
    // 有子节点或有标签的节点都显示展开/折叠箭头
    if (dp > 0 && (!n.getChildren().isEmpty() || !n.getTags().isEmpty()))
      pref = (n.isExpanded() ? "v " : "> ");
    String t = pref + n.getName();
    boolean fullSel = state.isNodeFullySelected(n);
    int color = fullSel ? 0xFF00FF00 : dp == 0 ? 0xFFFFFFFF : 0xFFCCCCCC;
    g.drawString(font, trim(t, SIDEBAR_W - dp * 8 - 12), x + dp * 8, clamp(y, 0, vh), color);
    int ny = y + 12; if (!n.isExpanded()) return;
    for (String tag : n.getTags()) {
      if (ny > vh || ny < -12) { ny += 12; continue; }
      boolean sel = state.isTagSelected(tag);
      g.drawString(font, trim("  - " + tag, SIDEBAR_W - dp * 8 - 25),
        x + dp * 8 + 8, clamp(ny, 0, vh), sel ? 0xFF00FF00 : 0xFFCCCCCC);
      ny += 12;
    }
    for (TagNode c : n.getChildren()) { drawNode(g, c, x, ny, dp + 1, vh); ny += nodeH(c); }
  }

  private void renderRight(UiCanvas g, int mx, int my) {
    int px = SIDEBAR_W + 5, pw = width - px - 5, py = 5, ph = height - 33;
    if (detailOpen) return;
    g.fill(px, py, px + pw, py + ph, 0x22000000);

    String tagsSum = state.getTagsSummary();
    if (tagsSum != null) {
      g.fill(px, py, px + pw, py + 16, 0x4400AA00);
      g.drawString(font, tagsSum, px + 5, py + 3, 0xFF00FF00);
      py += 18; ph -= 18;
    }

    List<MachineEntry> items = state.getPageEntries();
    if (items.isEmpty()) {
      g.drawCenteredString(font, Component.translatable("screen.openst_downloader.no_results"),
        px + pw / 2, py + ph / 2, 0xFFCCCCCC);
      return;
    }
    int ch = items.size() * ITEM_H;
    rightScroll = clamp(rightScroll, 0, Math.max(0, ch - ph));
    g.enableScissor(px, py, px + pw, py + ph);
    for (int i = 0; i < items.size(); i++) {
      int iy = py + i * ITEM_H - rightScroll;
      if (iy + ITEM_H < py || iy > py + ph) continue;
      MachineEntry e = items.get(i);
      if (mx >= px && mx <= px + pw && my >= iy && my <= iy + ITEM_H) {
        g.fill(px, iy, px + pw, iy + ITEM_H, 0x66666666);
      }
      g.drawString(font, trim(e.getName(), pw - 10), px + 5, iy + 2, 0xFFFFFFFF);
      g.drawString(font, trim(e.getAuthor() + "  "
        + String.join(", ", e.getTags().stream().limit(3).toList()), pw - 10),
        px + 5, iy + 14, 0xFFCCCCCC);
    }
    g.disableScissor();
  }

  private void prepareDetail(MachineEntry entry, int innerWidth) {
    if (entry != lastDetail || markdownView == null) {
      if (entry != lastDetail) {
        detailScroll = 0;
        PreviewLoader.setVisibleUrls(Set.of());
      }
      lastDetail = entry;
      detailWidth = -1;
      previewUrl = UrlBuilder.buildPreviewUrl(entry);
      markdownView = new MarkdownView(font, MarkdownRenderer.render(entry.getDescription()),
        path -> UrlBuilder.resolveImageUrl(entry, path));
    }
    if (detailWidth != innerWidth) {
      detailWidth = innerWidth;
      previewSize = null;
      titleLines = wrap(entry.getName(), innerWidth);
      tagLines = wrap(Component.translatable("screen.openst_downloader.tags").getString()
        + ": " + String.join(", ", entry.getTags()), innerWidth);
    }
  }

  private void renderDetailOverlay(UiCanvas g) {
    MachineEntry entry = state.getSelectedEntry();
    if (entry == null) return;
    int pw = Math.min(340, width - 10), px = (width - pw) / 2, py = 20, ph = height - 40;
    int pad = 8, innerW = pw - pad * 2, btnY = py + ph - 28;
    prepareDetail(entry, innerW);
    DownloadTask activeDl = findActiveDownload(entry);
    boolean hasProgress = activeDl != null
      && (activeDl.getState() == DownloadTask.State.QUEUED
        || activeDl.getState() == DownloadTask.State.DOWNLOADING
        || activeDl.getState() == DownloadTask.State.VERIFYING);
    viewportTop = py + pad;
    viewportBottom = btnY - (hasProgress ? 40 : 4);
    int previewHeight = previewUrl.isEmpty() ? 17 : 160;
    int headerHeight = titleLines.size() * 12 + 5 + 12 + tagLines.size() * 12 + 5;
    int totalHeight = headerHeight + previewHeight + markdownView.height(innerW);
    int visibleHeight = Math.max(1, viewportBottom - viewportTop);
    int maxScroll = Math.max(0, totalHeight - visibleHeight);
    detailScroll = clamp(detailScroll, 0, maxScroll);
    int previewY = viewportTop - detailScroll + headerHeight;
    markdownX = px + pad;
    markdownY = previewY + previewHeight;
    visibleImages.clear();
    if (!previewUrl.isEmpty()
        && ImageLayout.intersects(previewY, 150, viewportTop, viewportBottom)) {
      visibleImages.add(previewUrl);
    }
    markdownView.collectVisibleImages(visibleImages, markdownY, viewportTop, viewportBottom);
    PreviewLoader.setVisibleUrls(visibleImages);
    // 可见集合改变会撤销旧图片的保护，绘制前刷新可能失效的纹理快照。
    markdownView.height(innerW);

    g.fill(0, 0, width, height, 0xFF000000);
    g.fill(px, py, px + pw, py + ph, 0xFF1E1E1E);
    g.fill(px, py, px + pw, py + 1, 0xFFFFAA00);
    PlatformWidgets.position(closeBtn, px + pw - 25, py + 3);
    PlatformWidgets.visible(closeBtn, true);
    PlatformWidgets.visible(retryBtn, false);
    g.enableScissor(px + pad, viewportTop, px + pw - pad, viewportBottom);
    int y = viewportTop - detailScroll;
    for (String line : titleLines) {
      g.drawString(font, line, px + pad, y, 0xFF00FF00);
      y += 12;
    }
    drawDiv(g, px + pad, px + pw - pad, y + 1);
    y += 5;
    g.drawString(font, Component.translatable("screen.openst_downloader.author").getString()
      + ": " + entry.getAuthor(), px + pad, y, 0xFFAAAAAA);
    y += 12;
    for (String line : tagLines) {
      g.drawString(font, line, px + pad, y, 0xFFCCCCCC);
      y += 12;
    }
    drawDiv(g, px + pad, px + pw - pad, y + 1);
    y += 5;
    renderPreview(g, px + pad, y, innerW);
    markdownView.render(g, markdownX, markdownY, viewportTop, viewportBottom);
    g.disableScissor();

    if (totalHeight > visibleHeight) {
      int barHeight = Math.max(16, visibleHeight * visibleHeight / totalHeight);
      int offset = detailScroll * (visibleHeight - barHeight) / maxScroll;
      g.fill(px + pw - 6, viewportTop + offset,
        px + pw - 4, viewportTop + offset + barHeight, 0x88AAAAAA);
    }

    int btnW = (innerW - 4) / 2;
    PlatformWidgets.position(downloadBtn, px + pad, btnY);
    downloadBtn.setWidth(btnW);
    PlatformWidgets.visible(downloadBtn, true);
    if (hasProgress) {
      int percent = activeDl.getProgressPercent();
      int barX = px + pad, barY = btnY - 8;
      g.fill(barX, barY, barX + innerW, barY + 3, 0xFF444444);
      g.fill(barX, barY, barX + innerW * percent / 100, barY + 3, 0xFF00AA00);
      g.drawString(font, trim(activeDl.getFilename() + "  " + percent + "%", innerW),
        barX, barY - 12, 0xFFCCCCCC);
      String progressKey = switch (activeDl.getState()) {
        case QUEUED -> "screen.openst_downloader.queued";
        case VERIFYING -> "screen.openst_downloader.restoring";
        default -> "screen.openst_downloader.downloading";
      };
      downloadBtn.setMessage(Component.translatable(progressKey));
      downloadBtn.active = false;
    } else if (activeDl != null && activeDl.getState() == DownloadTask.State.FAILED) {
      String error = activeDl.getErrorMessage();
      g.drawString(font, trim("Failed: " + (error == null ? "unknown" : error), innerW),
        px + pad, btnY - 14, 0xFFFF5555);
      downloadBtn.setMessage(Component.translatable("screen.openst_downloader.retry"));
      downloadBtn.active = true;
    } else if (activeDl != null && activeDl.getState() == DownloadTask.State.DONE) {
      downloadBtn.setMessage(Component.translatable("screen.openst_downloader.downloaded"));
      downloadBtn.active = false;
    } else {
      downloadBtn.setMessage(Component.translatable("screen.openst_downloader.download"));
      downloadBtn.active = state.isDownloadsAllowed();
    }
    PlatformWidgets.position(feedbackBtn, px + pad + btnW + 4, btnY);
    feedbackBtn.setWidth(btnW);
    PlatformWidgets.visible(feedbackBtn, true);
  }

  private void renderPreview(UiCanvas graphics, int x, int y, int contentWidth) {
    if (!ImageLayout.intersects(y, 150, viewportTop, viewportBottom)) return;
    PreviewTexture texture = PreviewLoader.getTexture(previewUrl);
    if (texture != null) {
      int sourceWidth = texture.width();
      int sourceHeight = texture.height();
      if (texture != lastPreviewTexture || previewSize == null) {
        lastPreviewTexture = texture;
        previewSize = ImageLayout.fit(sourceWidth, sourceHeight, Math.min(200, contentWidth), 150);
      }
      ImageLayout.draw(graphics, texture, x + (contentWidth - previewSize.width()) / 2, y,
        previewSize, sourceWidth, sourceHeight);
    } else {
      if (!previewUrl.isEmpty() && !PreviewLoader.isLoading(previewUrl)
          && !PreviewLoader.hasFailed(previewUrl) && !PreviewLoader.hasDeferred(previewUrl)) {
        PreviewLoader.loadAsync(previewUrl, null);
      }
      String key = previewUrl.isEmpty() ? "screen.openst_downloader.no_preview"
        : PreviewLoader.hasFailed(previewUrl) ? "screen.openst_downloader.preview_failed"
        : PreviewLoader.hasDeferred(previewUrl) ? "screen.openst_downloader.image_deferred"
        : "screen.openst_downloader.loading_preview";
      graphics.drawString(font, Component.translatable(key), x, y, 0xFF888888);
      if ((PreviewLoader.hasFailed(previewUrl) || PreviewLoader.hasDeferred(previewUrl))
          && y + 18 >= viewportTop && y + 38 <= viewportBottom) {
        PlatformWidgets.position(retryBtn, x + (contentWidth - 50) / 2, y + 18);
        PlatformWidgets.visible(retryBtn, true);
      }
    }
  }

  private Style markdownStyleAt(double x, double y) {
    if (!detailOpen || markdownView == null || y < viewportTop || y >= viewportBottom) return null;
    return markdownView.styleAt(x - markdownX, y - markdownY);
  }

  private static void drawDiv(UiCanvas g, int x1, int x2, int y) {
    g.fill(x1, y, x2, y + 1, 0x44FFFFFF);
  }

  @Override public boolean mouseScrolled(double mx, double my, double sx, double sy) {
    if (detailOpen) {
      detailScroll = Math.max(0, detailScroll - (int) sy * 20);
      return true;
    }
    if (mx < SIDEBAR_W) leftScroll -= (int) sy * 20; else rightScroll -= (int) sy * 20;
    return true;
  }

  @Override public boolean keyPressed(int k, int sc, int m) {
    if (PlatformInput.isEscape(k) && detailOpen) { closeDetail(); return true; }
    return super.keyPressed(k, sc, m);
  }

  private boolean clickNode(TagNode n, int y, int cy) {
    if (cy >= y && cy <= y + 12) {
      // 左键：始终展开/折叠；无子项无标签时作为叶子标签处理
      if (!n.getTags().isEmpty() || !n.getChildren().isEmpty()) n.setExpanded(!n.isExpanded());
      else state.toggleTag(n.getName());
      rightScroll = 0; return true;
    }
    y += 12; if (!n.isExpanded()) return false;
    for (String tag : n.getTags()) {
      if (cy >= y && cy <= y + 12) { state.toggleTag(tag); rightScroll = 0; return true; }
      y += 12;
    }
    for (TagNode c : n.getChildren()) {
      int ch = nodeH(c);
      if (cy >= y && cy <= y + ch && clickNode(c, y, cy)) return true;
      y += ch;
    }
    return false;
  }

  // 右键：批量选中/取消节点所有子标签
  private void rightClickSidebar(int cy) { rightClickNode(state.getTagRoot(), 5, cy); }

  private boolean rightClickNode(TagNode n, int y, int cy) {
    if (cy >= y && cy <= y + 12) {
      if (!n.getTags().isEmpty()) { state.toggleTagNode(n); return true; }
    }
    y += 12; if (!n.isExpanded()) return false;
    for (String tag : n.getTags()) y += 12;
    for (TagNode c : n.getChildren()) {
      int ch = nodeH(c);
      if (cy >= y && cy <= y + ch && rightClickNode(c, y, cy)) return true;
      y += ch;
    }
    return false;
  }

  private void clickSidebar(int cy) { clickNode(state.getTagRoot(), 5, cy); }

  @Override
  public boolean mouseClicked(double mx, double my, int button) {
    if (super.mouseClicked(mx, my, button)) return true;
    if (detailOpen) {
      if (button != 0) return false;
      Style style = markdownStyleAt(mx, my);
      if (style != null && handleComponentClicked(style)) return true;
      if (markdownView != null && my >= viewportTop && my < viewportBottom) {
        String image = markdownView.retryImageAt(mx - markdownX, my - markdownY);
        if (image != null) {
          PreviewLoader.retry(image);
          return true;
        }
      }
      return false;
    }
    if (button == 1 && mx < SIDEBAR_W) {
      rightClickSidebar((int) my + leftScroll);
      return true;
    }
    if (mx < SIDEBAR_W) { clickSidebar((int) my + leftScroll); return true; }
    if (mx > SIDEBAR_W) { clickItem((int) my); return true; }
    return false;
  }

  private void clickItem(int my) {
    for (int i = 0; i < state.getPageEntries().size(); i++) {
      int iy = 5 + i * ITEM_H - rightScroll;
      if (my >= iy && my <= iy + ITEM_H) {
        state.setSelectedEntry(state.getPageEntries().get(i));
        detailOpen = true;
        detailScroll = 0;
        break;
      }
    }
  }

  private void hideDetailButtons() {
    PlatformWidgets.visible(downloadBtn, false);
    PlatformWidgets.visible(feedbackBtn, false);
    PlatformWidgets.visible(closeBtn, false);
    PlatformWidgets.visible(retryBtn, false);
  }

  private void onDownload() {
    MachineEntry e = state.getSelectedEntry(); if (e == null) return;
    Path target = downloadManager.getSchematicsDir().resolve(e.getFilename());
    Component msg;
    if (Files.exists(target)) {
      msg = Component.translatable("dialog.download.overwrite",
        e.getFilename() + "\n" + target);
    } else {
      msg = Component.translatable("dialog.download.confirm",
        target.toAbsolutePath().toString());
    }
    PlatformClient.setScreen(minecraft, new ConfirmScreen(confirmed -> {
      if (confirmed) doDownload(e);
      PlatformClient.setScreen(minecraft, this);
    }, Component.translatable("dialog.download.title"), msg,
       Component.translatable("dialog.download.yes"),
       Component.translatable("dialog.download.cancel")));
  }

  private void doDownload(MachineEntry e) {
    DownloadTask previous = findActiveDownload(e);
    if (previous != null) {
      DownloadTask.State phase = previous.getState();
      if (phase == DownloadTask.State.QUEUED || phase == DownloadTask.State.DOWNLOADING
          || phase == DownloadTask.State.VERIFYING) return;
      state.removeDownload(previous);
    }
    DownloadTask t = new DownloadTask(e);
    state.addDownload(t);
    downloadManager.startDownload(t, () -> {
      state.requestUiUpdate(() -> {
        if (t.getState() == DownloadTask.State.DONE) {
          PlatformClient.overlay(minecraft,
            Component.translatable("toast.downloaded", t.getSavedPath().toString())
              .withStyle(ChatFormatting.GREEN), false);
        } else if (t.getState() != DownloadTask.State.CANCELLED) {
          String err = t.getErrorMessage();
          PlatformClient.overlay(minecraft,
            Component.translatable("toast.failed",
              err != null ? err : "unknown")
              .withStyle(ChatFormatting.RED), false);
        }
      });
      if (t.getState() == DownloadTask.State.CANCELLED) {
        state.requestUiUpdate(() -> state.removeDownload(t));
      } else {
        // 保留完成提示的展示时间，但不能占用受并发上限约束的下载线程。
        CompletableFuture.delayedExecutor(3, TimeUnit.SECONDS)
          .execute(() -> state.requestUiUpdate(() -> state.removeDownload(t)));
      }
    });
  }

  private DownloadTask findActiveDownload(MachineEntry e) {
    for (DownloadTask t : state.getActiveDownloads())
      if (t.getMachineId().equals(e.getId())) return t;
    return null;
  }

  private void onFeedback() {
    PlatformClient.setScreen(minecraft, new ConfirmScreen(
      c -> PlatformClient.setScreen(minecraft, this),
      Component.translatable("dialog.feedback.title"),
      Component.translatable("dialog.feedback.text"),
      Component.translatable("dialog.feedback.ok"),
      Component.literal("")));
  }

  private void openSettings() {
    PlatformClient.setScreen(minecraft, new DownloaderSettingsScreen(this, OpenSTDownloader.CONFIG));
  }

  @Override
  public void removed() {
    super.removed();
    PreviewLoader.setVisibleUrls(Set.of());
    if (pendingSearch != null) pendingSearch.cancel(false);
    if (debouncer != null) debouncer.shutdownNow();
  }

  private String trim(String s, int w) {
    if (font.width(s) <= w) return s;
    for (int i = s.length() - 1; i > 0; i--) {
      if (font.width(s.substring(0, i) + "...") <= w) return s.substring(0, i) + "...";
    }
    return "...";
  }

  private static int clamp(int v, int min, int max) {
    return Math.max(min, Math.min(max, v));
  }

  private List<String> wrap(String s, int w) {
    List<String> ln = new ArrayList<>();
    StringBuilder c = new StringBuilder();
    for (int i = 0; i < s.length(); i++) {
      char ch = s.charAt(i);
      if (ch == '\n') {
        ln.add(c.toString());
        c.setLength(0);
      } else if (font.width(c.toString() + ch) > w && c.length() > 0) {
        ln.add(c.toString());
        c.setLength(0);
        c.append(ch);
      } else {
        c.append(ch);
      }
    }
    if (c.length() > 0) ln.add(c.toString());
    if (ln.isEmpty()) ln.add(s);
    return ln;
  }

  @Override public boolean isPauseScreen() { return false; }
}
