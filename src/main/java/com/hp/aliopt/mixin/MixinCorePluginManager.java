package com.hp.aliopt.mixin;

import com.hp.aliopt.opt.FastLootServerPipeline;
import com.yanny.aci.manager.CorePluginManager;
import com.yanny.ali.manager.PluginManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在服务端停服或 /reload 清理 AliServerRegistry 前，先安全取消并等待后台战利品构建线程退出。
 */
@Mixin(value = CorePluginManager.class, remap = false)
public abstract class MixinCorePluginManager {
    @Inject(method = "reloadServer", at = @At("HEAD"))
    private void aliopt$beforeReloadServer(CallbackInfo ci) {
        if ((Object) this == PluginManager.getInstance()) {
            FastLootServerPipeline.cancelAndAwait();
        }
    }

    @Inject(method = "deregisterServerEvent", at = @At("HEAD"))
    private void aliopt$beforeDeregisterServer(CallbackInfo ci) {
        if ((Object) this == PluginManager.getInstance()) {
            FastLootServerPipeline.cancelAndAwait();
        }
    }
}
