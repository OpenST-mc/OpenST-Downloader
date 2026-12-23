package org.openst.downloader.client.download.litematic;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;

public final class LitematicStorage {
  public static final long MAX_FILE_BYTES = 128L * 1024 * 1024;
  private static final byte[] MAGIC = "OSTLTM01".getBytes(StandardCharsets.US_ASCII);
  private static final Semaphore DECODER = new Semaphore(1, true);
  private final PrecompTool tool;

  public LitematicStorage(HttpClient client, Path cacheDirectory) {
    tool = new PrecompTool(client, cacheDirectory);
  }

  public boolean restoreIfStored(Path source, Path destination, String expectedSha256,
      BooleanSupplier cancelled) throws IOException, InterruptedException {
    checkCancelled(cancelled);
    try (var input = new DataInputStream(Files.newInputStream(source))) {
      byte[] magic = input.readNBytes(MAGIC.length);
      if (!Arrays.equals(magic, MAGIC)) {
        if (magic.length > 0 && magic.length < MAGIC.length
            && Arrays.equals(magic, Arrays.copyOf(MAGIC, magic.length))) {
          throw new IOException("Truncated OSTLTM01 header");
        }
        return false;
      }
      long length = input.readLong();
      byte[] hash = input.readNBytes(32);
      if (length <= 0 || length > MAX_FILE_BYTES || hash.length != 32
          || Files.size(source) > MAX_FILE_BYTES) {
        throw new IOException("Invalid OSTLTM01 length or header");
      }
      if (expectedSha256 == null || !HexFormat.of().formatHex(hash)
          .equalsIgnoreCase(expectedSha256)) {
        throw new IOException("OSTLTM01 original SHA-256 disagrees with archive metadata");
      }
      // 只接受 PCF 格式；元数据必须在原生程序启动之前通过校验。
      byte[] pcf = input.readNBytes(3);
      if (!Arrays.equals(pcf, new byte[] {'P', 'C', 'F'})) {
        throw new IOException("Invalid Precomp PCF payload");
      }
      if (Files.exists(destination)) throw new IOException("Restoration target already exists");
      while (!DECODER.tryAcquire(100, TimeUnit.MILLISECONDS)) checkCancelled(cancelled);
      try {
        checkCancelled(cancelled);
        Path executable = tool.install(cancelled);
        Path workspace = Files.createTempDirectory("openst-litematic-");
        try {
          Path payload = workspace.resolve("input.pcf");
          try (OutputStream output = Files.newOutputStream(payload)) {
            output.write(pcf);
            copy(input, output, MAX_FILE_BYTES - 48 - pcf.length, cancelled);
          }
          Path restored = workspace.resolve("restored.litematic");
          tool.restore(executable, workspace, restored, length, cancelled);
          if (Files.size(restored) != length
              || !Arrays.equals(hash, digest(restored, cancelled))) {
            throw new IOException("Restored litematic length or SHA-256 mismatch");
          }
          validateGzip(restored, cancelled);
          checkCancelled(cancelled);
          // 目标在调用者的临时目录内，复制失败时不留下不完整的恢复结果。
          boolean published = false;
          boolean created = false;
          try {
            try (InputStream original = Files.newInputStream(restored)) {
              OutputStream target = Files.newOutputStream(destination,
                java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE);
              created = true;
              try (target) {
                copy(original, target, length, cancelled);
              }
            }
            checkCancelled(cancelled);
            published = true;
          } finally {
            if (created && !published) Files.deleteIfExists(destination);
          }
          return true;
        } finally {
          deleteWorkspace(workspace);
        }
      } finally {
        DECODER.release();
      }
    }
  }

  private static void validateGzip(Path path, BooleanSupplier cancelled)
      throws IOException, InterruptedException {
    try (var gzip = new GZIPInputStream(Files.newInputStream(path))) {
      if (gzip.read() != 10) throw new IOException("Restored gzip is not litematic NBT");
      copy(gzip, OutputStream.nullOutputStream(), 256L * 1024 * 1024 - 1, cancelled);
    }
  }

  static long copy(InputStream input, OutputStream output, long limit,
      BooleanSupplier cancelled) throws IOException, InterruptedException {
    byte[] buffer = new byte[16384];
    long total = 0;
    int count;
    while (true) {
      checkCancelled(cancelled);
      count = input.read(buffer);
      if (count < 0) return total;
      total += count;
      if (total > limit) throw new IOException("Litematic data exceeds size limit");
      output.write(buffer, 0, count);
    }
  }

  static byte[] digest(Path file, BooleanSupplier cancelled)
      throws IOException, InterruptedException {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
    try (InputStream input = Files.newInputStream(file);
        var output = new java.security.DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
      copy(input, output, MAX_FILE_BYTES, cancelled);
    }
    return digest.digest();
  }

  static void checkCancelled(BooleanSupplier cancelled) throws InterruptedException {
    if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
      throw new InterruptedException("Litematic restoration cancelled");
    }
  }

  private static void deleteWorkspace(Path workspace) throws IOException {
    try (var files = Files.walk(workspace)) {
      IOException failure = null;
      for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
        try {
          Files.deleteIfExists(file);
        } catch (IOException error) {
          if (failure == null) failure = error;
          else failure.addSuppressed(error);
        }
      }
      if (failure != null) throw failure;
    }
  }
}
