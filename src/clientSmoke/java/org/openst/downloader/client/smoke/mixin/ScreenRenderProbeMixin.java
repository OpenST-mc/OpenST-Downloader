package org.openst.downloader.client.smoke.mixin;

import org.openst.downloader.client.archive.OpenSTScreen;
import org.openst.downloader.client.config.DownloaderSettingsScreen;
import org.openst.downloader.client.platform.UiCanvas;
import org.openst.downloader.client.smoke.ClientSmoke;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = {OpenSTScreen.class, DownloaderSettingsScreen.class}, remap = false)
public abstract class ScreenRenderProbeMixin {
  @Inject(method = "renderUi", at = @At("RETURN"), remap = false)
  private void rendered(UiCanvas canvas, int mouseX, int mouseY, float delta, CallbackInfo callback) {
    ClientSmoke.rendered(this);
  }
}
