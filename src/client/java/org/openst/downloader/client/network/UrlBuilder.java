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
    return join(base, encodePath(entry.getFolderPath()) + "/" + encode(entry.getFilename()));
  }

  public static String buildPreviewUrl(MachineEntry entry) {
    return buildPreviewUrl(entry, DefaultConfig.getDownloadBaseUrl());
  }

  public static String buildPreviewUrl(MachineEntry entry, String base) {
    String path = entry.getMainImage();
    if (path == null || path.isBlank()) return "";
    if (path.startsWith("/content/")) path = path.substring("/content/".length());
    return join(base, encodePath(path));
  }

  public static String resolveImageUrl(MachineEntry entry, String path) {
    return resolveImageUrl(entry, path, DefaultConfig.getDownloadBaseUrl());
  }

  public static String resolveImageUrl(MachineEntry entry, String path, String base) {
    if (path == null || path.isBlank()) return "";
    if (path.matches("(?i)^https?://.*")) {
      try {
        URI uri = URI.create(path);
        return uri.getHost() != null && uri.getUserInfo() == null ? path : "";
      } catch (IllegalArgumentException e) {
        return "";
      }
    }
    if (path.startsWith("//") || path.indexOf('\\') >= 0 || path.indexOf(':') >= 0
        || path.chars().anyMatch(c -> c < 32 || c == 127)) return "";
    String relative;
    if (path.startsWith("/content/")) {
      relative = path.substring("/content/".length());
    } else {
      if (path.startsWith("/")) return "";
      relative = entry.getFolderPath() + "/" + path;
    }
    List<String> segments = new ArrayList<>();
    for (String segment : relative.split("/", -1)) {
      if (segment.equals(".") || segment.isEmpty()) continue;
      if (segment.equals("..")) {
        if (segments.isEmpty()) return "";
        segments.removeLast();
      } else {
        segments.add(segment);
      }
    }
    return segments.isEmpty() ? "" : join(base, encodePath(String.join("/", segments)));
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
