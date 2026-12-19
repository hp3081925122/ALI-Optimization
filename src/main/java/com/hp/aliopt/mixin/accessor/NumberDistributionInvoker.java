package com.hp.aliopt.mixin.accessor;

import com.yanny.aci.api.NumberDistribution;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.TreeMap;

/** 复用已经按上游舍入规则合并完成的离散概率表。 */
@Mixin(value = NumberDistribution.class, remap = false)
public interface NumberDistributionInvoker {
    @Invoker("<init>")
    static NumberDistribution aliopt$fromAtoms(TreeMap<Double, Double> atoms, @Nullable NumberDistribution.Density density) {
        throw new AssertionError();
    }
}
