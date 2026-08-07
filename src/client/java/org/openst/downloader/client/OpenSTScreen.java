package org.openst.downloader.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import io.wispforest.owo.config.ui.ConfigScreen;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;

import org.openst.downloader.OpenSTDownloader;
import org.openst.downloader.data.MachineEntry;
import org.openst.downloader.data.TagNode;

public class OpenSTScreen extends Screen {
  private static final int SIDEBAR_W = 160;
  private static final int ITEM_H = 26;

  private final ScreenState state;
  private final DownloadManager downloadManager;

  private EditBox searchField;
  private Button prevBtn, nextBtn, downloadBtn, feedbackBtn, closeBtn, retryBtn, clearTagBtn, settingsBtn;
  private int rightScroll, leftScroll, detailScroll;
  private MachineEntry lastDetail;
  private List<MarkdownRenderer.MdBlock> cachedBlocks;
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
    int btm = height - 26;
    int sx = SIDEBAR_W + 5;
    int rw = width - sx - 5;

    debouncer = Executors.newSingleThreadScheduledExecutor();
    searchField = new EditBox(font, sx, btm, rw - 120, 16, Component.literal(""));
    searchField.setHint(Component.translatable("screen.openst_downloader.search"));
    searchField.setResponder(q -> {
      if (pendingSearch != null) pendingSearch.cancel(false);
      pendingSearch = debouncer.schedule(() ->
        minecraft.execute(() -> { state.filter(q); rightScroll = 0; }),
        300, TimeUnit.MILLISECONDS);
    });
    addRenderableWidget(searchField);

    prevBtn = Button.builder(Component.literal("<"), b -> { state.prevPage(); rightScroll = 0; })
      .pos(width - 55, btm).size(16, 16).build();
    nextBtn = Button.builder(Component.literal(">"), b -> { state.nextPage(); rightScroll = 0; })
      .pos(width - 37, btm).size(16, 16).build();
    addRenderableWidget(prevBtn); addRenderableWidget(nextBtn);

    clearTagBtn = Button.builder(Component.translatable("screen.openst_downloader.clear_filter"), b -> { state.clearTags(); })
      .pos(5, btm).size(60, 16).build();
    clearTagBtn.visible = false;
    addRenderableWidget(clearTagBtn);

    downloadBtn = Button.builder(Component.translatable("screen.openst_downloader.download"), b -> onDownload()).size(0, 20).build();
    downloadBtn.visible = false; addRenderableWidget(downloadBtn);

    feedbackBtn = Button.builder(Component.translatable("screen.openst_downloader.feedback"), b -> onFeedback()).size(0, 20).build();
    feedbackBtn.visible = false; addRenderableWidget(feedbackBtn);

    closeBtn = Button.builder(Component.literal("X"), b -> closeDetail()).size(20, 20).build();
    closeBtn.visible = false; addRenderableWidget(closeBtn);

    retryBtn = Button.builder(Component.translatable("screen.openst_downloader.reload"), b -> {
        MachineEntry e = state.getSelectedEntry(); if (e != null) PreviewLoader.retry(UrlBuilder.buildPreviewUrl(e));
      }).size(50, 20).build();
    retryBtn.visible = false; addRenderableWidget(retryBtn);

