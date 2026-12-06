package com.hp.aliopt.mixin.accessor;

import net.minecraft.util.RandomSource;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootDataResolver;
import net.minecraft.world.level.storage.loot.LootParams;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.Set;

/**
 * 访问 LootContext 内部 visitedElements 集合与包级构造器，供快速探测器复用单例上下文。
 */
@Mixin(LootContext.class)
public interface LootContextAccessor {
    @Accessor("visitedElements")
    Set<LootContext.VisitedEntry<?>> aliopt$getVisitedElements();

    @Invoker("<init>")
    static LootContext aliopt$create(LootParams params, RandomSource random, LootDataResolver resolver) {
        throw new AssertionError();
    }
}
