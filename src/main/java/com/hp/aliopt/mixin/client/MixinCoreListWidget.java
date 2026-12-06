package com.hp.aliopt.mixin.client;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ClientRenderOptHelper;
import com.yanny.aci.api.CoreListWidget;
import com.yanny.aci.api.IWidget;
import com.yanny.aci.api.RelativeRect;
import com.yanny.aci.api.WidgetDirection;
import com.yanny.aci.tooltip.TooltipLine;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 优化 CoreListWidget 渲染与悬浮提示路径（H1 + H2）：
 * 1. H1：getTooltipLines 单命中零分配直接透传缓存 List 引用，保障 ScrollableTooltip 排版缓存命中。
 * 2. H2：首次渲染惰性预计算竖线高度与横线分支列表，并结合 AbstractScrollWidget 可见视口裁剪整棵不可见子树与子节点。
 * 3. H2：blitRepeating 当目标尺寸不超过源图尺寸时走单次 blit 快路径，消除 Divisor 对象分配。
 */
@Mixin(value = CoreListWidget.class, remap = false)
public abstract class MixinCoreListWidget {
    @Unique
    private static final IWidget[] ALIOPT_EMPTY_WIDGETS = new IWidget[0];

    @Shadow
    @Final
    private List<IWidget> widgets;

    @Shadow
    @Final
    private RelativeRect bounds;

    @Shadow
    @Final
    private int groupWidgetWidth;

    @Shadow
    public abstract Identifier getTexture();

    @Shadow
    public static void blit(GuiGraphicsExtractor guiGraphics, Identifier pAtlasLocation, int pX, int pY, float pUOffset, float pVOffset, int pWidth, int pHeight) {
        throw new AssertionError();
    }

    @Shadow
    public static void blitRepeating(GuiGraphicsExtractor guiGraphics, Identifier pAtlasLocation, int pTargetX, int pTargetY, int pTargetWidth, int pTargetHeight, int pSourceX, int pSourceY, int pSourceWidth, int pSourceHeight) {
        throw new AssertionError();
    }

    @Unique
    private boolean aliopt$layoutInitialized;

    @Unique
    private boolean aliopt$hasVerticalTarget;

    @Unique
    private int aliopt$maxChildRelY;

    @Unique
    private IWidget[] aliopt$branchWidgets;

    @Unique
    private void aliopt$initLayoutCache() {
        int baseY = this.bounds.getY();
        int maxRelY = Integer.MIN_VALUE;
        boolean hasTarget = false;
        WidgetDirection lastDirection = null;
        ArrayList<IWidget> branches = null;

        for (int i = 0, size = this.widgets.size(); i < size; ++i) {
            IWidget widget = this.widgets.get(i);
            WidgetDirection direction = widget.getDirection();
            boolean isNewRow = direction == WidgetDirection.VERTICAL
                    || (lastDirection != null && direction != lastDirection);
            if (isNewRow) {
                RelativeRect rect = widget.getRect();
                int relY = rect.getY() - baseY;
                if (!hasTarget || relY > maxRelY) {
                    maxRelY = relY;
                    hasTarget = true;
                }
                if (rect.getOffsetY() > 0) {
                    if (branches == null) {
                        branches = new ArrayList<>();
                    }
                    branches.add(widget);
                }
            }
            lastDirection = direction;
        }

        this.aliopt$hasVerticalTarget = hasTarget;
        this.aliopt$maxChildRelY = maxRelY;
        this.aliopt$branchWidgets = branches == null ? ALIOPT_EMPTY_WIDGETS : branches.toArray(new IWidget[0]);
        this.aliopt$layoutInitialized = true;
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastRender(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, CallbackInfo ci) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        if (!this.aliopt$layoutInitialized) {
            this.aliopt$initLayoutCache();
        }

        boolean hasViewport = ClientRenderOptHelper.hasActiveViewport();
        int bx = this.bounds.getX();
        int by = this.bounds.getY();
        if (hasViewport) {
            int bw = Math.max(this.bounds.getWidth(), this.groupWidgetWidth);
            int bh = Math.max(this.bounds.getHeight(), 18);
            if (ClientRenderOptHelper.isOutsideCurrentViewport(bx, by, bw, bh)) {
                ci.cancel();
                return;
            }
        }

        for (int i = 0, size = this.widgets.size(); i < size; ++i) {
            IWidget widget = this.widgets.get(i);
            if (hasViewport) {
                RelativeRect r = widget.getRect();
                if (ClientRenderOptHelper.isOutsideCurrentViewport(r.getX(), r.getY(), r.getWidth(), r.getHeight())) {
                    continue;
                }
            }
            widget.render(guiGraphics, mouseX, mouseY);
        }

        int top = by + 18;
        int lastY = this.aliopt$hasVerticalTarget ? Math.max(0, by + this.aliopt$maxChildRelY) : 0;
        int height = lastY - by - 9;
        if (height > 0) {
            int lineX = bx + this.groupWidgetWidth / 2;
            if (!hasViewport || !ClientRenderOptHelper.isOutsideCurrentViewport(lineX, top, 2, height)) {
                guiGraphics.blit(RenderPipelines.GUI_TEXTURED, this.getTexture(), lineX, top, 0.0f, 0.0f, 2, height, 2, 1, 256, 256);
            }
        }

        IWidget[] branches = this.aliopt$branchWidgets;
        if (branches.length > 0) {
            int branchX = (int) ((double) bx + Math.floor((double) this.groupWidgetWidth / 2.0) + 1.0);
            int branchWidth = (int) (Math.ceil((double) this.groupWidgetWidth / 2.0) - 1.0);
            Identifier texture = this.getTexture();
            int minY = hasViewport ? ClientRenderOptHelper.getCurrentViewportMinY() : Integer.MIN_VALUE;
            int maxY = hasViewport ? ClientRenderOptHelper.getCurrentViewportMaxY() : Integer.MAX_VALUE;
            for (int i = 0; i < branches.length; ++i) {
                int branchY = branches[i].getRect().getY() + 8;
                if (hasViewport && (branchY + 2 < minY || branchY > maxY)) {
                    continue;
                }
                CoreListWidget.blitRepeating(guiGraphics, texture, branchX, branchY, branchWidth, 2, 2, 0, 18, 2);
            }
        }
        ci.cancel();
    }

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

    @Inject(method = "blitRepeating", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastBlitRepeating(
            GuiGraphicsExtractor guiGraphics,
            Identifier pAtlasLocation,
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
            CoreListWidget.blit(guiGraphics, pAtlasLocation, pTargetX, pTargetY, pSourceX + k, pSourceY + j1, pTargetWidth, pTargetHeight);
            ci.cancel();
        }
    }
}
