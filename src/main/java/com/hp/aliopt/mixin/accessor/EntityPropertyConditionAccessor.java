package com.hp.aliopt.mixin.accessor;

import net.minecraft.advancements.critereon.EntityPredicate;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemEntityPropertyCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 LootItemEntityPropertyCondition 内部实体谓词与目标字段。
 */
@Mixin(LootItemEntityPropertyCondition.class)
public interface EntityPropertyConditionAccessor {
    @Accessor("predicate")
    EntityPredicate aliopt$getPredicate();

    @Accessor("entityTarget")
    LootContext.EntityTarget aliopt$getEntityTarget();
}
