package org.openst.downloader.client.platform;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BooleanSupplier;
import java.util.function.IntBinaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
//? if <1.21.5 {
import org.lwjgl.opengl.GL11;
//?}

public final class SmokeTextureProbe {
  private static final Map<PreviewTexture, DrawState> DRAWS = new IdentityHashMap<>();

  private SmokeTextureProbe() {}

  public static Observation observe(PreviewTexture texture, int width, int height,
      IntBinaryOperator expectedArgb) {
    RenderSystem.assertOnRenderThread();
    // 保存本次上传的原生资源，关闭后不能重新向纹理管理器查询替代纹理。
    //? if >=26.4 {
    /*var view = PlatformTextures.handle(texture).textureView();
    var gpu = view.texture();
    BooleanSupplier released = () -> gpu.isClosed() && view.isClosed();
    if (gpu.isClosed() || view.isClosed()) {
      throw new AssertionError("Preview GPU resource was already closed");
    }
    checkDimensions(gpu.getWidth(0), gpu.getHeight(0), width, height);
    *///?} elif >=1.21.6 {
    /*var nativeTexture = Minecraft.getInstance().getTextureManager()
      .getTexture(PlatformTextures.id(texture));
    var gpu = nativeTexture.getTexture();
    var view = nativeTexture.getTextureView();
    BooleanSupplier released = () -> gpu.isClosed() && view.isClosed();
    if (gpu.isClosed() || view.isClosed()) {
      throw new AssertionError("Preview GPU resource was already closed");
    }
    checkDimensions(gpu.getWidth(0), gpu.getHeight(0), width, height);
    *///?} elif >=1.21.5 {
    /*var gpu = Minecraft.getInstance().getTextureManager()
      .getTexture(PlatformTextures.id(texture)).getTexture();
    BooleanSupplier released = gpu::isClosed;
    if (gpu.isClosed()) {
      throw new AssertionError("Preview GPU resource was already closed");
    }
    checkDimensions(gpu.getWidth(0), gpu.getHeight(0), width, height);
    *///?} else {
    int id = Minecraft.getInstance().getTextureManager().getTexture(PlatformTextures.id(texture))
      .getId();
    BooleanSupplier released = () -> !GL11.glIsTexture(id);
    if (!GL11.glIsTexture(id)) {
      throw new AssertionError("Preview GL texture does not exist: " + id);
    }
    int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    try {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
      checkDimensions(
        GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH),
        GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT),
        width, height);
    } finally {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
    }
    //?}
    return new Observation(texture, DRAWS.computeIfAbsent(texture, ignored -> new DrawState()),
      width, height, expectedArgb, released);
  }

  public static void drawn(PreviewTexture texture, int x, int y, int width, int height,
      int sourceWidth, int sourceHeight) {
    RenderSystem.assertOnRenderThread();
    var state = DRAWS.computeIfAbsent(texture, ignored -> new DrawState());
    DrawBounds previous = state.bounds;
    if (previous != null && previous.x() == x && previous.y() == y
        && previous.width() == width && previous.height() == height
        && previous.sourceWidth() == sourceWidth && previous.sourceHeight() == sourceHeight) {
      state.stableDraws = 2;
    } else {
      state.bounds = new DrawBounds(x, y, width, height, sourceWidth, sourceHeight);
      state.stableDraws = 1;
    }
  }

  private static void checkDimensions(int actualWidth, int actualHeight, int width, int height) {
    if (actualWidth != width || actualHeight != height) {
      throw new AssertionError("Preview GPU dimensions: " + actualWidth + "x" + actualHeight
        + ", expected " + width + "x" + height);
    }
  }

  public static CompletableFuture<Path> screenshot(Minecraft client, Path file) {
    return captureFrame(client, image -> {
      Files.createDirectories(file.toAbsolutePath().getParent());
      image.writeToFile(file);
    }).thenApply(ignored -> file);
  }

  private static CompletableFuture<Void> captureFrame(Minecraft client, ImageConsumer consumer) {
    RenderSystem.assertOnRenderThread();
    var completed = new CompletableFuture<Void>();
    Runnable capture = () -> {
      try {
        // 下一次任务排空发生在请求帧结束后，不能用可能在当前线程立即运行的 execute。
        // SDK Screenshot 自己拥有读回缓冲区/栅栏；consumer 只拥有返回的 NativeImage。
        //? if >=26.2 {
        /*var target = client.gameRenderer.mainRenderTarget();
        *///?} else {
        var target = client.getMainRenderTarget();
        //?}
        //? if >=1.21.5 {
        /*Screenshot.takeScreenshot(target, image -> consumeFrame(image, consumer, completed));
        *///?} else {
        consumeFrame(Screenshot.takeScreenshot(target), consumer, completed);
        //?}
      } catch (RuntimeException | Error failure) {
        completed.completeExceptionally(failure);
      }
    };
    try {
      //? if >=1.21.2 {
      /*client.schedule(capture);
      *///?} else {
      client.tell(capture);
      //?}
    } catch (RuntimeException | Error failure) {
      completed.completeExceptionally(failure);
    }
    return completed;
  }

  private static void consumeFrame(NativeImage image, ImageConsumer consumer,
      CompletableFuture<Void> completed) {
    try (image) {
      consumer.accept(image);
    } catch (Exception | Error failure) {
      completed.completeExceptionally(failure);
      return;
    }
    completed.complete(null);
  }

  private static void checkRenderedPixels(NativeImage frame, Minecraft client, DrawBounds bounds,
      int width, int height, IntBinaryOperator expectedArgb) {
    checkDimensions(bounds.sourceWidth(), bounds.sourceHeight(), width, height);
    double scaleX = (double) frame.getWidth() / client.getWindow().getGuiScaledWidth();
    double scaleY = (double) frame.getHeight() / client.getWindow().getGuiScaledHeight();
    if (bounds.width() <= 0 || bounds.height() <= 0 || bounds.x() < 0 || bounds.y() < 0
        || (bounds.x() + bounds.width()) * scaleX > frame.getWidth()
        || (bounds.y() + bounds.height()) * scaleY > frame.getHeight()) {
      throw new AssertionError("Preview draw rectangle is outside the captured frame: " + bounds);
    }
    if (bounds.width() * scaleX < width || bounds.height() * scaleY < height) {
      throw new AssertionError("Preview draw rectangle cannot expose every fixture pixel: " + bounds);
    }
    // 采样源像素中心而非矩形边缘，覆盖黄色边框和两种棋盘颜色。
    // 从实际帧缓冲字节取色，不从 NativeImage 源图或上传参数回显期望值。
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int frameX = (int) Math.floor((bounds.x() + (x + 0.5) * bounds.width() / width) * scaleX);
        int frameY = (int) Math.floor((bounds.y() + (y + 0.5) * bounds.height() / height) * scaleY);
        int sourceX = (int) Math.floor(((frameX + 0.5) / scaleX - bounds.x())
          * width / bounds.width());
        int sourceY = (int) Math.floor(((frameY + 0.5) / scaleY - bounds.y())
          * height / bounds.height());
        //? if >=1.21.2 {
        /*int actual = frame.getPixel(frameX, frameY);
        *///?} else {
        int abgr = frame.getPixelRGBA(frameX, frameY);
        int actual = (abgr & 0xFF00FF00) | ((abgr >>> 16) & 255) | ((abgr & 255) << 16);
        //?}
        int expected = expectedArgb.applyAsInt(sourceX, sourceY);
        if (actual != expected) {
          throw new AssertionError("Rendered preview pixel (" + sourceX + "," + sourceY
            + ") at framebuffer (" + frameX + "," + frameY + "): 0x"
            + Integer.toHexString(actual) + ", expected 0x" + Integer.toHexString(expected));
        }
      }
    }
  }

  @FunctionalInterface
  private interface ImageConsumer {
    void accept(NativeImage image) throws Exception;
  }

  private record DrawBounds(int x, int y, int width, int height,
      int sourceWidth, int sourceHeight) {}

  private static final class DrawState {
    private DrawBounds bounds;
    private int stableDraws;
  }

  public static final class Observation {
    private final PreviewTexture texture;
    private final DrawState draws;
    private final int width;
    private final int height;
    private final IntBinaryOperator expectedArgb;
    private final BooleanSupplier released;
    private CompletableFuture<Void> completed;

    private Observation(PreviewTexture texture, DrawState draws, int width, int height,
        IntBinaryOperator expectedArgb, BooleanSupplier released) {
      this.texture = texture;
      this.draws = draws;
      this.width = width;
      this.height = height;
      this.expectedArgb = expectedArgb;
      this.released = released;
    }

    public boolean ready() {
      RenderSystem.assertOnRenderThread();
      if (completed == null) {
        if (draws.stableDraws < 2) {
          return false;
        }
        DrawBounds bounds = draws.bounds;
        Minecraft client = Minecraft.getInstance();
        completed = captureFrame(client, image -> {
          if (!bounds.equals(draws.bounds)) {
            throw new AssertionError("Preview moved before framebuffer readback completed");
          }
          checkRenderedPixels(image, client, bounds, width, height, expectedArgb);
        });
      }
      if (!completed.isDone()) {
        return false;
      }
      try {
        completed.join();
      } catch (CompletionException failure) {
        Throwable cause = failure.getCause();
        if (cause instanceof Error) {
          throw (Error) cause;
        }
        if (cause instanceof RuntimeException) {
          throw (RuntimeException) cause;
        }
        throw new AssertionError("Preview framebuffer readback failed", cause);
      }
      return true;
    }

    public void verifyReleased() {
      RenderSystem.assertOnRenderThread();
      if (!ready()) {
        throw new AssertionError("Preview closed before its framebuffer readback completed");
      }
      if (!released.getAsBoolean()) {
        throw new AssertionError("Captured preview GPU resource was not released");
      }
      DRAWS.remove(texture);
    }
  }
}
