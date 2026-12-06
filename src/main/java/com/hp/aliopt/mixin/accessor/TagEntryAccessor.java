package com.hp.aliopt.mixin.accessor;

import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.storage.loot.entries.TagEntry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问原版 TagEntry 内部物品标签字段（供战利品表物品零解析快速提取使用）。
 */
@Mixin(TagEntry.class)
public interface TagEntryAccessor {
    @Accessor("tag")
    TagKey<Item> aliopt$getTag();
}
