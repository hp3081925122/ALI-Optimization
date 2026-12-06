package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 LootPoolEntryContainer 内部条件数组字段。
 */
@Mixin(LootPoolEntryContainer.class)
public interface LootPoolEntryAccessor {
    @Accessor("conditions")
    LootItemCondition[] aliopt$getConditions();
}
