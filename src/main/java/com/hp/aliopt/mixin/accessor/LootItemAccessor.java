package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.item.Item;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 LootItem 内部物品字段。
 */
@Mixin(LootItem.class)
public interface LootItemAccessor {
    @Accessor("item")
    Item aliopt$getItem();
}
