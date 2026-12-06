package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * 访问 LootPool 内部的条目、函数与条件列表。
 */
@Mixin(LootPool.class)
public interface LootPoolAccessor {
    @Accessor("entries")
    List<LootPoolEntryContainer> aliopt$getEntries();

    @Accessor("functions")
    List<LootItemFunction> aliopt$getFunctions();

    @Accessor("conditions")
    List<LootItemCondition> aliopt$getConditions();
}