    settingsBtn = Button.builder(Component.literal("\u2699"), b -> openSettings())
      .pos(width - 20, 5).size(16, 16).build();
    addRenderableWidget(settingsBtn);
  }

  private void closeDetail() {
    state.setSelectedEntry(null); detailScroll = 0; detailOpen = false;
    cachedBlocks = null;
    downloadBtn.visible = closeBtn.visible = retryBtn.visible = feedbackBtn.visible = false;
  }

  @Override
  public void render(GuiGraphics g, int mx, int my, float d) {
    g.fill(0, 0, width, height, 0xE0101010);
    renderSidebar(g);
    renderRight(g, mx, my);

    boolean inDetail = detailOpen;
    searchField.visible = !inDetail;
    prevBtn.visible = !inDetail;
    nextBtn.visible = !inDetail;
    settingsBtn.visible = !inDetail;
    clearTagBtn.visible = !inDetail && state.hasSelectedTags();
    if (!inDetail) {
      downloadBtn.visible = feedbackBtn.visible = closeBtn.visible = retryBtn.visible = false;
    }

    renderBottomBar(g);
    if (inDetail) renderDetailOverlay(g);
    renderWidgets(g, mx, my, d);
  }

  private void renderWidgets(GuiGraphics g, int mx, int my, float d) {
    searchField.render(g, mx, my, d);
    prevBtn.render(g, mx, my, d);
    nextBtn.render(g, mx, my, d);
    clearTagBtn.render(g, mx, my, d);
    downloadBtn.render(g, mx, my, d);
    feedbackBtn.render(g, mx, my, d);
    closeBtn.render(g, mx, my, d);
    retryBtn.render(g, mx, my, d);
    settingsBtn.render(g, mx, my, d);
  }

  private void renderBottomBar(GuiGraphics g) {
    if (detailOpen) return;
    int barY = height - 28;
    g.fill(0, barY, width, height, 0xCC111111);
    g.fill(0, barY, width, barY + 1, 0x44FFFFFF);
    String s = "Pg " + (state.getCurrentPage() + 1) + "/" + state.getTotalPages()
      + " (" + state.getTotalFiltered() + ")";
    g.drawString(font, s, prevBtn.getX() - font.width(s) - 8, prevBtn.getY() + 3, 0xFFAAAAAA);
  }

  private void renderSidebar(GuiGraphics g) {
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
    int h = 12; if (n.isExpanded()) { h += n.getTags().size() * 12; for (TagNode c : n.getChildren()) h += nodeH(c); }
    return h;
  }

  private void drawNode(GuiGraphics g, TagNode n, int x, int y, int dp, int vh) {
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
      g.drawString(font, trim("  - " + tag, SIDEBAR_W - dp * 8 - 25), x + dp * 8 + 8, clamp(ny, 0, vh),
        sel ? 0xFF00FF00 : 0xFFCCCCCC);
      ny += 12;
    }
    for (TagNode c : n.getChildren()) { drawNode(g, c, x, ny, dp + 1, vh); ny += nodeH(c); }
  }

  private void renderRight(GuiGraphics g, int mx, int my) {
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
    if (items.isEmpty()) { g.drawCenteredString(font, Component.translatable("screen.openst_downloader.no_results"), px + pw / 2, py + ph / 2, 0xFFCCCCCC); return; }
    int ch = items.size() * ITEM_H;
    rightScroll = clamp(rightScroll, 0, Math.max(0, ch - ph));
    g.enableScissor(px, py, px + pw, py + ph);
    for (int i = 0; i < items.size(); i++) {
      int iy = py + i * ITEM_H - rightScroll;
      if (iy + ITEM_H < py || iy > py + ph) continue;
      MachineEntry e = items.get(i);
      if (mx >= px && mx <= px + pw && my >= iy && my <= iy + ITEM_H) g.fill(px, iy, px + pw, iy + ITEM_H, 0x66666666);
      g.drawString(font, trim(e.getName(), pw - 10), px + 5, iy + 2, 0xFFFFFFFF);
      g.drawString(font, trim(e.getAuthor() + "  " + String.join(", ", e.getTags().stream().limit(3).toList()), pw - 10), px + 5, iy + 14, 0xFFCCCCCC);
    }
    g.disableScissor();
  }

  private void renderDetailOverlay(GuiGraphics g) {
    MachineEntry e = state.getSelectedEntry(); if (e == null) return;
    if (e != lastDetail) { lastDetail = e; detailScroll = 0; cachedBlocks = null; PreviewLoader.loadAsync(UrlBuilder.buildPreviewUrl(e), null); }

    g.fill(0, 0, width, height, 0xFF000000);

    int pw = Math.min(340, width - 10), px = (width - pw) / 2, py = 20, ph = height - 40;
    int pad = 8, innerW = pw - pad * 2;
    int btnH = 24, btnY = py + ph - btnH - 4;

    DownloadTask activeDl = findActiveDownload(e);
    boolean hasProgress = activeDl != null
      && activeDl.getState() == DownloadTask.State.DOWNLOADING;

    int contentTop = py + pad;
    int contentBottom = btnY - (hasProgress ? 40 : 4);

    g.fill(px, py, px + pw, py + ph, 0xFF1E1E1E);
    g.fill(px, py, px + pw, py + 1, 0xFFFFAA00);
    closeBtn.setPosition(px + pw - 25, py + 3); closeBtn.visible = true;

    int y = contentTop;

    // 标题
    for (String ln : wrap(e.getName(), innerW)) { y += 12; }
    y += 5;

    // 作者 & 标签
    y += 12;
    for (String ln : wrap(Component.translatable("screen.openst_downloader.tags").getString()
      + ": " + String.join(", ", e.getTags()), innerW)) { y += 12; }
    y += 5;

    // 预览图
    ResourceLocation tex = PreviewLoader.getTexture(UrlBuilder.buildPreviewUrl(e));
    int imgH = 0;
    if (tex != null) {
      retryBtn.visible = false;
      int tw = PreviewLoader.getTextureWidth(tex), th = PreviewLoader.getTextureHeight(tex);
      int mw = Math.min(200, innerW), dw = mw, dh = mw * th / Math.max(1, tw);
      if (dh > 150) { dh = 150; dw = 150 * tw / Math.max(1, th); }
      imgH = dh + 10;
      y += imgH;
    } else {
      y += 22;
    }
    y += 5;

    // 描述
    if (cachedBlocks == null) {
      cachedBlocks = MarkdownRenderer.render(e.getDescription(), font);
      for (MarkdownRenderer.MdBlock block : cachedBlocks) {
        if (block instanceof MarkdownRenderer.MdBlock.ImageBlock img) {
          PreviewLoader.loadAsync(img.url(), null);
        }
      }
    }
    y += calcBlocksHeight(cachedBlocks, innerW);

    // 计算滚动
    int totalH = y - contentTop;
    int visibleH = contentBottom - contentTop;
    int maxScroll = Math.max(0, totalH - visibleH);
    if (detailScroll > maxScroll) detailScroll = maxScroll;
    if (detailScroll < 0) detailScroll = 0;

    // 渲染（带滚动偏移）
    int ry = contentTop - detailScroll;

    g.enableScissor(px + pad, contentTop, px + pw - pad, contentBottom);

    // 标题
    for (String ln : wrap(e.getName(), innerW)) {
      if (ry >= contentTop && ry <= contentBottom) g.drawString(font, ln, px + pad, ry, 0xFF00FF00);
      ry += 12;
    }
    ry += 1; drawDiv(g, px + pad, px + pw - pad, ry); ry += 4;

    // 作者 & 标签
    if (ry >= contentTop && ry <= contentBottom)
      g.drawString(font, Component.translatable("screen.openst_downloader.author").getString()
        + ": " + e.getAuthor(), px + pad, ry, 0xFFAAAAAA);
    ry += 12;
    for (String ln : wrap(Component.translatable("screen.openst_downloader.tags").getString()
      + ": " + String.join(", ", e.getTags()), innerW)) {
      if (ry >= contentTop && ry <= contentBottom) g.drawString(font, ln, px + pad, ry, 0xFFCCCCCC);
      ry += 12;
    }
    ry += 1; drawDiv(g, px + pad, px + pw - pad, ry); ry += 4;

    // 预览图
    ResourceLocation previewTex = PreviewLoader.getTexture(UrlBuilder.buildPreviewUrl(e));
    if (previewTex != null) {
      int tw = PreviewLoader.getTextureWidth(previewTex), th = PreviewLoader.getTextureHeight(previewTex);
      int mw = Math.min(200, innerW), dw = mw, dh = mw * th / Math.max(1, tw);
      if (dh > 150) { dh = 150; dw = 150 * tw / Math.max(1, th); }
      if (ry >= contentTop && ry + dh <= contentBottom) {
        int imgX = px + (pw - dw) / 2;
        g.fill(imgX - 1, ry - 1, imgX + dw + 1, ry + dh + 1, 0xFF444444);
        g.blit(tex, imgX, ry, 0, 0, dw, dh, dw, dh);
      }
      ry += dh + 10;
    } else {
      if (ry >= contentTop && ry <= contentBottom)
        g.drawString(font, Component.translatable("screen.openst_downloader.loading_preview"),
          px + pad, ry, 0xFF888888);
      retryBtn.setPosition(px + (pw - 50) / 2, ry);
      retryBtn.visible = true;
      ry += 22;
    }
    ry += 1; drawDiv(g, px + pad, px + pw - pad, ry); ry += 4;

    // 描述
    ry = renderBlocks(g, cachedBlocks, px, pad, innerW, ry, contentTop, contentBottom);

    g.disableScissor();

    // 滚动条
    if (visibleH > 0 && totalH > visibleH) {
      int bh = Math.max(16, visibleH * visibleH / totalH);
      int bo = maxScroll > 0 ? (int)((long)detailScroll * (visibleH - bh) / maxScroll) : 0;
      g.fill(px + pw - 6, contentTop + bo, px + pw - 4, contentTop + bo + bh, 0x88AAAAAA);
    }

    // 底部按钮（固定）
    int btnW = (innerW - 4) / 2;
    downloadBtn.setPosition(px + pad, btnY);
    downloadBtn.setWidth(btnW);
    downloadBtn.visible = true;

    if (hasProgress) {
      int pct = activeDl.getProgressPercent();
      int barX = px + pad, barY = btnY - 8;
      g.fill(barX, barY, barX + innerW, barY + 3, 0xFF444444);
      g.fill(barX, barY, barX + innerW * pct / 100, barY + 3, 0xFF00AA00);
      String pctText = activeDl.getFilename() + "  " + pct + "%";
      pctText = trim(pctText, innerW);
      g.drawString(font, pctText, px + pad, barY - 12, 0xFFCCCCCC);
      downloadBtn.setMessage(Component.translatable("screen.openst_downloader.downloading"));
      downloadBtn.active = false;
    } else if (activeDl != null && activeDl.getState() == DownloadTask.State.FAILED) {
      String err = activeDl.getErrorMessage();
      String failText = "Failed: " + (err != null ? err : "unknown");
      g.drawString(font, trim(failText, innerW), px + pad, btnY - 14, 0xFFFF5555);
      downloadBtn.setMessage(Component.translatable("screen.openst_downloader.retry"));
      downloadBtn.active = true;
    } else if (activeDl != null && activeDl.getState() == DownloadTask.State.DONE) {
      downloadBtn.setMessage(Component.translatable("screen.openst_downloader.downloaded"));
      downloadBtn.active = false;
    } else {
      downloadBtn.setMessage(Component.translatable("screen.openst_downloader.download"));
      downloadBtn.active = state.isDownloadsAllowed();
    }
    feedbackBtn.setPosition(px + pad + btnW + 4, btnY);
    feedbackBtn.setWidth(btnW);
    feedbackBtn.visible = true;
  }

  private static void drawDiv(GuiGraphics g, int x1, int x2, int y) {
    g.fill(x1, y, x2, y + 1, 0x44FFFFFF);
  }

  private int calcBlocksHeight(List<MarkdownRenderer.MdBlock> blocks, int innerW) {
    int h = 0;
    for (MarkdownRenderer.MdBlock block : blocks) {
      h += switch (block) {
        case MarkdownRenderer.MdBlock.TextBlock t -> font.split(t.component(), innerW).size() * 12;
        case MarkdownRenderer.MdBlock.ImageBlock img -> {
          ResourceLocation tex = PreviewLoader.getTexture(img.url());
          if (tex != null) {
            int tw = PreviewLoader.getTextureWidth(tex);
            int th = PreviewLoader.getTextureHeight(tex);
            int mw = Math.min(innerW, 300), dh = mw * th / Math.max(1, tw);
            if (dh > 200) dh = 200;
            yield dh + 8;
          }
          yield 22;
        }
        case MarkdownRenderer.MdBlock.TableBlock t -> {
          int rows = 1 + t.rows().size();
          yield rows * 12 + 6;
        }
      };
    }
    return h;
  }

  private int renderBlocks(GuiGraphics g, List<MarkdownRenderer.MdBlock> blocks,
      int px, int pad, int innerW, int ry, int contentTop, int contentBottom) {
    for (MarkdownRenderer.MdBlock block : blocks) {
      ry = switch (block) {
        case MarkdownRenderer.MdBlock.TextBlock t -> {
          for (FormattedCharSequence line : font.split(t.component(), innerW)) {
            if (ry >= contentTop && ry <= contentBottom)
              g.drawString(font, line, px + pad, ry, 0xFFCCCCCC);
            ry += 12;
          }
          yield ry;
        }
        case MarkdownRenderer.MdBlock.ImageBlock img -> {
          ResourceLocation tex = PreviewLoader.getTexture(img.url());
          if (tex != null) {
            int tw = PreviewLoader.getTextureWidth(tex);
            int th = PreviewLoader.getTextureHeight(tex);
    int mw = Math.min(innerW, 300), dw = mw, dh = mw * th / Math.max(1, tw);
            if (dh > 200) dh = 200;
            if (ry >= contentTop && ry + dh <= contentBottom) {
              int imgX = px + pad + (innerW - dw) / 2;
              g.fill(imgX - 1, ry - 1, imgX + dw + 1, ry + dh + 1, 0xFF444444);
              g.blit(tex, imgX, ry, 0, 0, dw, dh, dw, dh);
            }
            yield ry + dh + 8;
          }
          if (ry >= contentTop && ry <= contentBottom)
            g.drawString(font, "[Image: " + img.alt() + "]", px + pad, ry, 0xFF888888);
          yield ry + 22;
        }
        case MarkdownRenderer.MdBlock.TableBlock t -> {
          ry = renderTableRow(g, t.header(), t.colWidths(), px + pad, ry,
            contentTop, contentBottom, true);
          if (ry >= contentTop && ry <= contentBottom)
            drawDiv(g, px + pad, px + pad + innerW, ry);
          ry += 4;
          for (List<Component> row : t.rows()) {
            ry = renderTableRow(g, row, t.colWidths(), px + pad, ry,
              contentTop, contentBottom, false);
          }
          yield ry + 4;
        }
      };
    }
    return ry;
  }

  private int renderTableRow(GuiGraphics g, List<Component> cells, int[] colWidths,
      int baseX, int ry, int contentTop, int contentBottom, boolean header) {
    if (ry > contentBottom || ry + 12 < contentTop) return ry + 12;
    int x = baseX;
    for (int c = 0; c < cells.size(); c++) {
      int colW = c < colWidths.length ? colWidths[c] : 80;
      if (ry >= contentTop && ry <= contentBottom)
        g.drawString(font, cells.get(c), x, ry, header ? 0xFF00FF00 : 0xFFCCCCCC);
      x += colW;
    }
    return ry + 12;
  }

  @Override public boolean mouseScrolled(double mx, double my, double sx, double sy) {
    if (detailOpen) { detailScroll = Math.max(0, detailScroll - (int) sy * 20); return true; }
    if (mx < SIDEBAR_W) leftScroll -= (int) sy * 20; else rightScroll -= (int) sy * 20;
    return true;
  }

  @Override public boolean keyPressed(int k, int sc, int m) {
    if (k == 256 && detailOpen) { closeDetail(); return true; }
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
    for (TagNode c : n.getChildren()) { int ch = nodeH(c); if (cy >= y && cy <= y + ch && clickNode(c, y, cy)) return true; y += ch; }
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
    for (TagNode c : n.getChildren()) { int ch = nodeH(c); if (cy >= y && cy <= y + ch && rightClickNode(c, y, cy)) return true; y += ch; }
    return false;
  }

  private void clickSidebar(int cy) { clickNode(state.getTagRoot(), 5, cy); }

  @Override
  public boolean mouseClicked(double mx, double my, int button) {
    if (super.mouseClicked(mx, my, button)) return true;
    if (detailOpen) return false;
    if (button == 1 && mx < SIDEBAR_W) { rightClickSidebar((int) my + leftScroll); return true; }
    if (mx < SIDEBAR_W) { clickSidebar((int) my + leftScroll); return true; }
    if (mx > SIDEBAR_W) { clickItem((int) my); return true; }
    return false;
  }

  private void clickItem(int my) {
    for (int i = 0; i < state.getPageEntries().size(); i++) {
      int iy = 5 + i * ITEM_H - rightScroll;
      if (my >= iy && my <= iy + ITEM_H) { state.setSelectedEntry(state.getPageEntries().get(i)); detailOpen = true; detailScroll = 0; break; }
    }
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
    minecraft.setScreen(new ConfirmScreen(confirmed -> {
      if (confirmed) doDownload(e);
      minecraft.setScreen(this);
    }, Component.translatable("dialog.download.title"), msg,
       Component.translatable("dialog.download.yes"),
       Component.translatable("dialog.download.cancel")));
  }

  private void doDownload(MachineEntry e) {
    DownloadTask t = new DownloadTask(e);
    Path target = downloadManager.getSchematicsDir().resolve(e.getFilename());
    state.addDownload(t);
    downloadManager.startDownload(t, () -> {
      state.requestUiUpdate(() -> {
        if (t.getState() == DownloadTask.State.DONE) {
          minecraft.gui.setOverlayMessage(
            Component.translatable("toast.downloaded", e.getFilename())
              .withStyle(ChatFormatting.GREEN), false);
        } else {
          String err = t.getErrorMessage();
          minecraft.gui.setOverlayMessage(
            Component.translatable("toast.failed",
              err != null ? err : "unknown")
              .withStyle(ChatFormatting.RED), false);
        }
      });
      try { Thread.sleep(3000); } catch (InterruptedException ignored) {}
      state.requestUiUpdate(() -> state.removeDownload(t));
    });
  }

  private DownloadTask findActiveDownload(MachineEntry e) {
    for (DownloadTask t : state.getActiveDownloads())
      if (t.getMachineId().equals(e.getId())) return t;
    return null;
  }

  private void onFeedback() {
    minecraft.setScreen(new ConfirmScreen(
      c -> minecraft.setScreen(this),
      Component.translatable("dialog.feedback.title"),
      Component.translatable("dialog.feedback.text"),
      Component.translatable("dialog.feedback.ok"),
      Component.literal("")));
  }

  private void openSettings() {
    minecraft.setScreen(ConfigScreen.create(OpenSTDownloader.CONFIG, this));
  }

  @Override public void removed() { super.removed(); if (debouncer != null) debouncer.shutdownNow(); PreviewLoader.clearCache(minecraft.getTextureManager()); }

  private String trim(String s, int w) { if (font.width(s) <= w) return s; for (int i = s.length() - 1; i > 0; i--) if (font.width(s.substring(0, i) + "...") <= w) return s.substring(0, i) + "..."; return "..."; }
  private static int clamp(int v, int min, int max) { return Math.max(min, Math.min(max, v)); }
  private List<String> wrap(String s, int w) { List<String> ln = new ArrayList<>(); StringBuilder c = new StringBuilder();
    for (int i = 0; i < s.length(); i++) { char ch = s.charAt(i); if (ch == '\n') { ln.add(c.toString()); c.setLength(0); } else if (font.width(c.toString() + ch) > w && c.length() > 0) { ln.add(c.toString()); c.setLength(0); c.append(ch); } else c.append(ch); }
    if (c.length() > 0) ln.add(c.toString()); if (ln.isEmpty()) ln.add(s); return ln; }

  @Override public boolean isPauseScreen() { return false; }
  @Override public void renderBackground(GuiGraphics guiGraphics, int i, int j, float f) {}
  @Override public void renderBlurredBackground(float f) {}
}
