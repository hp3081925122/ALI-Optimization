package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 LootItemConditionalFunction 内部条件数组字段。
 */
@Mixin(LootItemConditionalFunction.class)
public interface LootItemConditionalFunctionAccessor {
    @Accessor("predicates")
    LootItemCondition[] aliopt$getPredicates();
}
