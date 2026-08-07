package org.openst.downloader.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

public class MarkdownRenderer {
  private MarkdownRenderer() {
  }

  public sealed interface MdBlock {
    record TextBlock(Component component) implements MdBlock {
    }

    record ImageBlock(String url, String alt) implements MdBlock {
    }

    record TableBlock(List<Component> header, List<List<Component>> rows, int[] colWidths)
      implements MdBlock {
    }
  }

  public static List<MdBlock> render(String md, Font font) {
    List<MdBlock> blocks = new ArrayList<>();
    String[] lines = md.split("\n");
    int i = 0;

    while (i < lines.length) {
      String line = lines[i].trim();
      if (line.isEmpty()) {
        i++;
        continue;
      }

      if (parseImage(line) instanceof MdBlock.ImageBlock img) {
        blocks.add(img);
        i++;
        continue;
      }

      if (line.contains("|") && i + 1 < lines.length && isSeparatorRow(lines[i + 1])) {
        MdBlock.TableBlock table = parseTable(lines, i, font);
        if (table != null) {
          blocks.add(table);
          while (i < lines.length && lines[i].trim().contains("|")) i++;
          continue;
        }
      }

      MutableComponent text = collectParagraph(lines, i);
      if (text != null) {
        blocks.add(new MdBlock.TextBlock(text));
      }
      while (i < lines.length) {
        String ln = lines[i].trim();
        if (ln.isEmpty()) {
          i++;
          break;
        }
        if (isSpecialLine(ln)) break;
        i++;
      }
    }
    return blocks;
  }

  private static boolean isSpecialLine(String line) {
    return parseImage(line) != null
      || (line.contains("|") && line.replace("|", "").trim().isEmpty());
  }

  private static MutableComponent collectParagraph(String[] lines, int start) {
    MutableComponent root = Component.empty();
    boolean hasContent = false;
    int i = start;

    while (i < lines.length) {
      String line = lines[i].trim();
      if (line.isEmpty() && i > start) { i++; break; }
      if (isSpecialLine(line) && i > start) break;
      if (!line.isEmpty()) {
        if (hasContent) root.append(Component.literal("\n"));
        root.append(renderLine(line));
        hasContent = true;
        i++;
      } else {
        i++;
        break;
      }
    }
    // 推进外部索引到当前位置
    // 实际上外部循环会自己推进, 这里标记已消费的行
    return hasContent ? root : null;
  }

  private static MdBlock.ImageBlock parseImage(String line) {
    var m = java.util.regex.Pattern.compile("!\\[(.*?)]\\((.*?)\\)").matcher(line);
    if (m.find()) return new MdBlock.ImageBlock(m.group(2), m.group(1));
    return null;
  }

  private static boolean isSeparatorRow(String line) {
    String s = line.trim();
    return s.matches("^\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)+\\|?$");
  }

  private static MdBlock.TableBlock parseTable(String[] lines, int start, Font font) {
    List<String> rawHeader = splitRow(lines[start]);
    List<String> aligns = parseAligns(lines[start + 1]);
    int cols = rawHeader.size();
    if (cols == 0) return null;

    List<List<String>> rawRows = new ArrayList<>();
    for (int i = start + 2; i < lines.length; i++) {
      String ln = lines[i].trim();
      if (!ln.contains("|")) break;
      List<String> cells = splitRow(ln);
      while (cells.size() < cols) cells.add("");
      rawRows.add(cells);
    }

    // 计算列像素宽度
    int[] colWidths = new int[cols];
    for (int c = 0; c < cols; c++) {
      int w = font.width(rawHeader.get(c));
      for (List<String> row : rawRows) {
        w = Math.max(w, font.width(c < row.size() ? row.get(c) : ""));
      }
      colWidths[c] = w + 16;
    }

    // 构建 header Component
    List<Component> header = new ArrayList<>();
    for (int c = 0; c < cols; c++) {
      header.add(renderInline(rawHeader.get(c))
        .setStyle(Style.EMPTY.withBold(true).withColor(TextColor.fromRgb(0x00FF00))));
    }

    // 构建 rows Component
    List<List<Component>> rows = new ArrayList<>();
    for (List<String> rawRow : rawRows) {
      List<Component> row = new ArrayList<>();
      for (int c = 0; c < cols; c++) {
        row.add(renderInline(c < rawRow.size() ? rawRow.get(c) : ""));
      }
      rows.add(row);
    }

    return new MdBlock.TableBlock(header, rows, colWidths);
  }

