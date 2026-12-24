package org.openst.downloader.client.smoke.mixin;

import org.openst.downloader.client.smoke.SmokeFixture;
import org.openst.downloader.config.DefaultConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = DefaultConfig.class, remap = false)
public abstract class FixtureEndpointsMixin {
  // 只替换外部服务端边界，自动更新仍执行生产 HTTP、摘要比较及错误传播路径。
  @Inject(method = "databaseUrl", at = @At("HEAD"), cancellable = true, remap = false)
  private static void localDatabase(CallbackInfoReturnable<String> callback) {
    callback.setReturnValue(SmokeFixture.base() + "data/release.json");
  }

  @Inject(method = "tagsUrl", at = @At("HEAD"), cancellable = true, remap = false)
  private static void localTags(CallbackInfoReturnable<String> callback) {
    callback.setReturnValue(SmokeFixture.base() + "scripts/config.snapshot.json");
  }
}
