package com.hp.aliopt.mixin.accessor;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.entries.LootTableReference;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 1.20.1 LootTableReference 内部被引用的战利品表 ID 字段。
 */
@Mixin(LootTableReference.class)
public interface LootTableReferenceAccessor {
    @Accessor("name")
    ResourceLocation aliopt$getName();
}
