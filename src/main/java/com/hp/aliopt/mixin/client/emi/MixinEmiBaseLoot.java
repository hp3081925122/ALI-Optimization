package com.hp.aliopt.mixin.client.emi;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.ali.emi.compatibility.emi.EmiBaseLoot;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 消除 EMI 配方页打开时的双次控件树布局（C6）：
 * measure() 构建 Layout 测量尺寸后暂存该结果，紧随其后的 addWidgets() 消费并立即置空，既避免重复构建又不常驻内存。
 */
@Mixin(value = EmiBaseLoot.class, remap = false)
public abstract class MixinEmiBaseLoot {
    @Unique
    private boolean aliopt$inMeasure;

    @Unique
    @Nullable
    private Object aliopt$pendingLayout;

    @Inject(method = "measure", at = @At("HEAD"))
    private void aliopt$onMeasureStart(CallbackInfo ci) {
        this.aliopt$inMeasure = true;
    }

    @Inject(method = "measure", at = @At("RETURN"))
    private void aliopt$onMeasureEnd(CallbackInfo ci) {
        this.aliopt$inMeasure = false;
    }

    @Inject(method = "layout", at = @At("HEAD"), cancellable = true)
    private void aliopt$reuseMeasuredLayout(CallbackInfoReturnable<Object> cir) {
        if (AlioptConfig.enableViewerCompatOpt() && !this.aliopt$inMeasure && this.aliopt$pendingLayout != null) {
            Object cached = this.aliopt$pendingLayout;
            this.aliopt$pendingLayout = null;
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "layout", at = @At("RETURN"))
    private void aliopt$captureMeasuredLayout(CallbackInfoReturnable<Object> cir) {
        if (AlioptConfig.enableViewerCompatOpt() && this.aliopt$inMeasure) {
            this.aliopt$pendingLayout = cir.getReturnValue();
        }
    }
}
