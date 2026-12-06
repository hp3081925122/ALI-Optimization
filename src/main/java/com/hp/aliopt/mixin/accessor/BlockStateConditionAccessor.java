package com.hp.aliopt.mixin.accessor;

import net.minecraft.advancements.critereon.StatePropertiesPredicate;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.loot.predicates.LootItemBlockStatePropertyCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 LootItemBlockStatePropertyCondition 内部目标方块与属性谓词字段。
 */
@Mixin(LootItemBlockStatePropertyCondition.class)
public interface BlockStateConditionAccessor {
    @Accessor("block")
    Block aliopt$getBlock();

    @Accessor("properties")
    StatePropertiesPredicate aliopt$getProperties();
}
