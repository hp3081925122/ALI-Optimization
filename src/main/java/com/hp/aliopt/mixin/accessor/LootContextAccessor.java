package com.hp.aliopt.mixin.accessor;

import net.minecraft.core.HolderGetter;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.Set;

/**
 * 访问 LootContext 包级构造器与已访问元素集合。
 */
@Mixin(LootContext.class)
public interface LootContextAccessor {
    @Invoker("<init>")
    static LootContext aliopt$create(LootParams params, RandomSource random, HolderGetter.Provider resolver) {
        throw new AssertionError();
    }

    @Accessor("visitedElements")
    Set<?> aliopt$getVisitedElements();
}
