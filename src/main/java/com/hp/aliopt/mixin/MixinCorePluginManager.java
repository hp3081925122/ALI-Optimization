package com.hp.aliopt.mixin;

import com.hp.aliopt.opt.FastLootServerPipeline;
import com.yanny.aci.manager.CorePluginManager;
import com.yanny.ali.manager.PluginManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在服务端停服或 /reload 清理 AliServerRegistry 前，避免与尚未退出的后台构建并发操作同一注册表。
 */
@Mixin(value = CorePluginManager.class, remap = false)
public abstract class MixinCorePluginManager {
    @Inject(method = "reloadServer", at = @At("HEAD"), cancellable = true)
    private void aliopt$beforeReloadServer(CallbackInfo ci) {
        if ((Object) this == PluginManager.getInstance() && FastLootServerPipeline.deferRegistryReload()) {
            ci.cancel();
        }
    }

    @Inject(method = "deregisterServerEvent", at = @At("HEAD"), cancellable = true)
    private void aliopt$beforeDeregisterServer(CallbackInfo ci) {
        if ((Object) this == PluginManager.getInstance() && FastLootServerPipeline.stop()) {
            ci.cancel();
        }
    }
}
