package org.openst.downloader.client;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import org.openst.downloader.data.MachineEntry;
import org.openst.downloader.data.TagNode;

public class OpenSTScreen extends Screen {
  private static final int SIDEBAR_W = 160;
  private static final int ITEM_H = 26;

  private final ScreenState state;
  private final DownloadManager downloadManager;

  private EditBox searchField;
  private Button prevBtn, nextBtn, downloadBtn, closeBtn, retryBtn, clearTagBtn;
  private int rightScroll, leftScroll, detailScroll;
  private MachineEntry lastDetail;
  private boolean detailOpen;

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

    searchField = new EditBox(font, sx, btm, rw - 120, 16, Component.literal(""));
    searchField.setHint(Component.literal("Search..."));
    searchField.setResponder(q -> { state.filter(q); rightScroll = 0; });
    addRenderableWidget(searchField);

    prevBtn = Button.builder(Component.literal("<"), b -> { state.prevPage(); rightScroll = 0; })
      .pos(width - 55, btm).size(16, 16).build();
    nextBtn = Button.builder(Component.literal(">"), b -> { state.nextPage(); rightScroll = 0; })
      .pos(width - 37, btm).size(16, 16).build();
    addRenderableWidget(prevBtn); addRenderableWidget(nextBtn);

    clearTagBtn = Button.builder(Component.literal("Clear filter"), b -> { state.clearTags(); })
      .pos(5, btm).size(60, 16).build();
    clearTagBtn.visible = false;
    addRenderableWidget(clearTagBtn);

    downloadBtn = Button.builder(Component.literal("Download"), b -> onDownload()).size(100, 20).build();
    downloadBtn.visible = false; addRenderableWidget(downloadBtn);

    closeBtn = Button.builder(Component.literal("X"), b -> closeDetail()).size(20, 20).build();
    closeBtn.visible = false; addRenderableWidget(closeBtn);

