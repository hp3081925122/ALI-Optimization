package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.NumberEvalCache;
import com.yanny.aci.tooltip.TooltipNumber;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 为包私有类 NumberView 的 compute 绑定单次求解级分布缓存作用域（M1），消除格式化与图表重复求分布。
 */
@Mixin(targets = "com.yanny.aci.tooltip.NumberView", remap = false)
public abstract class MixinNumberView {
    @Inject(method = "compute", at = @At("HEAD"))
    private static void aliopt$beginNumberViewCache(TooltipNumber number, boolean showFormulas, boolean showCharts, CallbackInfoReturnable<?> cir) {
        if (AlioptConfig.enableNumberExprOpt()) {
            NumberEvalCache.begin();
        }
    }

    @Inject(method = "compute", at = @At("RETURN"))
    private static void aliopt$endNumberViewCache(TooltipNumber number, boolean showFormulas, boolean showCharts, CallbackInfoReturnable<?> cir) {
        if (AlioptConfig.enableNumberExprOpt()) {
            NumberEvalCache.end();
        }
    }
}
