package com.hp.aliopt.mixin.client;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ClientRenderOptHelper;
import com.yanny.aci.tooltip.CoreTooltipUtils;
import com.yanny.aci.tooltip.NumberOptions;
import com.yanny.aci.tooltip.TooltipLine;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.aci.tooltip.TooltipStyle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * 为 CoreTooltipUtils.toLines 单节点与列表两个重载提供有界 LRU 缓存（C1 & H1），
 * 返回稳定的不可变列表引用以便 ScrollableTooltip 复用跨帧排版并让 equals 引用短路。
 */
@Mixin(value = CoreTooltipUtils.class, remap = false)
public abstract class MixinCoreTooltipUtils {
    @Inject(
            method = "toLines(Lcom/yanny/aci/tooltip/TooltipNode;IZLcom/yanny/aci/tooltip/TooltipStyle;Lcom/yanny/aci/tooltip/NumberOptions;)Ljava/util/List;",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void aliopt$cachedToLines(
            TooltipNode tooltip,
            int pad,
            boolean showAdvancedTooltip,
            TooltipStyle style,
            NumberOptions options,
            CallbackInfoReturnable<List<TooltipLine>> cir
    ) {
        if (AlioptConfig.enableClientRenderOpt()) {
            cir.setReturnValue(ClientRenderOptHelper.getOrComputeTooltipLines(tooltip, pad, showAdvancedTooltip, style, options));
        }
    }

    @Inject(
            method = "toLines(Ljava/util/List;IZLcom/yanny/aci/tooltip/TooltipStyle;Lcom/yanny/aci/tooltip/NumberOptions;)Ljava/util/List;",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void aliopt$cachedToLinesList(
            List<TooltipNode> tooltip,
            int pad,
            boolean showAdvancedTooltip,
            TooltipStyle style,
            NumberOptions options,
            CallbackInfoReturnable<List<TooltipLine>> cir
    ) {
        if (AlioptConfig.enableClientRenderOpt()) {
            cir.setReturnValue(ClientRenderOptHelper.getOrComputeTooltipLines(tooltip, pad, showAdvancedTooltip, style, options));
        }
    }
}
