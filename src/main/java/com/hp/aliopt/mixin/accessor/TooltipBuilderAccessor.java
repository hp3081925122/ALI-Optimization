package com.hp.aliopt.mixin.accessor;

import com.yanny.aci.tooltip.TooltipBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 TooltipBuilder 内部强制空标志，用于 add(TooltipBuilder) 空节点短路（S2）。
 */
@Mixin(value = TooltipBuilder.class, remap = false)
public interface TooltipBuilderAccessor {
    @Accessor("isEmptyForced")
    boolean aliopt$isEmptyForced();
}
