package org.openst.downloader.client.markdown;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import org.commonmark.ext.gfm.strikethrough.Strikethrough;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableHead;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemMarker;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.Code;
import org.commonmark.node.Emphasis;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.LinkReferenceDefinition;
import org.commonmark.node.ListBlock;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;
import org.commonmark.node.ThematicBreak;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.openst.downloader.client.platform.PlatformText;

public final class MarkdownRenderer {
  // 解析器可跨调用复用，源位置用于保留未知语法及不安全地址的原文。
  private static final Parser PARSER = Parser.builder()
    .extensions(List.of(TablesExtension.create(), StrikethroughExtension.create(),
      TaskListItemsExtension.create()))
    .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
    .build();

  private MarkdownRenderer() {
  }

  public enum Alignment {
    LEFT, CENTER, RIGHT
  }

  public sealed interface MdBlock {
    record TextBlock(Component component, int indent, boolean quote) implements MdBlock {
    }

    record ImageBlock(String url, String alt, int indent) implements MdBlock {
    }

    record CodeBlock(String code, String language, int indent) implements MdBlock {
    }

    record RuleBlock(int indent) implements MdBlock {
    }

    record TableBlock(List<Component> header, List<List<Component>> rows,
                      List<Alignment> alignments, int indent) implements MdBlock {
    }

    record GapBlock(int height) implements MdBlock {
    }
  }

  public static List<MdBlock> render(String md) {
    if (md == null || md.isBlank()) {
      return List.of();
    }
    return new Renderer(md).render(PARSER.parse(md));
  }

  private record BlockWork(Node node, int indent, boolean quote, String prefix,
                           boolean gapBefore) {
  }

  private record InlineWork(Node node, Style style) {
  }

  private static final class Renderer {
    private final String source;
    private final List<MdBlock> blocks = new ArrayList<>();
    private final Deque<BlockWork> pending = new ArrayDeque<>();

    private Renderer(String source) {
      this.source = source;
    }

    private List<MdBlock> render(Node document) {
      pushBlocks(document, 0, false, "", true);
      while (!pending.isEmpty()) {
        BlockWork work = pending.pop();
        renderBlock(work);
      }
      if (!blocks.isEmpty() && blocks.get(blocks.size() - 1) instanceof MdBlock.GapBlock) {
        blocks.remove(blocks.size() - 1);
      }
      return blocks;
    }

    private void renderBlock(BlockWork work) {
      Node node = work.node();
      int indent = work.indent();
      boolean quote = work.quote();
      if (work.gapBefore()) {
        gap();
      }
      if (!work.prefix().isEmpty() && !(node instanceof Paragraph)
          && !(node instanceof Heading) && !(node instanceof ListItem)) {
        blocks.add(new MdBlock.TextBlock(Component.literal(work.prefix()), indent, quote));
      }
      if (node instanceof Paragraph paragraph) {
        paragraph(paragraph, work, Style.EMPTY);
      } else if (node instanceof Heading heading) {
        paragraph(heading, work, headingStyle(heading.getLevel()));
      } else if (node instanceof BlockQuote blockQuote) {
        pushBlocks(blockQuote, indent + 1, true, "", true);
      } else if (node instanceof ListBlock list) {
        pushList(list, indent, quote);
      } else if (node instanceof ListItem item) {
        boolean tight = ((ListBlock) item.getParent()).isTight();
        String prefix = listPrefix(item, work.prefix());
        if (firstContent(item) == null) {
          blocks.add(new MdBlock.TextBlock(Component.literal(prefix), indent, quote));
        } else {
          pushBlocks(item, indent, quote, prefix, !tight);
        }
      } else if (node instanceof FencedCodeBlock code) {
        blocks.add(new MdBlock.CodeBlock(code.getLiteral(), language(code.getInfo()), indent));
      } else if (node instanceof IndentedCodeBlock code) {
        blocks.add(new MdBlock.CodeBlock(code.getLiteral(), "", indent));
      } else if (node instanceof ThematicBreak) {
        blocks.add(new MdBlock.RuleBlock(indent));
      } else if (node instanceof org.commonmark.ext.gfm.tables.TableBlock table) {
        table(table, indent);
      } else if (node instanceof HtmlBlock html) {
        InlineOutput output = new InlineOutput(indent, quote, true);
        html(html.getLiteral(), Style.EMPTY, output, true);
        output.flush();
      } else {
        blocks.add(new MdBlock.TextBlock(Component.literal(original(node)), indent, quote));
      }
    }

