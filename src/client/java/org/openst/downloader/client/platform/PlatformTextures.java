package org.openst.downloader.client.platform;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
//? if >=1.21.11 {
/*import net.minecraft.resources.Identifier;
*///?} else {
import net.minecraft.resources.ResourceLocation;
//?}
//? if <26.4 {
import net.minecraft.client.renderer.texture.DynamicTexture;
//?}

public final class PlatformTextures {
  private static final AtomicLong NEXT_ID = new AtomicLong();

  private PlatformTextures() {}

  public static void setArgb(NativeImage image, int x, int y, int argb) {
    //? if >=1.21.2 {
    /*image.setPixel(x, y, argb);
    *///?} else {
    image.setPixelRGBA(x, y, swapRedBlue(argb));
    //?}
  }

  public static int getAbgr(NativeImage image, int x, int y) {
    //? if >=1.21.2 {
    /*return swapRedBlue(image.getPixel(x, y));
    *///?} else {
    return image.getPixelRGBA(x, y);
    //?}
  }

  private static int swapRedBlue(int color) {
    return (color & 0xFF00FF00) | ((color >>> 16) & 0xFF) | ((color & 0xFF) << 16);
  }

  public static PreviewTexture upload(NativeImage image, String name) {
    //? if >=26.4 {
    /*try (image) {
      RenderSystem.assertOnRenderThread();
      int width = image.getWidth();
      int height = image.getHeight();
      Identifier id = Identifier.fromNamespaceAndPath("openst_downloader",
        "preview/" + NEXT_ID.incrementAndGet());
      var resources = uploadResources(image, name);
      var manager = Minecraft.getInstance().getTextureManager();
      try {
        manager.registerProvider(id,
          new net.minecraft.client.renderer.texture.ExternalTextureProvider(resources));
        manager.getTexture(id);
        return new Uploaded(id, width, height, resources);
      } catch (RuntimeException | Error failure) {
        try {
          manager.release(id);
        } finally {
          resources.close();
        }
        throw failure;
      }
    }
    *///?} else {
    DynamicTexture texture = null;
    try {
      RenderSystem.assertOnRenderThread();
      int width = image.getWidth();
      int height = image.getHeight();
      //? if >=1.21.5 {
      /*texture = new DynamicTexture(() -> name, image);
      *///?} else {
      texture = new DynamicTexture(image);
      //?}
      //? if >=1.21.11 {
      /*Identifier id = Identifier.fromNamespaceAndPath("openst_downloader",
        "preview/" + NEXT_ID.incrementAndGet());
      *///?} elif >=1.21 {
      ResourceLocation id = ResourceLocation.fromNamespaceAndPath("openst_downloader",
        "preview/" + NEXT_ID.incrementAndGet());
      //?} else {
      /*ResourceLocation id = new ResourceLocation("openst_downloader",
        "preview/" + NEXT_ID.incrementAndGet());
      *///?}
      var manager = Minecraft.getInstance().getTextureManager();
      try {
        manager.register(id, texture);
        return new Uploaded(id, width, height);
      } catch (RuntimeException | Error failure) {
        manager.release(id);
        throw failure;
      }
    } catch (RuntimeException | Error failure) {
      if (texture != null) {
        texture.close();
      } else {
        image.close();
      }
      throw failure;
    }
    //?}
  }

  //? if >=26.4 {
  /*private static net.minecraft.client.renderer.texture.TextureResources uploadResources(
      NativeImage image, String name) {
    var device = RenderSystem.getDevice();
    var texture = device.createTexture(() -> name,
      com.mojang.renderpearl.api.textures.GpuTexture.USAGE_COPY_DST
        | com.mojang.renderpearl.api.textures.GpuTexture.USAGE_TEXTURE_BINDING,
      com.mojang.renderpearl.api.GpuFormat.RGBA8_UNORM,
      image.getWidth(), image.getHeight(), 1, 1);
    try {
      var view = device.createTextureView(texture);
      try {
        image.writeToGpuTexture(device.createCommandEncoder(), texture);
        var sampler = RenderSystem.getSamplerCache().getRepeat(
          com.mojang.renderpearl.api.textures.FilterMode.NEAREST);
        return new net.minecraft.client.renderer.texture.TextureResources(texture, view, sampler);
      } catch (RuntimeException | Error failure) {
        view.close();
        throw failure;
      }
    } catch (RuntimeException | Error failure) {
      texture.close();
      throw failure;
    }
  }

  static net.minecraft.client.renderer.texture.TextureHandle handle(PreviewTexture texture) {
    return ((Uploaded) texture).resources;
  }
  *///?}

  //? if >=1.21.11 {
  /*static Identifier id(PreviewTexture texture) {
  *///?} else {
  static ResourceLocation id(PreviewTexture texture) {
  //?}
    return ((Uploaded) texture).id;
  }

  private static final class Uploaded implements PreviewTexture {
    //? if >=1.21.11 {
    /*private final Identifier id;
    *///?} else {
    private final ResourceLocation id;
    //?}
    private final int width;
    private final int height;
    private final AtomicBoolean closed = new AtomicBoolean();
    //? if >=26.4 {
    /*private final net.minecraft.client.renderer.texture.TextureResources resources;

    private Uploaded(Identifier id, int width, int height,
        net.minecraft.client.renderer.texture.TextureResources resources) {
      this.resources = resources;
    *///?} elif >=1.21.11 {
    /*private Uploaded(Identifier id, int width, int height) {
    *///?} else {
    private Uploaded(ResourceLocation id, int width, int height) {
    //?}
      this.id = id;
      this.width = width;
      this.height = height;
    }

    @Override
    public int width() {
      return width;
    }

    @Override
    public int height() {
      return height;
    }

    @Override
    public void close() {
      if (!closed.compareAndSet(false, true)) {
        return;
      }
      Runnable release = () -> {
        try {
          Minecraft.getInstance().getTextureManager().release(id);
        } finally {
          // 外部纹理提供器不拥有GPU句柄，必须在同一渲染线程另行关闭。
          //? if >=26.4 {
          /*resources.close();
          *///?}
        }
      };
      if (RenderSystem.isOnRenderThread()) {
        release.run();
      } else {
        Minecraft.getInstance().execute(release);
      }
    }
  }
}
