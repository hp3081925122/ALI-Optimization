package com.hp.aliopt.mixin.client.jei;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.api.NumberInterval;
import com.yanny.aci.api.Rect;
import com.yanny.ali.jei.compatibility.jei.JeiLootSlotWidget;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenPosition;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3x2fStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Function;

/**
 * 优化 JEI 战利品槽位控件的 60FPS 绘制路径（C2）：
 * 1. 缓存上次展示的 ItemStack 引用，未轮播切换时完全跳过 countGetter 调用。
 * 2. 缓存数量文本渲染宽度与 ScreenPosition 实例，消除逐帧重复 font.width 测量与对象分配。
 */
@Mixin(value = JeiLootSlotWidget.class, remap = false)
public abstract class MixinJeiLootSlotWidget {
    @Shadow
    @Final
    private Rect rect;

    @Shadow
    @Final
    private IRecipeSlotDrawable slotDrawable;

    @Shadow
    @Final
    private Function<ItemStack, NumberInterval> countGetter;

    @Shadow
    @Nullable
    private Component count;

    @Shadow
    private boolean isRange;

    @Shadow
    private void setCount(NumberInterval count) {
        throw new AssertionError();
    }

    @Unique
    @Nullable
    private ScreenPosition aliopt$cachedPosition;

    @Unique
    private boolean aliopt$hasLastDisplayed;

    @Unique
    @Nullable
    private ItemStack aliopt$lastDisplayed;

    @Unique
    @Nullable
    private Component aliopt$cachedCountText;

    @Unique
    @Nullable
    private Font aliopt$cachedCountFont;

    @Unique
    private int aliopt$cachedCountWidth;

    @Inject(method = "getPosition", at = @At("HEAD"), cancellable = true)
    private void aliopt$cachedGetPosition(CallbackInfoReturnable<ScreenPosition> cir) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        ScreenPosition pos = this.aliopt$cachedPosition;
        if (pos == null) {
            pos = new ScreenPosition(this.rect.x(), this.rect.y());
            this.aliopt$cachedPosition = pos;
        }
        cir.setReturnValue(pos);
    }

    @SuppressWarnings("removal")
    @Inject(method = "drawWidget", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastDrawWidget(GuiGraphicsExtractor guiGraphics, double mouseX, double mouseY, CallbackInfo ci) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        Matrix3x2fStack stack = guiGraphics.pose();
        stack.translate(1.0f, 1.0f);
        this.slotDrawable.draw(guiGraphics);
        stack.translate(-1.0f, -1.0f);

        ItemStack displayed = this.slotDrawable.getDisplayedItemStack().orElse(ItemStack.EMPTY);
        if (!this.aliopt$hasLastDisplayed || displayed != this.aliopt$lastDisplayed) {
            this.aliopt$lastDisplayed = displayed;
            this.aliopt$hasLastDisplayed = true;
            this.setCount(this.countGetter.apply(displayed));
        }

        Component countText = this.count;
        if (countText != null) {
            Font font = Minecraft.getInstance().font;
            if (countText != this.aliopt$cachedCountText || font != this.aliopt$cachedCountFont) {
                this.aliopt$cachedCountText = countText;
                this.aliopt$cachedCountFont = font;
                this.aliopt$cachedCountWidth = font.width(countText);
            }
            int negWidth = -this.aliopt$cachedCountWidth;
            stack.pushMatrix();
            stack.translate((float) this.rect.x(), (float) this.rect.y());
            if (this.isRange) {
                stack.translate(17.0f, 13.0f);
                stack.pushMatrix();
                stack.scale(0.5f);
                guiGraphics.text(font, countText, negWidth, 0, -1, false);
                stack.popMatrix();
            } else {
                stack.translate(18.0f, 10.0f);
                guiGraphics.text(font, countText, negWidth, 0, -1, true);
            }
            stack.popMatrix();
        }
        ci.cancel();
    }
}
