package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * 访问 LootPoolSingletonContainer 的函数列表。
 */
@Mixin(LootPoolSingletonContainer.class)
public interface LootPoolSingletonAccessor {
    @Accessor("functions")
    List<LootItemFunction> aliopt$getFunctions();

    @Accessor("quality")
    int aliopt$getQuality();
}
