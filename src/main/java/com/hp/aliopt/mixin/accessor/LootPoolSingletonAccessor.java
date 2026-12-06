package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 LootPoolSingletonContainer 内部函数数组字段。
 */
@Mixin(LootPoolSingletonContainer.class)
public interface LootPoolSingletonAccessor {
    @Accessor("functions")
    LootItemFunction[] aliopt$getFunctions();

    @Accessor("quality")
    int aliopt$getQuality();
}
