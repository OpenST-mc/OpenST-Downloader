package org.openst.downloader.client.smoke.mixin;

import org.openst.downloader.client.platform.PreviewTexture;
import org.openst.downloader.client.platform.SmokeTextureProbe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "org.openst.downloader.client.platform.NativeCanvas", remap = false)
public abstract class NativeCanvasDrawProbeMixin {
  @Inject(method = "image", at = @At("RETURN"), remap = false)
  private void drawn(PreviewTexture texture, int x, int y, int width, int height,
      int sourceWidth, int sourceHeight, CallbackInfo callback) {
    SmokeTextureProbe.drawn(texture, x, y, width, height, sourceWidth, sourceHeight);
  }
}
