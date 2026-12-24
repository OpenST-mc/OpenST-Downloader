package org.openst.downloader.client.preview;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.openst.downloader.archive.MachineEntry;
import org.openst.downloader.archive.DataManager;
import org.openst.downloader.client.network.UrlBuilder;
import org.openst.downloader.client.platform.PlatformTextures;
import okhttp3.Dns;
import okhttp3.OkHttpClient;

public final class PreviewContractTest {
  public static void main(String[] args) throws Exception {
    selectsOriginalAndResolvesMarkdownPaths();
    validatesOptionalImageMetadata();
    downloadsAtTheHttpBoundary();
    preservesDecodedResolutionAndPixels();
    preservesArchiveDiagramResolution();
    decodesPngLargerThanNativeStack();
    decodesBundledWebpWithoutResizing();
    bundledMacDecodersMatchTheirArchitectures();
    recoversAfterExtractedDecoderIsRemoved();
    rejectsInvalidImages();
    publishesOnlyAfterUploadAndInvalidatesStaleWork();
    keepsVisibleTextureDuringRetryAndBoundsResources();
    for (String fixture : args) {
      try (var decoded = PreviewLoader.decodeImage(Files.readAllBytes(Path.of(fixture)))) {
        equal(4115, decoded.getWidth());
        equal(3720, decoded.getHeight());
      }
    }
    System.out.println("Preview contracts verified");
  }

  private static void selectsOriginalAndResolvesMarkdownPaths() {
    Gson gson = new Gson();
    MachineEntry entry = gson.fromJson("""
      {"folderPath":"装置/a b","preview":"/content/装置/a b/preview.webp",
       "display":"/content/装置/a b/display.webp",
       "original":"/content/装置/a b/original +#.png"}
      """, MachineEntry.class);
    String base = "https://media.invalid/archive/main/";
    String folder = base + "content/%E8%A3%85%E7%BD%AE/a%20b/";
    equal(folder + "original%20%2B%23.png", UrlBuilder.buildPreviewUrl(entry, base));
    equal("/content/装置/a b/preview.webp", entry.getPreview());
    equal(folder + "caption%20%2B%23.png",
      UrlBuilder.resolveImageUrl(entry, "caption %2B%23.png", base));
    equal(base + "content/shared/pic.png",
      UrlBuilder.resolveImageUrl(entry, "/content/shared/pic.png", base));
    equal("https://example.invalid/a%20b.png?x=1",
      UrlBuilder.resolveImageUrl(entry, "https://example.invalid/a%20b.png?x=1", base));
    equal("", UrlBuilder.resolveImageUrl(entry, "file:///secret", base));
    equal("", UrlBuilder.resolveImageUrl(entry, "../../../../escape.png", base));
    MachineEntry display = gson.fromJson("""
      {"folderPath":"x","preview":"/content/x/p.webp","display":"/content/x/d.png"}
      """, MachineEntry.class);
    equal(base + "content/x/d.png", UrlBuilder.buildPreviewUrl(display, base));
    MachineEntry preview = gson.fromJson("""
      {"folderPath":"x","preview":"/content/x/p.webp","thumbnail":"/content/x/thumb.webp"}
      """, MachineEntry.class);
    equal(base + "content/x/p.webp", UrlBuilder.buildPreviewUrl(preview, base));
  }

  private static void validatesOptionalImageMetadata() {
    String template = """
      [{"id":"sub-123","name":"test","author":"test","description":"","tags":[],
        "category":"category","folderPath":"category/folder","preview":"",
        "filename":"file.zip","sha256":"%s",%s}]
      """;
    String tags = "{\"TAG_CONFIG\":{\"category\":[]}}";
    for (String field : List.of("original", "display")) {
      DataManager manager = new DataManager();
      String valid = "\"" + field + "\":\"/content/category/folder/image.png\"";
      manager.loadFromString(template.formatted("0".repeat(64), valid), tags);
      equal("sub-123", manager.getEntries()[0].getId());
      for (String path : List.of("/content/category/other/image.png",
          "/content/category/folder/../escape.png", "https://example.invalid/a.png",
          "/content/category/folder/./a.png")) {
        String invalid = "\"" + field + "\":\"" + path + "\"";
        try {
          manager.loadFromString(template.formatted("0".repeat(64), invalid), tags);
          throw new AssertionError("Unsafe " + field + " accepted: " + path);
        } catch (IllegalArgumentException expected) {
          equal("sub-123", manager.getEntries()[0].getId());
        }
      }
    }
  }

