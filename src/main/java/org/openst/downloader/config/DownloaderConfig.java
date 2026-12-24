package org.openst.downloader.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DownloaderConfig {
  private static final Logger LOGGER = LoggerFactory.getLogger("openst_downloader");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting()
    .disableHtmlEscaping().create();
  private static final int MAX_BYTES = 1024 * 1024;
  private static final Values DEFAULTS = new Values(60, true, "", "schematics/OpenST",
    false, "HTTP", "127.0.0.1", 1080);

  private final Path file;
  private volatile Values values = DEFAULTS;

  private DownloaderConfig(Path file) {
    this.file = file.toAbsolutePath().normalize();
  }

  public static DownloaderConfig load(Path file) {
    DownloaderConfig config = new DownloaderConfig(Objects.requireNonNull(file, "file"));
    JsonObject object;
    try {
      object = readObject(config.file);
    } catch (NoSuchFileException missing) {
      try {
        config.save(DEFAULTS);
      } catch (IOException | RuntimeException failure) {
        logFailure("create", failure);
      }
      return config;
    } catch (IOException | RuntimeException failure) {
      // 读取失败不能覆盖用户原文件，只有明确保存才允许替换。
      logFailure("read", failure);
      return config;
    }
    config.values = new Values(
      integer(object, "requestTimeout", DEFAULTS.requestTimeout(), 1, 600),
      bool(object, "useCdn", DEFAULTS.useCdn()),
      string(object, "customDownloadBase", DEFAULTS.customDownloadBase()),
      downloadPath(object),
      bool(object, "proxyEnabled", DEFAULTS.proxyEnabled()),
      string(object, "proxyType", DEFAULTS.proxyType()),
      string(object, "proxyHost", DEFAULTS.proxyHost()),
      integer(object, "proxyPort", DEFAULTS.proxyPort(), 1, 65535));
    return config;
  }

  public Values values() {
    return values;
  }

  public static Values defaults() {
    return DEFAULTS;
  }

  public synchronized void save(Values next) throws IOException {
    Objects.requireNonNull(next, "next");
    byte[] bytes = (GSON.toJson(next) + "\n").getBytes(StandardCharsets.UTF_8);
    if (bytes.length > MAX_BYTES) {
      throw new IOException("Downloader configuration exceeds size limit");
    }
    try {
      Files.createDirectories(file.getParent());
      Path temporary = Files.createTempFile(file.getParent(), ".openst-config-", ".tmp");
      try {
        // 同目录临时文件先落盘，原子替换成功后再发布新快照。
        try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING)) {
          ByteBuffer buffer = ByteBuffer.wrap(bytes);
          while (buffer.hasRemaining()) {
            channel.write(buffer);
          }
          channel.force(true);
        }
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING);
      } catch (IOException | RuntimeException failure) {
        try {
          Files.deleteIfExists(temporary);
        } catch (IOException cleanup) {
          failure.addSuppressed(cleanup);
        }
        throw failure;
      }
      values = next;
    } catch (IOException failure) {
      logFailure("save", failure);
      throw failure;
    }
  }

  private static JsonObject readObject(Path file) throws IOException {
    byte[] bytes;
    try (InputStream input = Files.newInputStream(file)) {
      bytes = input.readNBytes(MAX_BYTES + 1);
    }
    if (bytes.length > MAX_BYTES) {
      throw new IOException("Downloader configuration exceeds size limit");
    }
    String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    try (JsonReader reader = new JsonReader(new StringReader(withoutTrailingCommas(source)))) {
      // Gson 已支持注释、单引号和未加引号的键，只需补齐尾逗号兼容。
      reader.setLenient(true);
      JsonElement root = JsonParser.parseReader(reader);
      if (!root.isJsonObject() || reader.peek() != JsonToken.END_DOCUMENT) {
        throw new IOException("Expected one configuration object");
      }
      return root.getAsJsonObject();
    }
  }

  private static String withoutTrailingCommas(String source) throws IOException {
    StringBuilder normalized = null;
    char quote = 0;
    boolean escaped = false;
    boolean lineComment = false;
    boolean blockComment = false;
    int previous = -1;
    int depth = 0;
    int cursor = 0;
    while (cursor < source.length()) {
      int i = cursor++;
      char current = source.charAt(i);
      char next = cursor < source.length() ? source.charAt(cursor) : 0;
      if (lineComment) {
        if (current == '\n' || current == '\r') {
          lineComment = false;
        }
        continue;
      }
      if (blockComment) {
        if (current == '*' && next == '/') {
          blockComment = false;
          cursor++;
        }
        continue;
      }
      if (quote != 0) {
        if (escaped) {
          escaped = false;
        } else if (current == '\\') {
          escaped = true;
        } else if (current == quote) {
          quote = 0;
          previous = i;
        }
        continue;
      }
      if ((current == '/' && next == '/') || current == '#') {
        lineComment = true;
        continue;
      }
      if (current == '/' && next == '*') {
        blockComment = true;
        cursor++;
        continue;
      }
      if (current == '"' || current == '\'') {
        quote = current;
      } else if (Character.isWhitespace(current)) {
        continue;
      } else if (current == '{' || current == '[') {
        // 配置本身是平面对象；限制未知旧字段嵌套，避免解析器栈耗尽。
        if (++depth > 64) {
          throw new IOException("Downloader configuration exceeds nesting limit");
        }
      } else if (current == '}' || current == ']') {
        depth--;
        if (previous >= 0 && source.charAt(previous) == ',') {
          if (normalized == null) {
            normalized = new StringBuilder(source);
          }
          normalized.setCharAt(previous, ' ');
        }
      }
      previous = i;
    }
    return normalized == null ? source : normalized.toString();
  }

  private static int integer(JsonObject object, String field, int fallback, int min, int max) {
    JsonElement element = object.get(field);
    if (element == null) {
      return fallback;
    }
    if (element instanceof JsonPrimitive primitive && primitive.isNumber()) {
      try {
        int value = new BigDecimal(primitive.getAsString()).intValueExact();
        if (value >= min && value <= max) {
          return value;
        }
      } catch (ArithmeticException | NumberFormatException invalid) {
        // 拒绝小数和溢出，不能让 Gson 的整数截断悄悄改变用户设置。
      }
    }
    invalidField(field);
    return fallback;
  }

  private static boolean bool(JsonObject object, String field, boolean fallback) {
    JsonElement element = object.get(field);
    if (element == null) {
      return fallback;
    }
    if (element instanceof JsonPrimitive primitive && primitive.isBoolean()) {
      return primitive.getAsBoolean();
    }
    invalidField(field);
    return fallback;
  }

  private static String string(JsonObject object, String field, String fallback) {
    JsonElement element = object.get(field);
    if (element == null) {
      return fallback;
    }
    if (element instanceof JsonPrimitive primitive && primitive.isString()) {
      return primitive.getAsString();
    }
    invalidField(field);
    return fallback;
  }

  private static String downloadPath(JsonObject object) {
    String value = string(object, "downloadPath", DEFAULTS.downloadPath());
    try {
      Path.of(value);
      return value;
    } catch (InvalidPathException invalid) {
      invalidField("downloadPath");
      return DEFAULTS.downloadPath();
    }
  }

  private static void invalidField(String field) {
    LOGGER.warn("Invalid downloader configuration field {}; using its default", field);
  }

  private static void logFailure(String operation, Exception failure) {
    // 解析异常可能包含路径、代理或 URL 的原文，日志仅记录操作和异常类型。
    LOGGER.warn("Could not {} downloader configuration ({}); file was not overwritten",
      operation, failure.getClass().getSimpleName());
  }

  public record Values(int requestTimeout, boolean useCdn, String customDownloadBase,
      String downloadPath, boolean proxyEnabled, String proxyType, String proxyHost,
      int proxyPort) {
    public Values {
      if (requestTimeout < 1 || requestTimeout > 600) {
        throw new IllegalArgumentException("requestTimeout");
      }
      if (proxyPort < 1 || proxyPort > 65535) {
        throw new IllegalArgumentException("proxyPort");
      }
      Objects.requireNonNull(customDownloadBase, "customDownloadBase");
      Objects.requireNonNull(downloadPath, "downloadPath");
      Path.of(downloadPath);
      Objects.requireNonNull(proxyType, "proxyType");
      Objects.requireNonNull(proxyHost, "proxyHost");
    }
  }
}
