package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * 访问 LootPoolEntryContainer 的条件列表。
 */
@Mixin(LootPoolEntryContainer.class)
public interface LootPoolEntryAccessor {
    @Accessor("conditions")
    List<LootItemCondition> aliopt$getConditions();
}
