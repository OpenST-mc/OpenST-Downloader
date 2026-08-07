package org.openst.downloader.client;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;

import com.mojang.blaze3d.platform.NativeImage;

import org.openst.downloader.config.DefaultConfig;
import org.openst.downloader.data.MachineEntry;

public class PreviewLoader {
  private static final Map<String, ResourceLocation> textureCache = new ConcurrentHashMap<>();
  private static final Map<ResourceLocation, int[]> sizeCache = new ConcurrentHashMap<>();
  private static final Map<String, CompletableFuture<Void>> loadingTasks = new ConcurrentHashMap<>();
  private static final HttpClient CLIENT = DefaultConfig.httpClientBuilder(30).build();

  private static TextureManager textureManager;
  private static Path dwebpPath;

  private PreviewLoader() {}

  public static void init() {
    try {
      Path tmpDir = Files.createTempDirectory("openst_natives");
      Path exe = tmpDir.resolve("dwebp.exe");
      try (InputStream in = PreviewLoader.class.getResourceAsStream(
          "/assets/openst_downloader/natives/dwebp.exe")) {
        if (in != null) {
          Files.copy(in, exe, StandardCopyOption.REPLACE_EXISTING);
          dwebpPath = exe;
        }
      }
    } catch (Exception ignored) {}
  }

  public static ResourceLocation getTexture(String url) { return textureCache.get(url); }
  public static int getTextureWidth(ResourceLocation id) {
    int[] sz = sizeCache.get(id); return sz != null ? sz[0] : 0;
  }
  public static int getTextureHeight(ResourceLocation id) {
    int[] sz = sizeCache.get(id); return sz != null ? sz[1] : 0;
  }

  public static void loadAsync(String url, Runnable onReady) {
    if (textureCache.containsKey(url)) {
      if (onReady != null) onReady.run();
      return;
    }
    CompletableFuture<Void> existing = loadingTasks.get(url);
    if (existing != null) {
      existing.thenRun(onReady != null ? onReady : () -> {});
      return;
    }
    CompletableFuture<Void> task = CompletableFuture.runAsync(() -> {
      for (int attempt = 0; attempt < 3; attempt++) {
        try {
          byte[] webpData = download(url);
          NativeImage img = decodeWebpToNativeImage(webpData);
          if (img == null) continue;
          int w = img.getWidth(); int h = img.getHeight();
          Minecraft client = Minecraft.getInstance();
          client.execute(() -> {
            DynamicTexture tex = new DynamicTexture(img);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath(
              "openst_downloader", "preview/" + url.hashCode());
            getTextureManager(client).register(id, tex);
            textureCache.put(url, id);
            sizeCache.put(id, new int[] { w, h });
          });
          return;
        } catch (Exception e) {
          if (attempt < 2) {
            try { Thread.sleep(500); } catch (InterruptedException ignored) {}
          }
        }
      }
    });
    loadingTasks.put(url, task);
    task.thenRun(() -> loadingTasks.remove(url));
    if (onReady != null) task.thenRun(onReady);
  }

  private static TextureManager getTextureManager(Minecraft client) {
    if (textureManager == null) textureManager = client.getTextureManager();
    return textureManager;
  }

  private static byte[] download(String url) throws Exception {
    HttpRequest req = HttpRequest.newBuilder()
      .uri(URI.create(url)).GET()
      .header("User-Agent", "Mozilla/5.0 OpenST-Downloader")
      .timeout(Duration.ofSeconds(30)).build();
    HttpResponse<InputStream> resp = CLIENT.send(req,
      HttpResponse.BodyHandlers.ofInputStream());
    if (resp.statusCode() != 200) throw new RuntimeException("HTTP " + resp.statusCode());
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    byte[] chunk = new byte[8192];
    int r;
    try (InputStream in = resp.body()) {
      while ((r = in.read(chunk)) != -1) buf.write(chunk, 0, r);
    }
    return buf.toByteArray();
  }

  private static NativeImage decodeWebpToNativeImage(byte[] webpData) {
    if (dwebpPath == null) return null;
    Path tempDir = null;
    try {
      tempDir = Files.createTempDirectory("openst_preview");
      Path webpFile = tempDir.resolve("input.webp");
      Path pngFile = tempDir.resolve("output.png");
      Files.write(webpFile, webpData);

      Process proc = new ProcessBuilder(
        dwebpPath.toAbsolutePath().toString(),
        webpFile.toAbsolutePath().toString(),
        "-resize", "256", "256",
        "-o", pngFile.toAbsolutePath().toString()
      ).redirectErrorStream(true).start();
      proc.waitFor();

      if (Files.exists(pngFile) && Files.size(pngFile) > 0) {
        return NativeImage.read(Files.newInputStream(pngFile));
      }
    } catch (Exception ignored) {
    } finally {
      if (tempDir != null) {
        try { Files.walk(tempDir).sorted(java.util.Comparator.reverseOrder())
          .forEach(p -> { try { Files.delete(p); } catch (Exception ignored) {} }); } catch (Exception ignored) {}
      }
    }
    return null;
  }

  public static boolean isLoaded(String url) {
    return textureCache.containsKey(url);
  }

  public static void retry(String url) {
    loadingTasks.remove(url);
    loadAsync(url, null);
  }
  public static void clearCache(TextureManager tm) {
    for (ResourceLocation id : textureCache.values()) tm.release(id);
    textureCache.clear(); sizeCache.clear(); loadingTasks.clear();
  }
}
