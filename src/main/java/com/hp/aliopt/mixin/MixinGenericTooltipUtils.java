package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ParseOptHelper;
import com.yanny.aci.tooltip.TooltipBuilder;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.plugin.server.GenericTooltipUtils;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 以 O(1) 反向哈希索引替代 GenericTooltipUtils.getRegistryTooltip 的全注册表流扫描。
 */
@Mixin(value = GenericTooltipUtils.class, remap = false)
public abstract class MixinGenericTooltipUtils {
    @Inject(method = "getRegistryTooltip", at = @At("HEAD"), cancellable = true)
    private static <V, T extends Registry<V>> void aliopt$fastRegistryTooltip(
            IServerUtils utils,
            ResourceKey<T> registry,
            V value,
            CallbackInfoReturnable<TooltipBuilder> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        ResourceKey<?> key = ParseOptHelper.findRegistryKey(utils.lookupProvider(), registry, value);
        if (key != null) {
            cir.setReturnValue(utils.getValueTooltip(utils, key));
        } else {
            cir.setReturnValue(TooltipBuilder.empty());
        }
    }
}
