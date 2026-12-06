package com.hp.aliopt.mixin.client.jei;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.api.Rect;
import com.yanny.aci.compatibility.AbstractScrollWidget;
import com.yanny.ali.jei.compatibility.jei.JeiLootSlotWidget;
import com.yanny.ali.jei.compatibility.jei.JeiScrollWidget;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.inputs.RecipeSlotUnderMouse;
import mezz.jei.api.gui.widgets.IRecipeWidget;
import mezz.jei.api.gui.widgets.ISlottedRecipeWidget;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenPosition;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Optional;

/**
 * 优化 JeiScrollWidget 几何缓存与鼠标命中裁剪（M7）：
 * 1. 构造期缓存 ScreenRectangle、ScreenPosition 与扁平控件数组，消除每帧重复 new 与 LinkedList 指针跳转。
 * 2. 在 getSlotUnderMouse 与 getTooltip 中按调整后鼠标坐标预过滤 JeiLootSlotWidget，跳过远离鼠标的数百个槽位。
 */
@Mixin(value = JeiScrollWidget.class, remap = false)
public abstract class MixinJeiScrollWidget extends AbstractScrollWidget {
    @Shadow
    @Final
    private List<IRecipeWidget> widgets;

    @Unique
    private ScreenRectangle aliopt$cachedArea;

    @Unique
    private ScreenPosition aliopt$cachedPosition;

    @Unique
    private IRecipeWidget[] aliopt$widgetArray;

    protected MixinJeiScrollWidget(Rect rect, int contentWidth, int contentHeight) {
        super(rect, contentWidth, contentHeight);
    }

    @Inject(method = "<init>", at = @At("TAIL"))
    private void aliopt$cacheGeometry(Rect rect, int contentWidth, int contentHeight, List<IRecipeWidget> widgets, CallbackInfo ci) {
        this.aliopt$cachedArea = new ScreenRectangle(this.rect.x(), this.rect.y(), this.rect.width(), this.rect.height());
        this.aliopt$cachedPosition = new ScreenPosition(this.rect.x(), this.rect.y());
        this.aliopt$widgetArray = this.widgets.toArray(new IRecipeWidget[0]);
    }

    @Inject(method = "getArea", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetArea(CallbackInfoReturnable<ScreenRectangle> cir) {
        if (AlioptConfig.enableClientRenderOpt() && this.aliopt$cachedArea != null) {
            cir.setReturnValue(this.aliopt$cachedArea);
        }
    }

    @Inject(method = "getPosition", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetPosition(CallbackInfoReturnable<ScreenPosition> cir) {
        if (AlioptConfig.enableClientRenderOpt() && this.aliopt$cachedPosition != null) {
            cir.setReturnValue(this.aliopt$cachedPosition);
        }
    }

    @Inject(method = "getSlotUnderMouse", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetSlotUnderMouse(double mouseX, double mouseY, CallbackInfoReturnable<Optional<RecipeSlotUnderMouse>> cir) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        if (!this.isMouseOverContent(mouseX, mouseY)) {
            cir.setReturnValue(Optional.empty());
            return;
        }
        float scrollAmountX = this.getScrollAmountX();
        float scrollAmountY = this.getScrollAmountY();
        double adjX = mouseX + (double) scrollAmountX;
        double adjY = mouseY + (double) scrollAmountY;
        IRecipeWidget[] array = this.aliopt$widgetArray;
        for (int i = 0; i < array.length; ++i) {
            IRecipeWidget widget = array[i];
            if (!(widget instanceof ISlottedRecipeWidget slottedWidget)) {
                continue;
            }
            if (widget instanceof JeiLootSlotWidget) {
                ScreenPosition pos = widget.getPosition();
                if (adjX < (double) (pos.x() - 2) || adjX > (double) (pos.x() + 20)
                        || adjY < (double) (pos.y() - 2) || adjY > (double) (pos.y() + 20)) {
                    continue;
                }
            }
            Optional<RecipeSlotUnderMouse> slotUnderMouse = slottedWidget.getSlotUnderMouse(adjX, adjY);
            if (slotUnderMouse.isPresent()) {
                cir.setReturnValue(Optional.of(new RecipeSlotUnderMouse(
                        slotUnderMouse.get().slot(),
                        (int) (1.0f - scrollAmountX),
                        (int) (1.0f - scrollAmountY)
                )));
                return;
            }
        }
        cir.setReturnValue(Optional.empty());
    }

    @Inject(method = "getTooltip", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetTooltip(ITooltipBuilder tooltip, double mouseX, double mouseY, CallbackInfo ci) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        if (!this.isMouseOverContent(mouseX, mouseY)) {
            ci.cancel();
            return;
        }
        float scrollAmountX = this.getScrollAmountX();
        float scrollAmountY = this.getScrollAmountY();
        double adjX = mouseX + (double) scrollAmountX;
        double adjY = mouseY + (double) scrollAmountY;
        IRecipeWidget[] array = this.aliopt$widgetArray;
        for (int i = 0; i < array.length; ++i) {
            IRecipeWidget widget = array[i];
            if (widget instanceof JeiLootSlotWidget) {
                ScreenPosition pos = widget.getPosition();
                if (adjX < (double) (pos.x() - 2) || adjX > (double) (pos.x() + 20)
                        || adjY < (double) (pos.y() - 2) || adjY > (double) (pos.y() + 20)) {
                    continue;
                }
            }
            widget.getTooltip(tooltip, adjX, adjY);
        }
        ci.cancel();
    }

    @Inject(method = "renderWidgets", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastRenderWidgets(GuiGraphicsExtractor guiGraphics, double mouseX, double mouseY, CallbackInfo ci) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        IRecipeWidget[] array = this.aliopt$widgetArray;
        for (int i = 0; i < array.length; ++i) {
            IRecipeWidget widget = array[i];
            if (widget instanceof JeiLootSlotWidget) {
                ScreenPosition pos = widget.getPosition();
                if (this.isOutsideViewport(pos.x(), pos.y(), 18, 18)) {
                    continue;
                }
            }
            widget.drawWidget(guiGraphics, mouseX, mouseY);
        }
        ci.cancel();
    }
}
