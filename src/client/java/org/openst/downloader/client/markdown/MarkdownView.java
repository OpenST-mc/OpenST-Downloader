package org.openst.downloader.client.markdown;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import org.openst.downloader.client.platform.PlatformText;
import org.openst.downloader.client.preview.ImageLayout;
import org.openst.downloader.client.preview.PreviewLoader;
import org.openst.downloader.client.platform.PreviewTexture;
import org.openst.downloader.client.platform.UiCanvas;

public final class MarkdownView {
  private static final int LINE_HEIGHT = 12;
  private static final int IMAGE_HEIGHT = 200;

  private final Font font;
  private final List<MarkdownRenderer.MdBlock> blocks;
  private final Map<String, String> imageUrls = new HashMap<>();
  private final List<Element> elements = new ArrayList<>();
  private int width = -1;
  private int height;
  private long imageRevision = -1;

  private sealed interface Element {
    int y();
    int height();
  }

  private record TextLine(FormattedCharSequence text, int x, int y, int width, boolean quote)
      implements Element {
    public int height() { return LINE_HEIGHT; }
  }

  private record Panel(int x, int y, int width, int height, int color) implements Element {
  }

  private record Rule(int x, int y, int width, int height) implements Element {
  }

  private record Picture(String url, String alt, int x, int y, int width, int height,
      PreviewTexture texture, int sourceWidth, int sourceHeight, ImageLayout.Size size)
      implements Element {
  }

  public MarkdownView(Font font, List<MarkdownRenderer.MdBlock> blocks,
      Function<String, String> imageResolver) {
    this.font = font;
    this.blocks = blocks;
    for (var block : blocks) {
      if (block instanceof MarkdownRenderer.MdBlock.ImageBlock image) {
        String url = imageResolver.apply(image.url());
        imageUrls.put(image.url(), url);
      }
    }
  }

  public int height(int contentWidth) {
    layout(Math.max(1, contentWidth));
    return height;
  }

  private void layout(int contentWidth) {
    long revision = PreviewLoader.revision();
    if (width == contentWidth && imageRevision == revision) return;
    width = contentWidth;
    imageRevision = revision;
    elements.clear();
    int y = 0;
    for (var block : blocks) {
      if (block instanceof MarkdownRenderer.MdBlock.TextBlock text) {
        int inset = indent(text.indent()) + (text.quote() ? 6 : 0);
        y = addText(text.component(), inset, Math.max(1, width - inset), y, text.quote());
      } else if (block instanceof MarkdownRenderer.MdBlock.ImageBlock image) {
        int inset = indent(image.indent());
        String url = imageUrls.get(image.url());
        PreviewTexture texture = PreviewLoader.getTexture(url);
        int sourceWidth = texture == null ? 0 : texture.width();
        int sourceHeight = texture == null ? 0 : texture.height();
        ImageLayout.Size size = texture == null ? null
          : ImageLayout.fit(sourceWidth, sourceHeight, Math.max(1, width - inset), IMAGE_HEIGHT);
        elements.add(new Picture(url, image.alt(), inset, y, width - inset, IMAGE_HEIGHT,
          texture, sourceWidth, sourceHeight, size));
        y += IMAGE_HEIGHT + 8;
      } else if (block instanceof MarkdownRenderer.MdBlock.CodeBlock code) {
        y = addCode(code, y);
      } else if (block instanceof MarkdownRenderer.MdBlock.RuleBlock rule) {
        int inset = indent(rule.indent());
        elements.add(new Rule(inset, y + 3, width - inset, 1));
        y += 8;
      } else if (block instanceof MarkdownRenderer.MdBlock.TableBlock table) {
        y = addTable(table, y);
      } else if (block instanceof MarkdownRenderer.MdBlock.GapBlock gap) {
        y += gap.height();
      }
    }
    height = y;
  }

  private int indent(int level) {
    return Math.min(level * 12, Math.max(0, width - 24));
  }

  private int addText(Component component, int x, int lineWidth, int y, boolean quote) {
    List<FormattedCharSequence> lines = font.split(component, lineWidth);
    if (lines.isEmpty()) return y + LINE_HEIGHT;
    for (FormattedCharSequence line : lines) {
      elements.add(new TextLine(line, x, y, font.width(line), quote));
      y += LINE_HEIGHT;
    }
    return y;
  }

  private int addCode(MarkdownRenderer.MdBlock.CodeBlock code, int y) {
    int x = indent(code.indent());
    int startY = y;
    int panelIndex = elements.size();
    elements.add(new Panel(x, y, width - x, 0, 0xFF151515));
    y += 4;
    if (!code.language().isEmpty()) {
      y = addText(Component.literal(code.language()).withStyle(style -> style.withColor(0x888888)),
        x + 4, Math.max(1, width - x - 8), y, false);
    }
    for (String line : code.code().split("\n", -1)) {
      y = addText(Component.literal(line).withStyle(style -> style.withColor(0xFFCC88)),
        x + 4, Math.max(1, width - x - 8), y, false);
    }
    y += 4;
    elements.set(panelIndex, new Panel(x, startY, width - x, y - startY, 0xFF151515));
    return y + 4;
  }

  private int addTable(MarkdownRenderer.MdBlock.TableBlock table, int y) {
    int x = indent(table.indent());
    int columns = table.header().size();
    int[] natural = new int[columns];
    for (int c = 0; c < columns; c++) {
      natural[c] = font.width(table.header().get(c)) + 8;
      for (List<Component> row : table.rows()) {
        natural[c] = Math.max(natural[c], font.width(row.get(c)) + 8);
      }
    }
    int[] widths = columnWidths(natural, width - x);
    y = addTableRow(table.header(), table.alignments(), widths, x, y, true);
    for (List<Component> row : table.rows()) {
      y = addTableRow(row, table.alignments(), widths, x, y, false);
    }
    return y + 6;
  }

