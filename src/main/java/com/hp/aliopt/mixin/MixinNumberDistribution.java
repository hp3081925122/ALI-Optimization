package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.NumberDistributionInvoker;
import com.yanny.aci.api.NumberDistribution;
import com.yanny.aci.api.NumberMode;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * 优化 ACI NumberDistribution（M1）：
 * 1. plus() 对单点分布直接走 O(N) affine 平移，并在卷积循环中超 MAX_ATOMS 时立即早停，根除 1024x1024 卡顿尖刺。
 * 2. discreteMode() 将 3 遍 Stream 合并为单遍循环。
 * 3. 对不可变 NumberDistribution 实例缓存 mode() 计算结果，避免同一分布重复求解众数。
 */
@Mixin(value = NumberDistribution.class, remap = false)
public abstract class MixinNumberDistribution {
    @Shadow
    @Final
    private TreeMap<Double, Double> atoms;

    @Shadow
    @Final
    @Nullable
    private NumberDistribution.Density density;

    @Shadow
    public abstract NumberDistribution affine(double scale, double offset);

    @Shadow
    private static void put(TreeMap<Double, Double> atoms, double value, double probability) {
        throw new AssertionError();
    }

    @Unique
    @Nullable
    private Optional<NumberMode> aliopt$cachedMode;

    @Inject(method = "plus", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastPlus(NumberDistribution other, CallbackInfoReturnable<@Nullable NumberDistribution> cir) {
        if (!AlioptConfig.enableNumberExprOpt()) {
            return;
        }
        // 单个取值也可能只有部分概率质量，此时平移会丢失权重。
        if (this.density == null && this.atoms.size() == 1 && this.atoms.get(this.atoms.firstKey()) == 1.0) {
            cir.setReturnValue(other.affine(1.0, this.atoms.firstKey()));
            return;
        }
        MixinNumberDistribution otherMixin = (MixinNumberDistribution) (Object) other;
        if (otherMixin.density == null && otherMixin.atoms.size() == 1 && otherMixin.atoms.get(otherMixin.atoms.firstKey()) == 1.0) {
            cir.setReturnValue(this.affine(1.0, otherMixin.atoms.firstKey()));
            return;
        }
        if (this.density != null && otherMixin.density != null) {
            cir.setReturnValue(null);
            return;
        }
        // 当两离散集合乘积可能超限时先做早停卷积预检，避免百万次 TreeMap.merge 后再丢弃
        if (this.atoms.size() * otherMixin.atoms.size() > NumberDistribution.MAX_ATOMS) {
            TreeMap<Double, Double> probe = new TreeMap<>();
            for (Map.Entry<Double, Double> x : this.atoms.entrySet()) {
                double xv = x.getKey();
                double xp = x.getValue();
                for (Map.Entry<Double, Double> y : otherMixin.atoms.entrySet()) {
                    put(probe, xv + y.getKey(), xp * y.getValue());
                    if (probe.size() > NumberDistribution.MAX_ATOMS) {
                        cir.setReturnValue(null);
                        return;
                    }
                }
            }
            if (this.density == null && otherMixin.density == null) {
                cir.setReturnValue(NumberDistributionInvoker.aliopt$fromAtoms(probe, null));
            }
        }
    }

    @Inject(method = "mixture", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastMixtureEarlyAbort(java.util.List<NumberDistribution.Weight> parts, CallbackInfoReturnable<@Nullable NumberDistribution> cir) {
        if (!AlioptConfig.enableNumberExprOpt() || parts.size() <= 1) {
            return;
        }
        int totalAtomsUpper = 0;
        boolean discrete = true;
        for (int i = 0; i < parts.size(); ++i) {
            NumberDistribution d = parts.get(i).distribution();
            if (d == null) {
                cir.setReturnValue(null);
                return;
            }
            MixinNumberDistribution part = (MixinNumberDistribution) (Object) d;
            totalAtomsUpper += part.atoms.size();
            discrete &= part.density == null;
        }
        if (totalAtomsUpper > NumberDistribution.MAX_ATOMS) {
            TreeMap<Double, Double> probe = new TreeMap<>();
            for (int i = 0; i < parts.size(); ++i) {
                NumberDistribution.Weight part = parts.get(i);
                TreeMap<Double, Double> partAtoms = ((MixinNumberDistribution) (Object) part.distribution()).atoms;
                double w = part.weight();
                for (Map.Entry<Double, Double> e : partAtoms.entrySet()) {
                    put(probe, e.getKey(), e.getValue() * w);
                    if (probe.size() > NumberDistribution.MAX_ATOMS) {
                        cir.setReturnValue(null);
                        return;
                    }
                }
            }
            if (discrete) {
                cir.setReturnValue(NumberDistributionInvoker.aliopt$fromAtoms(probe, null));
            }
        }
    }

    @Inject(method = "mode", at = @At("HEAD"), cancellable = true)
    private void aliopt$cachedModeHead(CallbackInfoReturnable<Optional<NumberMode>> cir) {
        if (AlioptConfig.enableNumberExprOpt() && this.aliopt$cachedMode != null) {
            cir.setReturnValue(this.aliopt$cachedMode);
        }
    }

    @Inject(method = "mode", at = @At("RETURN"))
    private void aliopt$cachedModeReturn(CallbackInfoReturnable<Optional<NumberMode>> cir) {
        if (AlioptConfig.enableNumberExprOpt() && cir.getReturnValue() != null) {
            this.aliopt$cachedMode = cir.getReturnValue();
        }
    }

    @Inject(method = "discreteMode", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastDiscreteMode(boolean requireDifference, CallbackInfoReturnable<Optional<NumberMode>> cir) {
        if (!AlioptConfig.enableNumberExprOpt()) {
            return;
        }
        if (this.atoms.isEmpty()) {
            cir.setReturnValue(Optional.empty());
            return;
        }
        double max = Double.NEGATIVE_INFINITY;
        double min = Double.POSITIVE_INFINITY;
        boolean integers = true;
        for (Map.Entry<Double, Double> entry : this.atoms.entrySet()) {
            double k = entry.getKey();
            double p = entry.getValue();
            if (p > max) {
                max = p;
            }
            if (p < min) {
                min = p;
            }
            if (integers && k != Math.rint(k)) {
                integers = false;
            }
        }
        if (requireDifference && max - min <= 1.0E-6 * max) {
            cir.setReturnValue(Optional.empty());
            return;
        }
        double first = 0.0;
        double last = 0.0;
        boolean started = false;
        boolean ended = false;
        double threshold = 1.0E-6 * max;
        for (Map.Entry<Double, Double> entry : this.atoms.entrySet()) {
            double k = entry.getKey();
            boolean best = max - entry.getValue() <= threshold;
            if (best && (ended || (started && integers && k - last > 1.0))) {
                cir.setReturnValue(Optional.empty());
                return;
            }
            if (best) {
                if (!started) {
                    first = k;
                    started = true;
                }
                last = k;
            } else if (started) {
                ended = true;
            }
        }
        cir.setReturnValue(Optional.of(new NumberMode(first, last, max)));
    }
}
