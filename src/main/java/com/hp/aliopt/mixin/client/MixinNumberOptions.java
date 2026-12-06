package com.hp.aliopt.mixin.client;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ClientRenderOptHelper;
import com.yanny.aci.tooltip.NumberOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 缓存客户端 NumberOptions 与 Locale，消除逐帧 split("_") 与对象分配（C1）。
 */
@Mixin(value = NumberOptions.class, remap = false)
public abstract class MixinNumberOptions {
    @Inject(method = "client", at = @At("HEAD"), cancellable = true)
    private static void aliopt$cachedClientOptions(boolean showCharts, CallbackInfoReturnable<NumberOptions> cir) {
        if (AlioptConfig.enableClientRenderOpt()) {
            cir.setReturnValue(ClientRenderOptHelper.getClientNumberOptions(showCharts));
        }
    }
}
