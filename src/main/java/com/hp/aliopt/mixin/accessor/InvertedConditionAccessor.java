package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 InvertedLootItemCondition 内部被取反的子条件字段。
 */
@Mixin(InvertedLootItemCondition.class)
public interface InvertedConditionAccessor {
    @Accessor("term")
    LootItemCondition aliopt$getTerm();
}
