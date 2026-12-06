package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.predicates.CompositeLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * 访问 AllOfCondition / AnyOfCondition 基类的子条件列表。
 */
@Mixin(CompositeLootItemCondition.class)
public interface CompositeConditionAccessor {
    @Accessor("terms")
    List<LootItemCondition> aliopt$getTerms();
}
