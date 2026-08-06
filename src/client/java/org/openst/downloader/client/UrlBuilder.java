package org.openst.downloader.client;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import org.openst.downloader.config.DefaultConfig;
import org.openst.downloader.data.MachineEntry;

public final class UrlBuilder {
  private UrlBuilder() {
  }

  public static String buildDownloadUrl(String machineId, String filename) {
    String base = DefaultConfig.USE_CDN
      ? DefaultConfig.CDN_DOWNLOAD_BASE
      : DefaultConfig.DIRECT_DOWNLOAD_BASE;
    return base + encode(machineId) + "/" + encode(filename);
  }

  public static String buildPreviewUrl(MachineEntry entry) {
    String base = DefaultConfig.USE_CDN
      ? DefaultConfig.CDN_DOWNLOAD_BASE
      : DefaultConfig.DIRECT_DOWNLOAD_BASE;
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