  private static List<String> splitRow(String line) {
    String s = line.trim();
    if (s.startsWith("|")) s = s.substring(1);
    if (s.endsWith("|")) s = s.substring(0, s.length() - 1);
    String[] parts = s.split("\\|");
    List<String> cells = new ArrayList<>();
    for (String p : parts) cells.add(p.trim());
    return cells;
  }

  private static List<String> parseAligns(String line) {
    String s = line.trim();
    if (s.startsWith("|")) s = s.substring(1);
    if (s.endsWith("|")) s = s.substring(0, s.length() - 1);
    List<String> aligns = new ArrayList<>();
    for (String part : s.split("\\|")) {
      part = part.trim();
      boolean left = part.startsWith(":");
      boolean right = part.endsWith(":");
      if (left && right) aligns.add("center");
      else if (right) aligns.add("right");
      else aligns.add("left");
    }
    return aligns;
  }

  private static Component renderLine(String line) {
    if (line.startsWith("### ")) {
      return Component.literal(line.substring(4))
        .setStyle(Style.EMPTY.withColor(TextColor.fromRgb(0x00FF00)).withBold(true));
    }
    if (line.startsWith("## ")) {
      return Component.literal(line.substring(3))
        .setStyle(Style.EMPTY.withColor(TextColor.fromRgb(0x00DD00)).withBold(true));
    }
    if (line.startsWith("# ")) {
      return Component.literal(line.substring(2))
        .setStyle(Style.EMPTY.withColor(TextColor.fromRgb(0x00BB00)).withBold(true));
    }
    if (line.startsWith("> ")) {
      return Component.literal(line.substring(2))
        .setStyle(Style.EMPTY.withColor(TextColor.fromRgb(0x888888)).withItalic(true));
    }
    if (line.startsWith("- ")) {
      return Component.literal("  " + line.substring(2));
    }
    if (isLink(line)) {
      return renderLink(line);
    }
    return renderInline(line);
  }

  private static MutableComponent renderInline(String text) {
    MutableComponent result = Component.empty();
    int i = 0;
    while (i < text.length()) {
      if (text.startsWith("**", i)) {
        int end = text.indexOf("**", i + 2);
        if (end > i) {
          result.append(Component.literal(text.substring(i + 2, end))
            .setStyle(Style.EMPTY.withBold(true)));
          i = end + 2;
          continue;
        }
      }
      if (text.startsWith("*", i) && (i == 0 || text.charAt(i - 1) != '*')) {
        int end = text.indexOf("*", i + 1);
        if (end > i) {
          result.append(Component.literal(text.substring(i + 1, end))
            .setStyle(Style.EMPTY.withItalic(true)));
          i = end + 1;
          continue;
        }
      }
      if (text.startsWith("`", i)) {
        int end = text.indexOf("`", i + 1);
        if (end > i) {
          result.append(Component.literal(text.substring(i + 1, end))
            .setStyle(Style.EMPTY.withColor(TextColor.fromRgb(0xFFAA00))));
          i = end + 1;
          continue;
        }
      }
      int next = findNextMarker(text, i);
      if (next < 0) {
        result.append(Component.literal(text.substring(i)));
        break;
      }
      if (next <= i) {
        result.append(Component.literal(text.substring(i, i + 1)));
        i++;
        continue;
      }
      result.append(Component.literal(text.substring(i, next)));
      i = next;
    }
    return result;
  }

  private static int findNextMarker(String text, int from) {
    int bold = text.indexOf("**", from);
    int italic = text.indexOf("*", from);
    int code = text.indexOf("`", from);
    int min = Integer.MAX_VALUE;
    if (bold >= 0) min = Math.min(min, bold);
    if (italic >= 0) min = Math.min(min, italic);
    if (code >= 0) min = Math.min(min, code);
    return min == Integer.MAX_VALUE ? -1 : min;
  }

  private static boolean isLink(String line) {
    return line.matches("^\\[.*]\\(.*\\).*");
  }

  private static Component renderLink(String line) {
    java.util.regex.Matcher m = java.util.regex.Pattern.compile(
      "\\[(.*?)]\\((.*?)\\)").matcher(line);
    if (m.find()) {
      String text = m.group(1);
      String url = m.group(2);
      return Component.literal(text)
        .setStyle(Style.EMPTY
          .withColor(TextColor.fromRgb(0x5555FF))
          .withUnderlined(true)
          .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url)));
    }
    return Component.literal(line);
  }
}
