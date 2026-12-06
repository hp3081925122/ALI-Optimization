package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * 访问 LootItemConditionalFunction 的受保护条件列表字段。
 */
@Mixin(LootItemConditionalFunction.class)
public interface LootItemConditionalFunctionAccessor {
    @Accessor("predicates")
    List<LootItemCondition> aliopt$getPredicates();
}
