package com.hp.aliopt.mixin.accessor;

import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.loot.LootTableIdCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 LootTableIdCondition 的目标战利品表 ID。
 */
@Mixin(LootTableIdCondition.class)
public interface LootTableIdConditionAccessor {
    @Accessor("targetLootTableId")
    ResourceLocation aliopt$getTargetLootTableId();
}
