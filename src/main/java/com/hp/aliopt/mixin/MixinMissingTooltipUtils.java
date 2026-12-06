package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ParseOptHelper;
import com.mojang.serialization.DynamicOps;
import com.yanny.ali.plugin.server.MissingTooltipUtils;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.RegistryOps;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 复用 MissingTooltipUtils 中反复创建的 RegistryOps<JsonElement>，减少模组自定义战利品函数/条件/消耗效果/槽位来源自动探测时的重复分配。
 */
@Mixin(value = MissingTooltipUtils.class, remap = false)
public abstract class MixinMissingTooltipUtils {
    @Redirect(
            method = {
                    "getMissingEntryTooltip",
                    "getMissingFunctionTooltip",
                    "getMissingConditionTooltip",
                    "getMissingIngredientTooltip",
                    "getMissingEntitySubPredicateTooltip",
                    "getMissingDataComponentTypeTooltip",
                    "getMissingConsumableEffectTooltip",
                    "getMissingSlotSourceTooltip"
            },
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/resources/RegistryOps;create(Lcom/mojang/serialization/DynamicOps;Lnet/minecraft/core/HolderLookup$Provider;)Lnet/minecraft/resources/RegistryOps;"
            )
    )
    private static <T> RegistryOps<T> aliopt$reuseRegistryOps(DynamicOps<T> ops, HolderLookup.Provider provider) {
        if (AlioptConfig.enableParseAndEncodeOpt()) {
            return ParseOptHelper.getRegistryOps(ops, provider);
        }
        return RegistryOps.create(ops, provider);
    }
}
