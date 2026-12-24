package org.openst.downloader.client.smoke.mixin;

import org.openst.downloader.client.preview.PreviewLoader;
import org.openst.downloader.client.smoke.ClientSmoke;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = PreviewLoader.class, remap = false)
public abstract class PreviewShutdownProbeMixin {
  // 老版 Fabric 没有 CLIENT_STOPPED；观察生产退出钩子返回，不另行调用或替代它。
  @Inject(method = "shutdown", at = @At("RETURN"), remap = false)
  private static void stopped(CallbackInfo callback) {
    ClientSmoke.previewStopped();
  }
}
