package com.hp.aliopt.mixin.accessor;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.common.loot.LootTableIdCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 Forge LootTableIdCondition 内部的目标战利品表 ID 字段。
 */
@Mixin(value = LootTableIdCondition.class, remap = false)
public interface LootTableIdConditionAccessor {
    @Accessor("targetLootTableId")
    ResourceLocation aliopt$getTargetLootTableId();
}