    private void paragraph(Node paragraph, BlockWork work, Style style) {
      InlineOutput output = new InlineOutput(work.indent(), work.quote(), true);
      output.append(work.prefix(), Style.EMPTY);
      inlineChildren(paragraph, style, output);
      output.flush();
    }

    private void pushBlocks(Node parent, int indent, boolean quote, String prefix,
                            boolean separate) {
      Node first = firstContent(parent);
      for (Node node = parent.getLastChild(); node != null; node = node.getPrevious()) {
        if (isMetadata(node)) {
          continue;
        }
        pending.push(new BlockWork(node, indent, quote, node == first ? prefix : "",
          separate && node != first));
      }
    }

    private void pushList(ListBlock list, int indent, boolean quote) {
      int number = 0;
      if (list instanceof OrderedList ordered) {
        number = ordered.getMarkerStartNumber();
        for (Node item = list.getFirstChild(); item != null; item = item.getNext()) {
          number++;
        }
        number--;
      }
      for (Node item = list.getLastChild(); item != null; item = item.getPrevious()) {
        String prefix = list instanceof OrderedList ? number-- + ". " : "• ";
        pending.push(new BlockWork(item, indent + 1, quote, prefix,
          !list.isTight() && item != list.getFirstChild()));
      }
    }

    private String listPrefix(ListItem item, String prefix) {
      if (item.getFirstChild() instanceof TaskListItemMarker marker) {
        return prefix + (marker.isChecked() ? "☑ " : "☐ ");
      }
      return prefix;
    }

    private static Node firstContent(Node parent) {
      Node node = parent.getFirstChild();
      while (node != null && isMetadata(node)) {
        node = node.getNext();
      }
      return node;
    }

    private static boolean isMetadata(Node node) {
      // 引用定义和任务标记已由链接节点及列表前缀表达，不重复显示。
      return node instanceof LinkReferenceDefinition || node instanceof TaskListItemMarker;
    }

    private void gap() {
      if (!blocks.isEmpty() && !(blocks.get(blocks.size() - 1) instanceof MdBlock.GapBlock)) {
        blocks.add(new MdBlock.GapBlock(4));
      }
    }

    private void table(org.commonmark.ext.gfm.tables.TableBlock table, int indent) {
      List<Component> header = new ArrayList<>();
      List<List<Component>> rows = new ArrayList<>();
      List<Alignment> alignments = new ArrayList<>();
      for (Node section = table.getFirstChild(); section != null; section = section.getNext()) {
        for (Node node = section.getFirstChild(); node != null; node = node.getNext()) {
          TableRow row = (TableRow) node;
          List<Component> cells = new ArrayList<>();
          for (Node child = row.getFirstChild(); child != null; child = child.getNext()) {
            TableCell cell = (TableCell) child;
            InlineOutput output = new InlineOutput(indent, false, false);
            inlineChildren(cell, cell.isHeader() ? Style.EMPTY.withBold(true) : Style.EMPTY,
              output);
            cells.add(output.text);
            if (section instanceof TableHead) {
              alignments.add(cell.getAlignment() == null ? Alignment.LEFT
                : Alignment.valueOf(cell.getAlignment().name()));
            }
          }
          if (section instanceof TableHead) {
            header.addAll(cells);
          } else {
            rows.add(cells);
          }
        }
      }
      blocks.add(new MdBlock.TableBlock(header, rows, alignments, indent));
    }

