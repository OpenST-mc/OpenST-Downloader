package org.openst.downloader.client.preview;

import com.mojang.blaze3d.platform.NativeImage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PreviewLoader {
  private record Texture(ResourceLocation id, int width, int height, TextureManager manager) {}

  private static final Logger LOGGER = LoggerFactory.getLogger(PreviewLoader.class);
  private static final AtomicLong NEXT_ID = new AtomicLong();
  private static final ExecutorService WORKERS = Executors.newFixedThreadPool(2, task -> {
    Thread worker = new Thread(task, "openst-preview");
    worker.setDaemon(true);
    return worker;
  });
  private static final Map<ResourceLocation, Texture> SIZES = new ConcurrentHashMap<>();
  private static final Map<PreviewCache.Pending, AtomicReference<NativeImage>> READY =
    new ConcurrentHashMap<>();
  private static final PreviewCache<Texture> CACHE =
    new PreviewCache<>(16, 16L * 1024 * 1024, PreviewLoader::release);

  private PreviewLoader() {}

  public static ResourceLocation getTexture(String url) {
    Texture texture = CACHE.get(url);
    return texture == null ? null : texture.id();
  }

  public static int getTextureWidth(ResourceLocation id) {
    Texture texture = SIZES.get(id);
    return texture == null ? 0 : texture.width();
  }

  public static int getTextureHeight(ResourceLocation id) {
    Texture texture = SIZES.get(id);
    return texture == null ? 0 : texture.height();
  }

  public static boolean isLoaded(String url) {
    return getTexture(url) != null;
  }

  public static boolean isLoading(String url) {
    return CACHE.isLoading(url);
  }

  public static boolean hasFailed(String url) {
    return CACHE.hasFailed(url);
  }

  public static long revision() {
    return CACHE.revision();
  }

  public static void loadAsync(String url, Runnable onReady) {
    load(url, onReady, false);
  }

  public static void retry(String url) {
    load(url, null, true);
  }

  private static void load(String url, Runnable callback, boolean retry) {
    if (url == null || url.isBlank()) return;
    PreviewCache.Pending pending = CACHE.begin(url, callback, retry);
    if (pending == null) return;
    CompletableFuture.runAsync(() -> {
      NativeImage image = null;
      try {
        if (!CACHE.isCurrent(url, pending)) return;
        byte[] bytes = PreviewDownload.download(url);
        if (!CACHE.isCurrent(url, pending)) return;
        image = decodeImage(bytes);
        AtomicReference<NativeImage> ready = new AtomicReference<>(image);
        READY.put(pending, ready);
        image = null;
        if (!CACHE.isCurrent(url, pending)) {
          disposeReady(pending, ready);
          return;
        }
        try {
          Minecraft.getInstance().execute(() -> upload(url, pending, ready));
        } catch (RuntimeException e) {
          disposeReady(pending, ready);
          throw e;
        }
      } catch (Exception e) {
        throw new CompletionException(e);
      } finally {
        if (image != null) image.close();
      }
    }, WORKERS).whenComplete((ignored, failure) -> {
      if (failure != null) {
        LOGGER.warn("Preview load failed: {}", url, failure);
        Minecraft.getInstance().execute(() -> CACHE.fail(url, pending));
      }
    });
  }

  static NativeImage decodeImage(byte[] bytes) throws IOException {
    byte[] prepared = PreviewDecoder.prepare(bytes);
    if (prepared[0] == (byte) 0x89) {
      // 字节数组重载会把整张压缩图片复制到容量有限的原生临时栈。
      var buffer = MemoryUtil.memAlloc(prepared.length);
      try {
        return NativeImage.read(buffer.put(prepared).flip());
      } finally {
        MemoryUtil.memFree(buffer);
      }
    }
    BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(prepared));
    try {
      return toNativeImage(decoded);
    } finally {
      decoded.flush();
    }
  }

  private static NativeImage toNativeImage(BufferedImage source) {
    int width = source.getWidth();
    int height = source.getHeight();
    NativeImage image = new NativeImage(width, height, false);
    try {
      int[] row = new int[width];
      for (int y = 0; y < height; y++) {
        source.getRGB(0, y, width, 1, row, 0, width);
        for (int x = 0; x < width; x++) {
          int argb = row[x];
          int abgr = (argb & 0xff00ff00) | ((argb >>> 16) & 255) | ((argb & 255) << 16);
          image.setPixelRGBA(x, y, abgr);
        }
      }
      return image;
    } catch (RuntimeException | Error e) {
      image.close();
      throw e;
    }
  }

  private static void upload(String url, PreviewCache.Pending pending,
      AtomicReference<NativeImage> ready) {
    NativeImage image = ready.getAndSet(null);
    READY.remove(pending, ready);
    if (image == null) return;
    if (!CACHE.isCurrent(url, pending)) {
      image.close();
      return;
    }
    DynamicTexture texture = null;
    try {
      TextureManager manager = Minecraft.getInstance().getTextureManager();
      ResourceLocation id = ResourceLocation.fromNamespaceAndPath(
        "openst_downloader", "preview/" + NEXT_ID.incrementAndGet());
      int width = image.getWidth();
      int height = image.getHeight();
      texture = new DynamicTexture(image);
      manager.register(id, texture);
      texture.setFilter(true, false);
      Texture published = new Texture(id, width, height, manager);
      SIZES.put(id, published);
      CACHE.succeed(url, pending, published, (long) width * height);
    } catch (RuntimeException e) {
      if (texture != null) texture.close();
      else image.close();
      LOGGER.warn("Preview texture upload failed: {}", url, e);
      CACHE.fail(url, pending);
    }
  }

  private static void release(Texture texture) {
    SIZES.remove(texture.id());
    Minecraft client = Minecraft.getInstance();
    Runnable release = () -> texture.manager().release(texture.id());
    if (client.isSameThread()) release.run();
    else client.execute(release);
  }

  private static void disposeReady(PreviewCache.Pending pending,
      AtomicReference<NativeImage> ready) {
    READY.remove(pending, ready);
    NativeImage image = ready.getAndSet(null);
    if (image != null) image.close();
  }

  public static void clearCache(TextureManager manager) {
    CACHE.clear();
    READY.forEach(PreviewLoader::disposeReady);
  }
}
