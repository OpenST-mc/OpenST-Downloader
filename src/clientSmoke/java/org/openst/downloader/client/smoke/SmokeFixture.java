package org.openst.downloader.client.smoke;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

public final class SmokeFixture implements PreLaunchEntrypoint {
  private static final String CONTENT_PREFIX = "/archive/content/";
  static final List<String> IMAGE_TARGETS = List.of(
    "smoke/item/preview image.png", "smoke/item/raw space.png",
    "smoke/item/escaped space.png?raw=1&size=full");
  static final String TAGS = "{\"TAG_CONFIG\":{\"smoke\":[\"fixture\"]}}";
  static final String DATABASE = database();
  static final long STARTED = System.nanoTime();
  private static final Set<String> REQUESTED = ConcurrentHashMap.newKeySet();
  private static final AtomicInteger DATABASE_REQUESTS = new AtomicInteger();
  private static final AtomicInteger UNEXPECTED_REQUESTS = new AtomicInteger();
  private static HttpServer server;
  private static ExecutorService workers;
  private static String base;
  private static boolean stopped;

  @Override
  public void onPreLaunch() {
    try {
      Path expected = Path.of(requiredProperty("openst.smoke.gameDir"))
        .toAbsolutePath().normalize();
      Path actual = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
      Path config = FabricLoader.getInstance().getConfigDir().toAbsolutePath().normalize();
      require(actual.equals(expected) && "smoke-run".equals(actual.getFileName().toString()),
        "Refusing to write outside the isolated smoke game directory: " + actual);
      require(config.startsWith(actual), "Fabric config directory escaped smoke-run: " + config);
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      workers = Executors.newFixedThreadPool(2, action -> {
        Thread thread = new Thread(action, "openst-smoke-http");
        thread.setDaemon(true);
        return thread;
      });
      byte[] png = png();
      server.setExecutor(workers);
      server.createContext("/", exchange -> serve(exchange, png));
      server.start();
      base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
      Runtime.getRuntime().addShutdownHook(
        new Thread(SmokeFixture::close, "openst-smoke-cleanup"));
      seed(config);
    } catch (Throwable failure) {
      close();
      throw new IllegalStateException("Cannot prepare isolated client smoke fixture", failure);
    }
  }

  private static void seed(Path config) throws IOException, NoSuchAlgorithmException {
    Files.createDirectories(config);
    JsonObject settings = new JsonObject();
    settings.addProperty("requestTimeout", 60);
    settings.addProperty("useCdn", false);
    // 显式声明本地镜像，使生产图片安全策略仅允许这个固定的回环边界。
    settings.addProperty("customDownloadBase", mirrorBase());
    settings.addProperty("downloadPath", "blocked download path");
    Files.writeString(FabricLoader.getInstance().getGameDir().resolve("blocked download path"),
      "A regular file must not be used as a download directory");
    settings.addProperty("proxyEnabled", false);
    settings.addProperty("proxyType", "HTTP");
    settings.addProperty("proxyHost", "127.0.0.1");
    settings.addProperty("proxyPort", 1080);
    Files.writeString(config.resolve("openst-downloader.json5"), settings.toString());
    Path cache = cacheDirectory();
    Files.createDirectories(cache);
    Files.writeString(cache.resolve("database.json"), DATABASE);
    Files.writeString(cache.resolve("tags.json"), TAGS);
    byte[] hash = MessageDigest.getInstance("SHA-256")
      .digest(DATABASE.getBytes(StandardCharsets.UTF_8));
    Files.writeString(cache.resolve("database.json.sha256"), HexFormat.of().formatHex(hash));
  }

