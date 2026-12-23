package org.openst.downloader.util;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

public final class Sha256Util {
  private static final char[] HEX_CHARS = "0123456789abcdef".toCharArray();

  private Sha256Util() {
  }

  public static String computeFileHash(Path path) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      try (var stream = Files.newInputStream(path)) {
        byte[] buffer = new byte[8192];
        int count;
        while ((count = stream.read(buffer)) != -1) {
          md.update(buffer, 0, count);
        }
      }
      return bytesToHex(md.digest());
    } catch (Exception e) {
      return null;
    }
  }

  public static String computeStringHash(String content) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] hash = md.digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      return bytesToHex(hash);
    } catch (Exception e) {
      return null;
    }
  }

  private static String bytesToHex(byte[] bytes) {
    char[] hex = new char[bytes.length * 2];
    for (int i = 0; i < bytes.length; i++) {
      int v = bytes[i] & 0xFF;
      hex[i * 2] = HEX_CHARS[v >>> 4];
      hex[i * 2 + 1] = HEX_CHARS[v & 0x0F];
    }
    return new String(hex);
  }
}
