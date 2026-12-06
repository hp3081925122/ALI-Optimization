package com.hp.aliopt.mixin.accessor;

import com.mojang.datafixers.util.Either;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.NestedLootTable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 NestedLootTable 的嵌套内容字段。
 */
@Mixin(NestedLootTable.class)
public interface NestedLootTableAccessor {
    @Accessor("contents")
    Either<ResourceKey<LootTable>, LootTable> aliopt$getContents();
}
