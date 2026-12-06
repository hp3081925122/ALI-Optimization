package com.hp.aliopt.mixin;

import com.hp.aliopt.opt.GlmOptimizationEngine;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.plugin.glm.ILootContextPreparer;
import com.yanny.ali.plugin.glm.LootPage;
import com.yanny.ali.plugin.glm.Verdict;
import net.minecraft.world.level.storage.loot.LootDataResolver;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * 拦截 ALI 内部的 LootContextProbe.probe，命中 ParamSet 纯条件缓存或零分配复用 LootContext。
 */
@Mixin(targets = "com.yanny.ali.plugin.glm.LootContextProbe", remap = false)
public abstract class MixinLootContextProbe {
    @Inject(method = "probe", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastProbe(
            IServerUtils utils,
            LootItemCondition condition,
            LootPage page,
            List<ILootContextPreparer> preparers,
            LootDataResolver lootData,
            CallbackInfoReturnable<Verdict> cir
    ) {
        Verdict fast = GlmOptimizationEngine.tryFastProbe(condition, page);
        if (fast != null) {
            cir.setReturnValue(fast);
        }
    }
}
