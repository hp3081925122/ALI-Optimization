package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.predicates.CompositeLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 CompositeLootItemCondition（AllOfCondition / AnyOfCondition）内部子条件数组。
 */
@Mixin(CompositeLootItemCondition.class)
public interface CompositeConditionAccessor {
    @Accessor("terms")
    LootItemCondition[] aliopt$getTerms();
}
