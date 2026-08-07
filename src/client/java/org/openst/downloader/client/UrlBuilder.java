package org.openst.downloader.client;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import org.openst.downloader.config.DefaultConfig;
import org.openst.downloader.data.MachineEntry;

public final class UrlBuilder {
  private UrlBuilder() {
  }

  public static String buildDownloadUrl(String previewPath, String filename) {
    String base = DefaultConfig.getDownloadBaseUrl();
    String path = previewPath.replaceFirst("^/archive/archive/", "");
    String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : path;
    return base + encode(dir) + "/" + encode(filename);
  }

  public static String buildPreviewUrl(MachineEntry entry) {
    String base = DefaultConfig.getDownloadBaseUrl();
    String path = entry.getPreview().replaceFirst("^/archive/archive/", "");
    String[] parts = path.split("/");
    StringBuilder sb = new StringBuilder(base);
    for (int i = 0; i < parts.length; i++) {
      if (i > 0) sb.append("/");
      sb.append(encode(parts[i]));
    }
    return sb.toString();
  }

  private static String encode(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
  }
}
