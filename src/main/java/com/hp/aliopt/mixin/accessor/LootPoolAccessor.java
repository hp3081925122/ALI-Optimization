package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.providers.number.NumberProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 LootPool 内部条目、条件、函数与抽取次数提供器字段。
 */
@Mixin(LootPool.class)
public interface LootPoolAccessor {
    @Accessor("entries")
    LootPoolEntryContainer[] aliopt$getEntries();

    @Accessor("conditions")
    LootItemCondition[] aliopt$getConditions();

    @Accessor("functions")
    LootItemFunction[] aliopt$getFunctions();

    @Accessor("rolls")
    NumberProvider aliopt$getRolls();

    @Accessor("bonusRolls")
    NumberProvider aliopt$getBonusRolls();
}
