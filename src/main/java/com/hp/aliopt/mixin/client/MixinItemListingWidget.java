package com.hp.aliopt.mixin.client;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.api.IWidget;
import com.yanny.aci.tooltip.TooltipLine;
import com.yanny.ali.plugin.client.widget.trades.ItemListingWidget;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 优化 ItemListingWidget.getTooltipLines（H1）：
 * 单命中时零分配直接透传子控件返回的不可变提示列表引用，确保 ScrollableTooltip 排版缓存 100% 命中。
 */
@Mixin(value = ItemListingWidget.class, remap = false)
public abstract class MixinItemListingWidget {
    @Shadow
    @Final
    private List<IWidget> widgets;

    @Inject(method = "getTooltipLines", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetTooltipLines(int mouseX, int mouseY, CallbackInfoReturnable<List<TooltipLine>> cir) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        List<TooltipLine> single = null;
        ArrayList<TooltipLine> merged = null;
        for (int i = 0, size = this.widgets.size(); i < size; ++i) {
            IWidget widget = this.widgets.get(i);
            if (!widget.getRect().contains(mouseX, mouseY)) {
                continue;
            }
            List<TooltipLine> lines = widget.getTooltipLines(mouseX, mouseY);
            if (lines.isEmpty()) {
                continue;
            }
            if (merged != null) {
                merged.addAll(lines);
            } else if (single == null) {
                single = lines;
            } else {
                merged = new ArrayList<>(single.size() + lines.size());
                merged.addAll(single);
                merged.addAll(lines);
                single = null;
            }
        }
        if (merged != null) {
            cir.setReturnValue(merged);
        } else if (single != null) {
            cir.setReturnValue(single);
        } else {
            cir.setReturnValue(Collections.emptyList());
        }
    }
}
