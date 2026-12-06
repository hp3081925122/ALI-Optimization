package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.NumberEvalCache;
import com.yanny.aci.api.NumberDistribution;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.api.NumberFunction;
import com.yanny.aci.api.NumberInterval;
import com.yanny.aci.number.NumberEvaluator;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

/**
 * 优化 ACI NumberEvaluator（M1）：
 * 1. function() 边界求解消除双 Stream 分配，遇到 UNKNOWN 立即早退。
 * 2. distribution() 在 NumberView.compute 作用域内复用已算分布，消除格式化与图表阶段的双重计算。
 */
@Mixin(value = NumberEvaluator.class, remap = false)
public abstract class MixinNumberEvaluator {
    @Inject(method = "function", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastFunctionBounds(NumberExpr.Fn f, CallbackInfoReturnable<NumberInterval> cir) {
        if (!AlioptConfig.enableNumberExprOpt()) {
            return;
        }
        NumberFunction function = f.function();
        if (function == null) {
            cir.setReturnValue(NumberInterval.UNKNOWN);
            return;
        }
        List<NumberExpr> rawArgs = f.args();
        NumberExpr expanded = function.expand(rawArgs);
        if (expanded != null) {
            cir.setReturnValue(NumberEvaluator.bounds(expanded));
            return;
        }
        int size = rawArgs.size();
        ArrayList<NumberInterval> args = new ArrayList<>(size);
        for (int i = 0; i < size; ++i) {
            NumberInterval bound = NumberEvaluator.bounds(rawArgs.get(i));
            if (bound.isUnknown()) {
                cir.setReturnValue(NumberInterval.UNKNOWN);
                return;
            }
            args.add(bound);
        }
        cir.setReturnValue(function.bounds(args));
    }

    @Inject(method = "distribution", at = @At("HEAD"), cancellable = true)
    private static void aliopt$cachedDistributionHead(NumberExpr expr, CallbackInfoReturnable<@Nullable NumberDistribution> cir) {
        if (!AlioptConfig.enableNumberExprOpt() || expr instanceof NumberExpr.Const) {
            return;
        }
        Object cached = NumberEvalCache.getCachedDistribution(expr);
        if (cached != null) {
            cir.setReturnValue(cached == NumberEvalCache.NULL_SENTINEL ? null : (NumberDistribution) cached);
        }
    }

    @Inject(method = "distribution", at = @At("RETURN"))
    private static void aliopt$cachedDistributionReturn(NumberExpr expr, CallbackInfoReturnable<@Nullable NumberDistribution> cir) {
        if (!AlioptConfig.enableNumberExprOpt() || expr instanceof NumberExpr.Const) {
            return;
        }
        NumberEvalCache.putCachedDistribution(expr, cir.getReturnValue());
    }
}
