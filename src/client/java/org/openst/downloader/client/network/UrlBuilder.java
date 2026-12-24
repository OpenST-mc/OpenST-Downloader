package org.openst.downloader.client.network;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.openst.downloader.config.DefaultConfig;
import org.openst.downloader.archive.MachineEntry;

public final class UrlBuilder {
  private UrlBuilder() {
  }

  public static String buildDownloadUrl(MachineEntry entry) {
    return buildDownloadUrl(entry, DefaultConfig.getDownloadBaseUrl());
  }

  public static String buildDownloadUrl(MachineEntry entry, String base) {
    String folder = join(base, "content/" + encodePath(entry.getFolderPath()));
    return join(folder, encode(entry.getFilename()));
  }

  public static String buildPreviewUrl(MachineEntry entry) {
    return buildPreviewUrl(entry, DefaultConfig.getDownloadBaseUrl());
  }

  public static String buildPreviewUrl(MachineEntry entry, String base) {
    String path = entry.getMainImage();
    if (path == null || path.isBlank()) return "";
    if (path.startsWith("/")) path = path.substring(1);
    if (!path.startsWith("content/")) path = "content/" + path;
    return join(base, encodePath(path));
  }

  public static String resolveImageUrl(MachineEntry entry, String path) {
    return resolveImageUrl(entry, path, DefaultConfig.getDownloadBaseUrl());
  }

  public static String resolveImageUrl(MachineEntry entry, String path, String base) {
    if (path == null || path.isBlank() || path.startsWith("//")
        || path.indexOf('\\') >= 0 || path.chars().anyMatch(Character::isISOControl)) return "";
    try {
      // 元数据是原始文件名，Markdown 则是 URI 引用；已有转义不能再次编码。
      URI reference = URI.create(path.replace(" ", "%20"));
      if (hasEscapedControl(reference.toString()) || !hasSafeImagePath(reference.getRawPath())) {
        return "";
      }
      if (reference.isAbsolute()) {
        String scheme = reference.getScheme();
        if (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https")) return "";
        if (reference.getHost() == null || reference.getRawUserInfo() != null) return "";
        return reference.toASCIIString();
      }
      if (reference.getRawAuthority() != null) return "";
      String relative = reference.getRawPath();
      if (relative.startsWith("/content/")) {
        relative = relative.substring("/content/".length());
      } else {
        if (relative.startsWith("/")) return "";
        relative = encodePath(entry.getFolderPath()) + "/" + relative;
      }
      List<String> segments = new ArrayList<>();
      for (String segment : relative.split("/", -1)) {
        if (segment.equals(".") || segment.isEmpty()) continue;
        if (segment.equals("..")) {
          if (segments.isEmpty()) return "";
          segments.remove(segments.size() - 1);
        } else {
          segments.add(segment);
        }
      }
      if (segments.isEmpty()) return "";
      // why: 配置基址指向仓库根目录，folderPath 相对于 content，不能丢失这一层。
      String result = join(base, "content/" + String.join("/", segments));
      if (reference.getRawQuery() != null) result += "?" + reference.getRawQuery();
      if (reference.getRawFragment() != null) result += "#" + reference.getRawFragment();
      return URI.create(result).toASCIIString();
    } catch (IllegalArgumentException e) {
      return "";
    }
  }

  private static boolean hasEscapedControl(String reference) {
    int cursor = 0;
    while (cursor < reference.length()) {
      if (reference.charAt(cursor++) != '%') continue;
      int value = escapedByte(reference, cursor - 1);
      if (value < 32 || value == 127 || value == '\\') return true;
      cursor += 2;
    }
    return false;
  }

  private static boolean hasSafeImagePath(String path) {
    if (path == null) return false;
    for (String segment : path.split("/", -1)) {
      if (segment.indexOf('%') < 0) continue;
      // 只检查单段中的结构字符，禁止解码后新增分隔符或父目录；不解码整个路径。
      int dots = 0;
      boolean onlyDots = true;
      int cursor = 0;
      while (cursor < segment.length()) {
        int value = segment.charAt(cursor++);
        if (value == '%') {
          value = escapedByte(segment, cursor - 1);
          if (value == '/' || value == '\\') return false;
          cursor += 2;
        }
        if (value == '.') dots++;
        else onlyDots = false;
      }
      if (onlyDots && (dots == 1 || dots == 2)) return false;
    }
    return true;
  }

  private static int escapedByte(String text, int percent) {
    return Character.digit(text.charAt(percent + 1), 16) * 16
      + Character.digit(text.charAt(percent + 2), 16);
  }

  private static String join(String base, String path) {
    int start = path.startsWith("/") ? 1 : 0;
    return base + (base.endsWith("/") ? "" : "/") + path.substring(start);
  }

  private static String encodePath(String path) {
    String[] parts = path.split("/", -1);
    StringBuilder encoded = new StringBuilder();
    for (int i = 0; i < parts.length; i++) {
      if (i > 0) encoded.append('/');
      encoded.append(encode(parts[i]));
    }
    return encoded.toString();
  }

  private static String encode(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
  }
}
