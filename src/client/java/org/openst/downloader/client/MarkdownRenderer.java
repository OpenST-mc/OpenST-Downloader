package org.openst.downloader.client;

import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

public class MarkdownRenderer {
  private MarkdownRenderer() {
  }

  public static Component render(String md) {
    MutableComponent root = Component.empty();
    String[] lines = md.split("\n");

    for (int i = 0; i < lines.length; i++) {
      String line = lines[i].trim();
      if (line.isEmpty()) {
        if (i > 0) {
          root.append(Component.literal("\n"));
        }
        continue;
      }
      if (i > 0) {
        root.append(Component.literal("\n"));
      }
      root.append(renderLine(line));
    }
    return root;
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

  private static Component renderInline(String text) {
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
    return line.matches("^!?\\[.*]\\(.*\\).*");
  }

  private static Component renderLink(String line) {
    java.util.regex.Matcher m = java.util.regex.Pattern.compile(
      "!?\\[(.*?)]\\((.*?)\\)").matcher(line);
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