  static int[] columnWidths(int[] natural, int available) {
    int count = natural.length;
    if (count == 0) return new int[0];
    int minimum = Math.min(24, Math.max(1, available / count));
    int remaining = Math.max(0, available - minimum * count);
    long weight = 0;
    for (int value : natural) weight += Math.max(1, value - minimum);
    int[] widths = new int[count];
    int used = 0;
    for (int c = 0; c < count; c++) {
      widths[c] = minimum + (int) (remaining * (long) Math.max(1, natural[c] - minimum) / weight);
      used += widths[c];
    }
    widths[count - 1] += Math.max(0, available - used);
    return widths;
  }

  private int addTableRow(List<Component> cells, List<MarkdownRenderer.Alignment> aligns,
      int[] widths, int x, int y, boolean header) {
    var wrapped = new ArrayList<List<FormattedCharSequence>>();
    int rowHeight = LINE_HEIGHT + 4;
    for (int c = 0; c < cells.size(); c++) {
      var lines = font.split(cells.get(c), Math.max(1, widths[c] - 8));
      wrapped.add(lines);
      rowHeight = Math.max(rowHeight, lines.size() * LINE_HEIGHT + 4);
    }
    int rowX = x;
    int rowWidth = width - x;
    elements.add(new Panel(x, y, rowWidth, rowHeight, header ? 0xFF303030 : 0xFF242424));
    for (int c = 0; c < cells.size(); c++) {
      int lineY = y + 2;
      for (var line : wrapped.get(c)) {
        int lineWidth = font.width(line);
        int offset = switch (aligns.get(c)) {
          case LEFT -> 4;
          case CENTER -> (widths[c] - lineWidth) / 2;
          case RIGHT -> widths[c] - lineWidth - 4;
        };
        elements.add(new TextLine(line, x + Math.max(0, offset), lineY, lineWidth, false));
        lineY += LINE_HEIGHT;
      }
      x += widths[c];
    }
    elements.add(new Rule(rowX, y + rowHeight - 1, rowWidth, 1));
    return y + rowHeight;
  }

  public void collectVisibleImages(Set<String> urls, int originY, int top, int bottom) {
    for (Element element : elements) {
      if (element instanceof Picture image && !image.url().isEmpty()
          && ImageLayout.intersects(originY + image.y(), image.height(), top, bottom)) {
        urls.add(image.url());
      }
    }
  }

  public void render(UiCanvas graphics, int x, int originY, int top, int bottom) {
    for (Element element : elements) {
      int y = originY + element.y();
      if (!ImageLayout.intersects(y, element.height(), top, bottom)) continue;
      if (element instanceof TextLine line) {
        if (line.quote()) graphics.fill(x + line.x() - 6, y, x + line.x() - 4,
          y + LINE_HEIGHT, 0xFF777777);
        graphics.drawString(font, line.text(), x + line.x(), y, 0xFFCCCCCC);
      } else if (element instanceof Panel panel) {
        graphics.fill(x + panel.x(), y, x + panel.x() + panel.width(),
          y + panel.height(), panel.color());
      } else if (element instanceof Rule rule) {
        graphics.fill(x + rule.x(), y, x + rule.x() + rule.width(),
          y + rule.height(), 0x44777777);
      } else if (element instanceof Picture picture) {
        renderPicture(graphics, picture, x, y);
      }
    }
  }

  private void renderPicture(UiCanvas graphics, Picture image, int x, int y) {
    if (image.texture() != null) {
      int imageX = x + image.x() + (image.width() - image.size().width()) / 2;
      ImageLayout.draw(graphics, image.texture(), imageX, y, image.size(),
        image.sourceWidth(), image.sourceHeight());
    } else {
      if (!image.url().isEmpty() && !PreviewLoader.isLoading(image.url())
          && !PreviewLoader.hasFailed(image.url()) && !PreviewLoader.hasDeferred(image.url())) {
        PreviewLoader.loadAsync(image.url(), null);
      }
      String key = image.url().isEmpty() ? "screen.openst_downloader.no_preview"
        : PreviewLoader.hasFailed(image.url()) ? "screen.openst_downloader.image_retry"
        : PreviewLoader.hasDeferred(image.url()) ? "screen.openst_downloader.image_deferred"
        : "screen.openst_downloader.loading_preview";
      graphics.drawString(font, Component.translatable(key), x + image.x(), y, 0xFF888888);
      int captionY = y + LINE_HEIGHT;
      for (var line : font.split(Component.literal(image.alt()), Math.max(1, image.width()))) {
        graphics.drawString(font, line, x + image.x(), captionY, 0xFF888888);
        captionY += LINE_HEIGHT;
      }
    }
  }

  public String retryImageAt(double x, double y) {
    for (Element element : elements) {
      if (element instanceof Picture image && x >= image.x() && x < image.x() + image.width()
          && y >= image.y() && y < image.y() + image.height()
          && (PreviewLoader.hasFailed(image.url()) || PreviewLoader.hasDeferred(image.url()))) {
        return image.url();
      }
    }
    return null;
  }

  public Style styleAt(double x, double y) {
    for (Element element : elements) {
      if (element instanceof TextLine line && y >= line.y() && y < line.y() + font.lineHeight
          && x >= line.x() && x < line.x() + line.width()) {
        return PlatformText.styleAt(font, line.text(), (int) x - line.x());
      }
    }
    return null;
  }
}
