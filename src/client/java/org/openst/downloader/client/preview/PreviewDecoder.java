package org.openst.downloader.client.preview;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

final class PreviewDecoder {
  static final int MAX_BYTES = 32 * 1024 * 1024;
  // why: 归档流程图可达 4115×3720，单图上限与纹理缓存的总像素预算保持一致。
  static final long MAX_PIXELS = 16L * 1024 * 1024;
  private static Path executable;

  private PreviewDecoder() {}

  static byte[] prepare(byte[] bytes) throws IOException {
    if (bytes.length == 0 || bytes.length > MAX_BYTES) {
      throw new IOException("Image exceeds byte limit");
    }
    if (isWebp(bytes)) return decodeWebp(bytes);
    try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
      var readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) throw new IOException("Unsupported image format");
      ImageReader reader = readers.next();
      try {
        String format = reader.getFormatName();
        if (!format.equalsIgnoreCase("PNG") && !format.equalsIgnoreCase("JPEG")) {
          throw new IOException("Unsupported image format: " + format);
        }
        reader.setInput(input, true, true);
        checkDimensions(reader.getWidth(0), reader.getHeight(0));
        return bytes;
      } finally {
        reader.dispose();
      }
    }
  }

  private static boolean isWebp(byte[] data) {
    return data.length >= 30 && ascii(data, 0, "RIFF") && ascii(data, 8, "WEBP");
  }

  private static boolean ascii(byte[] bytes, int start, String expected) {
    for (int i = 0; i < expected.length(); i++) {
      if (bytes[start + i] != expected.charAt(i)) return false;
    }
    return true;
  }

  private static void checkDimensions(int width, int height) throws IOException {
    if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) {
      throw new IOException("Image exceeds pixel limit: " + width + "x" + height);
    }
  }

  private static void checkWebpDimensions(byte[] data) throws IOException {
    if (ascii(data, 12, "VP8X")) {
      checkDimensions(1 + little(data, 24, 3), 1 + little(data, 27, 3));
    } else if (ascii(data, 12, "VP8 ")) {
      checkDimensions(little(data, 26, 2) & 0x3fff, little(data, 28, 2) & 0x3fff);
    } else if (ascii(data, 12, "VP8L") && data[20] == 0x2f) {
      int bits = little(data, 21, 4);
      checkDimensions((bits & 0x3fff) + 1, ((bits >>> 14) & 0x3fff) + 1);
    } else {
      throw new IOException("Unsupported WebP header");
    }
  }

  private static int little(byte[] data, int offset, int count) {
    int value = 0;
    for (int i = 0; i < count; i++) value |= (data[offset + i] & 255) << (8 * i);
    return value;
  }

  private static byte[] decodeWebp(byte[] bytes) throws IOException {
    return decodeWebp(bytes, List.of(decoderExecutable().toString()), 15_000, null);
  }

  static byte[] decodeWebp(byte[] bytes, List<String> command, long timeoutMillis, Path directory)
      throws IOException {
    checkWebpDimensions(bytes);
    Path input = temporaryFile(directory, ".webp");
    Path output = null;
    Process process = null;
    Throwable failure = null;
    boolean interrupted = false;
    try {
      output = temporaryFile(directory, ".png");
      Files.write(input, bytes);
      List<String> arguments = new ArrayList<>(command.size() + 4);
      arguments.addAll(command);
      arguments.add(input.toString());
      arguments.add("-quiet");
      arguments.add("-o");
      arguments.add(output.toString());
      process = new ProcessBuilder(arguments)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
      process.getOutputStream().close();
      if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
        throw new IOException("WebP decoder timed out");
      }
      if (process.exitValue() != 0) throw new IOException("WebP decoder failed");
      if (Files.size(output) > MAX_BYTES) throw new IOException("Decoded image exceeds byte limit");
      return prepare(Files.readAllBytes(output));
    } catch (InterruptedException e) {
      interrupted = true;
      IOException cancelled = new IOException("WebP decoding interrupted", e);
      failure = cancelled;
      throw cancelled;
    } catch (IOException | RuntimeException | Error e) {
      failure = e;
      throw e;
    } finally {
      // 先回收进程、独立清理两个文件，最后恢复中断；否则 Windows 文件仍被子进程占用。
      interrupted |= Thread.interrupted();
      IOException cleanup = null;
      if (process != null && process.isAlive()) {
        process.destroyForcibly();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (process.isAlive()) {
          long remaining = deadline - System.nanoTime();
          if (remaining <= 0) break;
          try {
            process.waitFor(remaining, TimeUnit.NANOSECONDS);
          } catch (InterruptedException e) {
            interrupted = true;
          }
        }
        if (process.isAlive()) cleanup = new IOException("WebP decoder did not terminate");
      }
      cleanup = deleteTemporary(input, cleanup);
      cleanup = deleteTemporary(output, cleanup);
      if (interrupted) Thread.currentThread().interrupt();
      if (cleanup != null) {
        if (failure != null) failure.addSuppressed(cleanup);
        else throw cleanup;
      }
    }
  }

  private static Path temporaryFile(Path directory, String suffix) throws IOException {
    return directory == null ? Files.createTempFile("openst-preview-", suffix)
      : Files.createTempFile(directory, "openst-preview-", suffix);
  }

  private static IOException deleteTemporary(Path path, IOException failure) {
    if (path == null) return failure;
    try {
      Files.deleteIfExists(path);
    } catch (IOException e) {
      if (failure == null) return e;
      failure.addSuppressed(e);
    }
    return failure;
  }

  static synchronized Path decoderExecutable() throws IOException {
    if (executable != null && Files.isRegularFile(executable) && Files.isExecutable(executable)) {
      return executable;
    }
    executable = null;
    boolean windows = System.getProperty("os.name", "").startsWith("Windows");
    String resource = decoderResource(System.getProperty("os.name", ""),
      System.getProperty("os.arch", ""));
    Path path = Files.createTempFile("openst-dwebp-", windows ? ".exe" : "");
    try (InputStream input = PreviewDecoder.class.getResourceAsStream(
        "/assets/openst_downloader/natives/" + resource)) {
      if (input == null) throw new IOException("Bundled WebP decoder missing");
      Files.copy(input, path, StandardCopyOption.REPLACE_EXISTING);
      if (!windows && !path.toFile().setExecutable(true, true)) {
        throw new IOException("Could not make bundled WebP decoder executable");
      }
      path.toFile().deleteOnExit();
      executable = path;
      return path;
    } finally {
      if (executable == null) Files.deleteIfExists(path);
    }
  }

  static String decoderResource(String system, String architecture) throws IOException {
    String os = system.toLowerCase(Locale.ROOT);
    String arch = architecture.toLowerCase(Locale.ROOT);
    boolean x64 = arch.equals("amd64") || arch.equals("x86_64");
    if (os.startsWith("windows") && x64) return "dwebp.exe";
    if (os.equals("linux") && x64) return "dwebp-linux-x86_64";
    if (os.startsWith("mac") || os.equals("darwin")) {
      if (x64) return "dwebp-macos-x86_64";
      if (arch.equals("aarch64") || arch.equals("arm64")) return "dwebp-macos-arm64";
    }
    throw new IOException("Unsupported bundled WebP decoder platform: " + system + "/" + architecture);
  }
}