    private void inlineChildren(Node parent, Style initialStyle, InlineOutput output) {
      Deque<InlineWork> inlines = new ArrayDeque<>();
      pushInlines(inlines, parent, initialStyle);
      while (!inlines.isEmpty()) {
        InlineWork work = inlines.pop();
        Node node = work.node();
        Style style = work.style();
        if (node instanceof Text text) {
          output.append(text.getLiteral(), style);
        } else if (node instanceof Code code) {
          output.append(code.getLiteral(), style.withColor(0xFFAA00));
        } else if (node instanceof SoftLineBreak) {
          output.append(" ", style);
        } else if (node instanceof HardLineBreak) {
          output.append("\n", style);
        } else if (node instanceof StrongEmphasis strong) {
          pushInlines(inlines, strong, style.withBold(true));
        } else if (node instanceof Emphasis emphasis) {
          pushInlines(inlines, emphasis, style.withItalic(true));
        } else if (node instanceof Strikethrough strike) {
          pushInlines(inlines, strike, style.withStrikethrough(true));
        } else if (node instanceof Link link) {
          if (safeUrl(link.getDestination(), false)) {
            Style linked = style.withColor(0x5555FF).withUnderlined(true)
              .withClickEvent(PlatformText.openUrl(link.getDestination()));
            pushInlines(inlines, link, linked);
          } else {
            output.append(original(link), style.withClickEvent(null));
          }
        } else if (node instanceof Image image) {
          if (output.images && safeUrl(image.getDestination(), true)) {
            output.flush();
            blocks.add(new MdBlock.ImageBlock(image.getDestination(), plainText(image),
              output.indent));
          } else {
            // 表格单元格无法承载独立图片块，因此保留原始图片语法。
            output.append(original(image), style.withClickEvent(null));
          }
        } else if (node instanceof HtmlInline html) {
          html(html.getLiteral(), style, output, false);
        } else {
          output.append(original(node), style);
        }
      }
    }

    private void html(String literal, Style style, InlineOutput output, boolean block) {
      String rawTag = rawHtmlTag(literal);
      if (!block && (!output.rawHtml.isEmpty() || !rawTag.isEmpty())) {
        if (output.rawHtml.isEmpty() && !literal.startsWith("</")) output.rawHtml = rawTag;
        else if (literal.startsWith("</") && rawTag.equals(output.rawHtml)) output.rawHtml = "";
        output.append(literal, style);
        return;
      }
      if (!output.images) {
        output.append(literal, style);
        return;
      }
      int[] cursor = {0};
      var callback = new HTMLEditorKit.ParserCallback() {
        @Override public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attributes,
            int position) {
          Object source = attributes.getAttribute(HTML.Attribute.SRC);
          if (tag != HTML.Tag.IMG || !(source instanceof String url) || !safeUrl(url, true)) {
            return;
          }
          int end = htmlTagEnd(literal, position);
          if (end < 0) return;
          String before = literal.substring(cursor[0], position);
          if (!block || !before.isBlank()) output.append(before, style);
          output.flush();
          Object alt = attributes.getAttribute(HTML.Attribute.ALT);
          blocks.add(new MdBlock.ImageBlock(url, alt instanceof String text ? text : "",
            output.indent));
          cursor[0] = end;
        }
      };
      try {
        // why: 只读取 img 属性；实体、引号和注释由 JDK 解析，其他 HTML 不执行也不丢弃。
        new ParserDelegator().parse(new StringReader(literal), callback, true);
      } catch (IOException error) {
        throw new IllegalStateException("Cannot parse in-memory HTML", error);
      }
      String after = literal.substring(cursor[0]);
      if (cursor[0] == 0 || !block || !after.isBlank()) output.append(after, style);
    }

    private static int htmlTagEnd(String literal, int start) {
      char quote = 0;
      for (int i = start + 1; i < literal.length(); i++) {
        char value = literal.charAt(i);
        if (quote != 0) {
          if (value == quote) quote = 0;
        } else if (value == '"' || value == '\'') {
          quote = value;
        } else if (value == '>') {
          return i + 1;
        }
      }
      return -1;
    }

