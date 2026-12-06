package com.hp.aliopt.mixin.client;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ClientRenderOptHelper;
import com.yanny.aci.compatibility.ScrollableTooltip;
import com.yanny.aci.tooltip.TooltipLine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * 为 ScrollableTooltip.getLayout 提供跨实例排版缓存（C1）：
 * 即使 JEI / EMI / REI 每帧重新 new ScrollableTooltip(lines)，只要 lines 引用、字体与窗口尺寸不变即可 O(1) 复用排版结果。
 */
@Mixin(value = ScrollableTooltip.class, remap = false)
public abstract class MixinScrollableTooltip {
    @Shadow
    @Final
    private List<TooltipLine> lines;

    @Shadow
    private int getCapacity(Font font) {
        throw new AssertionError();
    }

    @Unique
    private int aliopt$pendingWrapWidth;

    @Unique
    private int aliopt$pendingCapacity;

    @Inject(method = "getLayout", at = @At("HEAD"), cancellable = true)
    private void aliopt$cachedGetLayoutHead(Font font, CallbackInfoReturnable<Object> cir) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        int wrapWidth = Math.max(1, Minecraft.getInstance().getWindow().getGuiScaledWidth() - 8);
        int capacity = this.getCapacity(font);
        this.aliopt$pendingWrapWidth = wrapWidth;
        this.aliopt$pendingCapacity = capacity;
        Object cached = ClientRenderOptHelper.getCachedScrollLayout(this.lines, font, wrapWidth, capacity);
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "getLayout", at = @At("RETURN"))
    private void aliopt$cachedGetLayoutReturn(Font font, CallbackInfoReturnable<Object> cir) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        Object result = cir.getReturnValue();
        if (result != null) {
            ClientRenderOptHelper.putCachedScrollLayout(
                    this.lines,
                    font,
                    this.aliopt$pendingWrapWidth,
                    this.aliopt$pendingCapacity,
                    result
            );
        }
    }
}