  private static void serve(HttpExchange exchange, byte[] png) throws IOException {
    try (exchange) {
      String path = exchange.getRequestURI().getRawPath();
      String query = exchange.getRequestURI().getRawQuery();
      String target = path + (query == null ? "" : "?" + query);
      byte[] body;
      String contentType;
      if ("/data/release.json".equals(path)) {
        DATABASE_REQUESTS.incrementAndGet();
        body = DATABASE.getBytes(StandardCharsets.UTF_8);
        contentType = "application/json; charset=utf-8";
      } else if ("/scripts/config.snapshot.json".equals(path)) {
        body = TAGS.getBytes(StandardCharsets.UTF_8);
        contentType = "application/json; charset=utf-8";
      } else if (IMAGE_TARGETS.stream()
          .anyMatch(image -> target.equals(CONTENT_PREFIX + image.replace(" ", "%20")))) {
        REQUESTED.add(target);
        body = png;
        contentType = "image/png";
      } else {
        UNEXPECTED_REQUESTS.incrementAndGet();
        exchange.sendResponseHeaders(404, -1);
        return;
      }
      exchange.getResponseHeaders().set("Content-Type", contentType);
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
    }
  }

  private static byte[] png() throws IOException {
    BufferedImage image = new BufferedImage(32, 16, BufferedImage.TYPE_INT_ARGB);
    for (int y = 0; y < image.getHeight(); y++) {
      for (int x = 0; x < image.getWidth(); x++) {
        image.setRGB(x, y, expectedArgb(x, y));
      }
    }
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    require(ImageIO.write(image, "png", bytes), "No PNG writer available");
    return bytes.toByteArray();
  }

  public static int expectedArgb(int x, int y) {
    boolean border = x == 0 || y == 0 || x == 31 || y == 15;
    return border ? 0xFFFFFF00
      : ((x / 4 + y / 4) % 2 == 0 ? 0xFFFF00FF : 0xFF00FFFF);
  }

  private static String database() {
    JsonObject entry = new JsonObject();
    entry.addProperty("id", "sub-1");
    entry.addProperty("name", "OpenST real-client smoke");
    entry.addProperty("author", "Local HTTP fixture");
    JsonArray tags = new JsonArray();
    tags.add("fixture");
    entry.add("tags", tags);
    entry.addProperty("description", "# Real rendered Markdown\n\n"
      + "![raw space](<raw space.png>)\n\n"
      + "<img src=\"escaped%20space.png?raw=1&amp;size=full\" alt=\"HTML diagram\">");
    entry.addProperty("preview", "/content/" + IMAGE_TARGETS.get(0));
    entry.addProperty("filename", "fixture.zip");
    entry.addProperty("category", "smoke");
    entry.addProperty("folderPath", "smoke/item");
    entry.addProperty("sha256", "0".repeat(64));
    JsonArray entries = new JsonArray();
    entries.add(entry);
    return entries.toString();
  }

  public static String base() {
    require(base != null, "Fixture used before preLaunch");
    return base;
  }

  static String mirrorBase() {
    return base() + "archive/";
  }

  static Path cacheDirectory() {
    return FabricLoader.getInstance().getGameDir().resolve("config/openst_downloader/archive-v2");
  }

  static boolean updateRequested() {
    return DATABASE_REQUESTS.get() > 0;
  }

  static void verifyRequests() {
    require(DATABASE_REQUESTS.get() > 0, "Production update request never reached local fixture");
    require(UNEXPECTED_REQUESTS.get() == 0, "Unexpected or double-encoded fixture HTTP path");
    for (String image : IMAGE_TARGETS) {
      String path = CONTENT_PREFIX + image.replace(" ", "%20");
      require(REQUESTED.contains(path), "Image was not requested by production rendering: " + path);
    }
  }

  static synchronized boolean close() {
    if (stopped) return true;
    stopped = true;
    if (server != null) server.stop(0);
    if (workers == null) return true;
    workers.shutdownNow();
    try {
      return workers.awaitTermination(3, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  static String requiredProperty(String name) {
    String value = System.getProperty(name);
    require(value != null && !value.isBlank(), "Missing required smoke property: " + name);
    return value;
  }

  static void require(boolean valid, String message) {
    if (!valid) throw new AssertionError(message);
  }
}
