package org.openst.downloader.client.preview;

import com.mojang.blaze3d.platform.NativeImage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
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
  private static final Map<ResourceLocation, Texture> SIZES = new ConcurrentHashMap<>();
  private static final PreviewCache<Texture> CACHE =
    new PreviewCache<>(16, 16L * 1024 * 1024, PreviewLoader::release);
  private static final PreviewWork<NativeImage> WORK = new PreviewWork<>(CACHE, NativeImage::close,
    task -> Minecraft.getInstance().execute(task), PreviewDownload::cancelAll);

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

  public static boolean hasDeferred(String url) {
    return CACHE.hasDeferred(url);
  }

  public static void setVisibleUrls(Set<String> urls) {
    CACHE.setVisibleUrls(urls);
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
    WORK.submit(url, pending, () -> {
      byte[] bytes = PreviewDownload.download(url);
      if (Thread.currentThread().isInterrupted() || !CACHE.isCurrent(url, pending)) {
        throw new InterruptedIOException("Preview request cancelled");
      }
      return decodeImage(bytes);
    }, image -> upload(url, pending, image),
      failure -> LOGGER.warn("Preview load failed: {}", url, failure));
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

  private static void upload(String url, PreviewCache.Pending pending, NativeImage image) {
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
    } catch (RuntimeException | Error e) {
      try {
        if (texture != null) texture.close();
        else image.close();
      } finally {
        CACHE.fail(url, pending);
      }
      LOGGER.warn("Preview texture upload failed: {}", url, e);
    }
  }

  private static void release(Texture texture) {
    SIZES.remove(texture.id());
    Minecraft client = Minecraft.getInstance();
    Runnable release = () -> texture.manager().release(texture.id());
    if (client.isSameThread()) release.run();
    else client.execute(release);
  }

  public static void shutdown() {
    WORK.shutdown();
  }
}
