package com.hp.aliopt.mixin.client;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.compatibility.RenderingUtils;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 优化 RenderingUtils.blitRepeating（H2）：
 * 当目标尺寸不超过源图切片尺寸时直接执行单次 blit，跳过 Divisor 对象创建与双重循环。
 */
@Mixin(value = RenderingUtils.class, remap = false)
public abstract class MixinRenderingUtils {
    @Inject(method = "blitRepeating", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastBlitRepeating(
            GuiGraphics guiGraphics,
            ResourceLocation pAtlasLocation,
            int pTargetX,
            int pTargetY,
            int pTargetWidth,
            int pTargetHeight,
            int pSourceX,
            int pSourceY,
            int pSourceWidth,
            int pSourceHeight,
            CallbackInfo ci
    ) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        if (pTargetWidth > 0 && pTargetHeight > 0 && pTargetWidth <= pSourceWidth && pTargetHeight <= pSourceHeight) {
            int k = (pSourceWidth - pTargetWidth) / 2;
            int j1 = (pSourceHeight - pTargetHeight) / 2;
            guiGraphics.blit(pAtlasLocation, pTargetX, pTargetY, pSourceX + k, pSourceY + j1, pTargetWidth, pTargetHeight);
            ci.cancel();
        }
    }
}
