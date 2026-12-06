package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.level.storage.loot.entries.CompositeEntryBase;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问原版 CompositeEntryBase 内部子条目数组（供战利品表物品零解析快速提取使用）。
 */
@Mixin(CompositeEntryBase.class)
public interface CompositeEntryBaseAccessor {
    @Accessor("children")
    LootPoolEntryContainer[] aliopt$getChildren();
}