    retryBtn = Button.builder(Component.literal("Reload"), b -> {
        MachineEntry e = state.getSelectedEntry(); if (e != null) PreviewLoader.retry(UrlBuilder.buildPreviewUrl(e));
      }).size(50, 20).build();
    retryBtn.visible = false; addRenderableWidget(retryBtn);
  }

  private void closeDetail() {
    state.setSelectedEntry(null); detailScroll = 0; detailOpen = false;
    downloadBtn.visible = closeBtn.visible = retryBtn.visible = false;
  }

  @Override
  public void render(GuiGraphics g, int mx, int my, float d) {
    g.fill(0, 0, width, height, 0xE0101010);
    renderSidebar(g);
    renderRight(g, mx, my);
    renderBottom(g);
    super.render(g, mx, my, d);
    if (detailOpen) renderDetail(g);
  }

  private void renderSidebar(GuiGraphics g) {
    g.fill(0, 0, SIDEBAR_W, height, 0x66000000);
    int vh = height - 35;
    int ch = nodeH(state.getTagRoot());
    leftScroll = clamp(leftScroll, 0, Math.max(0, ch - vh));
    drawNode(g, state.getTagRoot(), 5, 5 - leftScroll, 0, vh);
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
    g.fill(px, py, px + pw, py + ph, detailOpen ? 0xAA000000 : 0x22000000);
    if (detailOpen) return;

    String tagsSum = state.getTagsSummary();
    if (tagsSum != null) {
      g.fill(px, py, px + pw, py + 16, 0x4400AA00);
      g.drawString(font, tagsSum, px + 5, py + 3, 0xFF00FF00);
      py += 18; ph -= 18;
    }

    List<MachineEntry> items = state.getPageEntries();
    if (items.isEmpty()) { g.drawCenteredString(font, "No results", px + pw / 2, py + ph / 2, 0xFFCCCCCC); return; }
    int ch = items.size() * ITEM_H;
    rightScroll = clamp(rightScroll, 0, Math.max(0, ch - ph));
    for (int i = 0; i < items.size(); i++) {
      int iy = py + i * ITEM_H - rightScroll;
      if (iy + ITEM_H < py || iy > py + ph) continue;
      MachineEntry e = items.get(i);
      if (mx >= px && mx <= px + pw && my >= iy && my <= iy + ITEM_H) g.fill(px, iy, px + pw, iy + ITEM_H, 0x66666666);
      g.drawString(font, trim(e.getName(), pw - 10), px + 5, iy + 2, 0xFFFFFFFF);
      g.drawString(font, trim(e.getAuthor() + "  " + String.join(", ", e.getTags().stream().limit(3).toList()), pw - 10), px + 5, iy + 14, 0xFFCCCCCC);
    }
  }

  private void renderBottom(GuiGraphics g) {
    clearTagBtn.visible = state.hasSelectedTags();
    String s = "Pg " + (state.getCurrentPage() + 1) + "/" + state.getTotalPages() + " (" + state.getTotalFiltered() + ")";
    g.drawString(font, s, prevBtn.getX() - font.width(s) - 8, prevBtn.getY() + 3, 0xFFAAAAAA);
  }

  private void renderDetail(GuiGraphics g) {
    MachineEntry e = state.getSelectedEntry(); if (e == null) return;
    if (e != lastDetail) { lastDetail = e; detailScroll = 0; PreviewLoader.loadAsync(UrlBuilder.buildPreviewUrl(e), null); }
    int pw = 340, px = (width - pw) / 2, py = 20, ph = height - 40;
    g.fill(px, py, px + pw, py + ph, 0xFF1E1E1E); g.fill(px, py, px + pw, py + 1, 0xFFFFAA00);
    closeBtn.setPosition(px + pw - 25, py + 3); closeBtn.visible = true;
    int y = py + 5 - detailScroll;
    for (String ln : wrap(e.getName(), pw - 20)) { g.drawString(font, ln, px + 5, clipY(y, py, ph), 0xFF00FF00); y += 12; }
    y += 2; g.drawString(font, "Author: " + e.getAuthor(), px + 5, clipY(y, py, ph), 0xFFAAAAAA); y += 12;
    for (String ln : wrap("Tags: " + String.join(", ", e.getTags()), pw - 20)) { g.drawString(font, ln, px + 5, clipY(y, py, ph), 0xFFCCCCCC); y += 12; }
    ResourceLocation tex = PreviewLoader.getTexture(UrlBuilder.buildPreviewUrl(e));
    if (tex != null) {
      int tw = PreviewLoader.getTextureWidth(tex), th = PreviewLoader.getTextureHeight(tex);
      int mw = Math.min(200, pw - 20), dw = mw, dh = mw * th / Math.max(1, tw);
      if (dh > 150) { dh = 150; dw = 150 * tw / Math.max(1, th); }
      g.blit(tex, px + (pw - dw) / 2, clipY(y, py, ph), 0, 0, dw, dh, dw, dh); y += dh + 6;
    } else {
      g.drawString(font, "Loading preview...", px + 5, clipY(y, py, ph), 0xFF888888);
      retryBtn.setPosition(px + (pw - 50) / 2, y); retryBtn.visible = true; y += 22;
    }
    y += 4;
    int btm = py + ph - 35;
    for (String ln : wrap(stripMd(e.getDescription()), pw - 20)) {
      int cy = clipY(y, py, ph); if (cy >= py && cy <= btm) g.drawString(font, ln, px + 5, cy, 0xFFCCCCCC); y += 12;
    }
    downloadBtn.setPosition(px + 10, py + ph - 30); downloadBtn.visible = true;
  }

  private int clipY(int y, int top, int h) { return y < top ? -20 : y > top + h - 35 ? 9999 : y; }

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
    DownloadTask t = new DownloadTask(e.getId(), e.getFilename()); state.addDownload(t);
    downloadManager.startDownload(t, () -> { try { Thread.sleep(3000); } catch (InterruptedException ignored) {} state.requestUiUpdate(() -> state.removeDownload(t)); });
  }

  @Override public void removed() { super.removed(); PreviewLoader.clearCache(Minecraft.getInstance().getTextureManager()); }

  private String trim(String s, int w) { if (font.width(s) <= w) return s; for (int i = s.length() - 1; i > 0; i--) if (font.width(s.substring(0, i) + "...") <= w) return s.substring(0, i) + "..."; return "..."; }
  private static int clamp(int v, int min, int max) { return Math.max(min, Math.min(max, v)); }
  private List<String> wrap(String s, int w) { List<String> ln = new ArrayList<>(); StringBuilder c = new StringBuilder();
    for (int i = 0; i < s.length(); i++) { char ch = s.charAt(i); if (ch == '\n') { ln.add(c.toString()); c.setLength(0); } else if (font.width(c.toString() + ch) > w && c.length() > 0) { ln.add(c.toString()); c.setLength(0); c.append(ch); } else c.append(ch); }
    if (c.length() > 0) ln.add(c.toString()); if (ln.isEmpty()) ln.add(s); return ln; }
  private String stripMd(String md) { if (md == null) return ""; return md.replaceAll("###?\\s*", "").replaceAll("\\*\\*(.*?)\\*\\*", "$1").replaceAll("\\*(.*?)\\*", "$1").replaceAll("`(.*?)`", "$1").replaceAll("!?\\[.*?]\\(.*?\\)", "").replaceAll("^[\\s-]*[-*+]\\s", " ").replaceAll("\n{2,}", "\n").trim(); }

  @Override public boolean isPauseScreen() { return false; }
  @Override public void renderBlurredBackground(float f) {}
}