  private static void downloadsAtTheHttpBoundary() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    byte[] content = {11, 22, 33};
    server.createContext("/image", exchange -> {
      try (exchange) {
        exchange.sendResponseHeaders(200, content.length);
        exchange.getResponseBody().write(content);
      }
    });
    server.createContext("/missing", exchange -> {
      try (exchange) {
        exchange.sendResponseHeaders(404, -1);
      }
    });
    server.createContext("/large", exchange -> {
      try (exchange) {
        exchange.sendResponseHeaders(200, (long) PreviewDecoder.MAX_BYTES + 1);
        exchange.getResponseBody().flush();
      }
    });
    server.start();
    try {
      String base = "http://127.0.0.1:" + server.getAddress().getPort();
      var client = new OkHttpClient();
      var policy = new ImageTargetPolicy(base + "/", Dns.SYSTEM);
      equal(true, java.util.Arrays.equals(content,
        PreviewDownload.download(client, policy, base + "/image")));
      for (String path : List.of("/missing", "/large")) {
        try {
          PreviewDownload.download(client, policy, base + path);
          throw new AssertionError("Invalid image response accepted: " + path);
        } catch (IOException expected) {
          Throwable cause = expected;
          while (cause.getCause() != null) cause = cause.getCause();
          String reason = path.equals("/missing") ? "HTTP 404" : "byte limit";
          equal(true, cause.getMessage().contains(reason));
        }
      }
    } finally {
      server.stop(0);
    }
  }

  private static void preservesDecodedResolutionAndPixels() throws Exception {
    for (String format : List.of("png", "jpeg")) {
      BufferedImage source = new BufferedImage(640, 320, BufferedImage.TYPE_INT_RGB);
      source.setRGB(319, 159, 0xFFFF0000);
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      ImageIO.write(source, format, bytes);
      BufferedImage decoded = decode(bytes.toByteArray());
      equal(640, decoded.getWidth());
      equal(320, decoded.getHeight());
      if (format.equals("png")) equal(0xFFFF0000, decoded.getRGB(319, 159));
    }
  }

  private static void preservesArchiveDiagramResolution() throws Exception {
    // why: 真实归档流程图为 4115×3720；用低位深 PNG 保留相同边界而不保存远端素材。
    byte[] bytes = diagramPng(4115, 3720);
    try (var decoded = PreviewLoader.decodeImage(bytes)) {
      equal(4115, decoded.getWidth());
      equal(3720, decoded.getHeight());
      equal(0xFF000000, PlatformTextures.getAbgr(decoded, 0, 0));
      equal(0xFFFFFFFF, PlatformTextures.getAbgr(decoded, 4114, 3719));
    }
  }

  private static byte[] diagramPng(int width, int height) throws IOException {
    BufferedImage source = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_BINARY);
    try {
      source.setRGB(width - 1, height - 1, 0xFFFFFFFF);
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      ImageIO.write(source, "png", bytes);
      return bytes.toByteArray();
    } finally {
      source.flush();
    }
  }

  private static void decodesPngLargerThanNativeStack() throws Exception {
    BufferedImage source = new BufferedImage(512, 256, BufferedImage.TYPE_INT_ARGB);
    var random = new java.util.Random(37);
    for (int y = 0; y < source.getHeight(); y++) {
      for (int x = 0; x < source.getWidth(); x++) {
        source.setRGB(x, y, 0xFF000000 | random.nextInt(0x1000000));
      }
    }
    source.setRGB(0, 0, 0x7F123456);
    source.setRGB(511, 255, 0xFFCC8844);
    var output = new ByteArrayOutputStream();
    ImageIO.write(source, "png", output);
    byte[] bytes = output.toByteArray();
    equal(true, bytes.length > 64 * 1024);
    try (var decoded = PreviewLoader.decodeImage(bytes)) {
      equal(512, decoded.getWidth());
      equal(256, decoded.getHeight());
      equal(0x7F563412, PlatformTextures.getAbgr(decoded, 0, 0));
      equal(0xFF4488CC, PlatformTextures.getAbgr(decoded, 511, 255));
    }
  }

  private static void decodesBundledWebpWithoutResizing() throws Exception {
    byte[] bytes = webpFixture();
    BufferedImage expected;
    try (var input = PreviewContractTest.class.getResourceAsStream("preview-expected.png")) {
      if (input == null) throw new AssertionError("Missing accepted WebP pixel reference");
      expected = ImageIO.read(input);
    }
    BufferedImage image = decode(bytes);
    equal(128, image.getWidth());
    equal(128, image.getHeight());
    try (var texture = PreviewLoader.decodeImage(bytes)) {
      equal(expected.getWidth(), texture.getWidth());
      equal(expected.getHeight(), texture.getHeight());
      for (int y = 0; y < expected.getHeight(); y++) {
        for (int x = 0; x < expected.getWidth(); x++) {
          int argb = expected.getRGB(x, y);
          equal(argb, image.getRGB(x, y));
          int abgr = (argb & 0xFF00FF00) | ((argb & 255) << 16) | ((argb >>> 16) & 255);
          equal(abgr, PlatformTextures.getAbgr(texture, x, y));
        }
      }
    }
  }

  private static byte[] webpFixture() throws IOException {
    try (var input = PreviewContractTest.class.getResourceAsStream("preview.webp")) {
      if (input == null) throw new AssertionError("Missing WebP test fixture");
      return input.readAllBytes();
    }
  }

  private static void bundledMacDecodersMatchTheirArchitectures() throws IOException {
    // 校验真实 Mach-O 的 CPU 类型，防止包内混入能找到但不能执行的工具。
    assertMachO("Mac OS X", "x86_64", 0x01000007);
    assertMachO("Mac OS X", "aarch64", 0x0100000C);
    assertMachO("Darwin", "arm64", 0x0100000C);
  }

  private static void assertMachO(String os, String arch, int cpu) throws IOException {
    String resource = PreviewDecoder.decoderResource(os, arch);
    try (var input = PreviewDecoder.class.getResourceAsStream(
        "/assets/openst_downloader/natives/" + resource)) {
      if (input == null) throw new AssertionError("Missing native decoder for " + os + "/" + arch);
      var header = ByteBuffer.wrap(input.readNBytes(8)).order(ByteOrder.LITTLE_ENDIAN);
      equal(0xFEEDFACF, header.getInt());
      equal(cpu, header.getInt());
    }
  }

  private static void recoversAfterExtractedDecoderIsRemoved() throws IOException {
    byte[] bytes = webpFixture();
    BufferedImage expected = decode(bytes);
    Files.delete(PreviewDecoder.decoderExecutable());
    BufferedImage actual = decode(bytes);
    equal(expected.getWidth(), actual.getWidth());
    equal(expected.getHeight(), actual.getHeight());
    for (int y = 0; y < expected.getHeight(); y++) {
      for (int x = 0; x < expected.getWidth(); x++) {
        equal(expected.getRGB(x, y), actual.getRGB(x, y));
      }
    }
  }

  private static BufferedImage decode(byte[] bytes) throws IOException {
    return ImageIO.read(new ByteArrayInputStream(PreviewDecoder.prepare(bytes)));
  }

  private static void rejectsInvalidImages() throws Exception {
    try {
      decode(new byte[] {1, 2, 3});
      throw new AssertionError("Invalid image accepted");
    } catch (IOException expected) {
      // 无效远端内容必须成为可重试的失败，不能发布空纹理。
    }
    for (byte[] invalid : List.of(new byte[0], new byte[PreviewDecoder.MAX_BYTES + 1])) {
      assertRejected(invalid, "byte limit");
    }
    byte[] extended = java.util.HexFormat.of().parseHex(
      "524946461600000057454250565038580a00000000000000ffffffffffff");
    byte[] lossy = Arrays.copyOf(webpFixture(), 30);
    lossy[26] = (byte) 0xFF;
    lossy[27] = 0x3F;
    lossy[28] = (byte) 0xFF;
    lossy[29] = 0x3F;
    byte[] lossless = java.util.HexFormat.of().parseHex(
      "5249464616000000574542505650384c050000002fffffffff0f0000000000");
    for (byte[] oversized : List.of(extended, lossy, lossless)) {
      assertRejected(oversized, "pixel limit");
    }
    assertRejected(diagramPng(4097, 4096), "pixel limit");
    assertRejected(Arrays.copyOf(webpFixture(), 30), "WebP decoder failed");
  }

  private static void assertRejected(byte[] bytes, String reason) throws IOException {
    try {
      PreviewDecoder.prepare(bytes);
      throw new AssertionError("Invalid image accepted: " + reason);
    } catch (IOException expected) {
      equal(true, expected.getMessage().contains(reason));
    }
  }

  private static void publishesOnlyAfterUploadAndInvalidatesStaleWork() {
    List<String> released = new ArrayList<>();
    PreviewCache<String> cache = new PreviewCache<>(2, 100, released::add);
    AtomicInteger callbacks = new AtomicInteger();
    var first = cache.begin("url", callbacks::incrementAndGet, false);
    equal(null, cache.begin("url", callbacks::incrementAndGet, false));
    equal(true, cache.isLoading("url"));
    equal(0, callbacks.get());
    cache.succeed("url", first, "texture", 10);
    equal("texture", cache.get("url"));
    equal(false, cache.isLoading("url"));
    equal(2, callbacks.get());
    var stale = cache.begin("other", callbacks::incrementAndGet, false);
    cache.clear();
    long revision = cache.revision();
    var replacement = cache.begin("other", callbacks::incrementAndGet, false);
    cache.succeed("other", stale, "stale", 10);
    equal(null, cache.get("other"));
    equal(List.of("texture", "stale"), released);
    equal(revision, cache.revision());
    equal(2, callbacks.get());
    equal(true, cache.isLoading("other"));
    cache.succeed("other", replacement, "replacement", 10);
    equal("replacement", cache.get("other"));
    equal(3, callbacks.get());
  }

  private static void keepsVisibleTextureDuringRetryAndBoundsResources() {
    List<String> released = new ArrayList<>();
    PreviewCache<String> cache = new PreviewCache<>(2, 20, released::add);
    var first = cache.begin("a", null, false);
    cache.succeed("a", first, "old", 10);
    var retry = cache.begin("a", null, true);
    equal("old", cache.get("a"));
    cache.fail("a", retry);
    equal("old", cache.get("a"));
    equal(true, cache.hasFailed("a"));
    equal(null, cache.begin("a", null, false));
    retry = cache.begin("a", null, true);
    cache.succeed("a", retry, "new", 10);
    equal(List.of("old"), released);
    var b = cache.begin("b", null, false);
    cache.succeed("b", b, "b", 10);
    var c = cache.begin("c", null, false);
    cache.succeed("c", c, "c", 10);
    equal(null, cache.get("a"));
    equal(List.of("old", "new"), released);
    equal(false, cache.hasFailed("a"));
  }

  private static void equal(Object expected, Object actual) {
    if (!java.util.Objects.equals(expected, actual)) {
      throw new AssertionError("Expected " + expected + ", got " + actual);
    }
  }
}