    private static String rawHtmlTag(String literal) {
      int start = literal.startsWith("</") ? 2 : 1;
      int end = start;
      while (end < literal.length() && Character.isLetter(literal.charAt(end))) end++;
      String name = literal.substring(start, end).toLowerCase(Locale.ROOT);
      return switch (name) {
        case "script", "style", "textarea", "title", "xmp", "iframe", "noembed", "noframes",
          "plaintext" -> name;
        default -> "";
      };
    }

    private static void pushInlines(Deque<InlineWork> pending, Node parent, Style style) {
      for (Node child = parent.getLastChild(); child != null; child = child.getPrevious()) {
        pending.push(new InlineWork(child, style));
      }
    }

    private String plainText(Node parent) {
      StringBuilder text = new StringBuilder();
      Deque<Node> pending = new ArrayDeque<>();
      pending.push(parent);
      while (!pending.isEmpty()) {
        Node node = pending.pop();
        if (node instanceof Text literal) {
          text.append(literal.getLiteral());
        } else if (node instanceof Code code) {
          text.append(code.getLiteral());
        } else if (node instanceof SoftLineBreak || node instanceof HardLineBreak) {
          text.append(' ');
        } else if (node instanceof HtmlInline html) {
          text.append(html.getLiteral());
        } else {
          if (node.getFirstChild() == null && node != parent) {
            text.append(original(node));
          }
          for (Node child = node.getLastChild(); child != null; child = child.getPrevious()) {
            pending.push(child);
          }
        }
      }
      return text.toString();
    }

    private String original(Node node) {
      if (node.getSourceSpans().isEmpty()) {
        return node.toString();
      }
      StringBuilder text = new StringBuilder();
      int previousLine = -1;
      for (var span : node.getSourceSpans()) {
        if (previousLine >= 0 && span.getLineIndex() != previousLine) {
          text.append('\n');
        }
        int start = span.getInputIndex();
        text.append(source, start, start + span.getLength());
        previousLine = span.getLineIndex();
      }
      return text.toString();
    }

    private final class InlineOutput {
      private final int indent;
      private final boolean quote;
      private final boolean images;
      private MutableComponent text = Component.empty();
      private boolean hasText;
      private String rawHtml = "";

      private InlineOutput(int indent, boolean quote, boolean images) {
        this.indent = indent;
        this.quote = quote;
        this.images = images;
      }

      private void append(String literal, Style style) {
        if (!literal.isEmpty()) {
          text.append(Component.literal(literal).setStyle(style));
          hasText = true;
        }
      }

      private void flush() {
        if (hasText) {
          blocks.add(new MdBlock.TextBlock(text, indent, quote));
          text = Component.empty();
          hasText = false;
        }
      }
    }
  }

  private static Style headingStyle(int level) {
    int color = switch (level) {
      case 1 -> 0x00BB00;
      case 2 -> 0x00DD00;
      case 3 -> 0x00FF00;
      case 4 -> 0x55FF55;
      case 5 -> 0x88FF88;
      default -> 0xBBFFBB;
    };
    return Style.EMPTY.withBold(true).withColor(color);
  }

  private static String language(String info) {
    String value = info.strip();
    int end = 0;
    while (end < value.length() && !Character.isWhitespace(value.charAt(end))) {
      end++;
    }
    return value.substring(0, end);
  }

  private static boolean safeUrl(String destination, boolean allowRelative) {
    if (destination.isBlank() || destination.indexOf('\\') >= 0) {
      return false;
    }
    for (int i = 0; i < destination.length(); i++) {
      if (Character.isISOControl(destination.charAt(i))) {
        return false;
      }
    }
    try {
      // 空格可出现在尖括号包裹的地址中，原文交给地址构建器编码。
      URI uri = new URI(destination.replace(" ", "%20"));
      String scheme = uri.getScheme();
      if (scheme == null) {
        return allowRelative && uri.getRawAuthority() == null && !destination.startsWith("//");
      }
      return (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
        && uri.getHost() != null && !uri.getHost().isEmpty();
    } catch (URISyntaxException invalid) {
      return false;
    }
  }
}
