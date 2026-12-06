package com.hp.aliopt.mixin.client;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ClientRenderOptHelper;
import com.yanny.aci.api.Rect;
import com.yanny.aci.compatibility.AbstractScrollWidget;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 在 AbstractScrollWidget.drawContents 渲染内容期间向 ClientRenderOptHelper 透传当前内容空间可见视口范围（H2），
 * 供深层嵌套的 CoreListWidget 树执行精确视口裁切。
 */
@Mixin(value = AbstractScrollWidget.class, remap = false)
public abstract class MixinAbstractScrollWidget {
    @Shadow
    @Final
    protected Rect rect;

    @Shadow
    public abstract float getScrollAmountX();

    @Shadow
    public abstract float getScrollAmountY();

    @Shadow
    private int getViewportWidth() {
        throw new AssertionError();
    }

    @Shadow
    private int getViewportHeight() {
        throw new AssertionError();
    }

    @Redirect(
            method = "drawContents",
            at = @At(value = "INVOKE", target = "Lcom/yanny/aci/compatibility/AbstractScrollWidget;renderWidgets(Lnet/minecraft/client/gui/GuiGraphicsExtractor;DD)V")
    )
    private void aliopt$renderWidgetsWithViewport(AbstractScrollWidget instance, GuiGraphicsExtractor guiGraphics, double mouseX, double mouseY) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            instance.renderWidgets(guiGraphics, mouseX, mouseY);
            return;
        }
        int scrollX = (int) Math.floor(this.getScrollAmountX());
        int scrollY = (int) Math.floor(this.getScrollAmountY());
        int minX = this.rect.x() + scrollX - 32;
        int minY = this.rect.y() + scrollY - 32;
        int maxX = this.rect.x() + scrollX + this.getViewportWidth() + 32;
        int maxY = this.rect.y() + scrollY + this.getViewportHeight() + 32;
        ClientRenderOptHelper.pushViewport(minX, minY, maxX, maxY);
        try {
            instance.renderWidgets(guiGraphics, mouseX, mouseY);
        } finally {
            ClientRenderOptHelper.popViewport();
        }
    }
}
