package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 1.20.1 LootItemRandomChanceCondition 的概率字段。
 */
@Mixin(LootItemRandomChanceCondition.class)
public interface RandomChanceConditionAccessor {
    @Accessor("probability")
    float aliopt$getProbability();
}
