package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.TooltipBuilderAccessor;
import com.yanny.aci.api.NumberInterval;
import com.yanny.aci.language.IMultiKey;
import com.yanny.aci.tooltip.TooltipBuilder;
import com.yanny.aci.tooltip.TooltipContext;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.aci.tooltip.TooltipNumber;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 优化 TooltipBuilder（S2）：
 * 1. add(TooltipBuilder) 遇到 isEmptyForced 构建器时直接短路，避免多余 build() 与 TooltipNode.empty() 查询。
 * 2. build() 免去无意义的 ArrayList 复制（命中调色板缓存时零拷贝，未命中时调色板内部自行 List.copyOf）。
 */
@Mixin(value = TooltipBuilder.class, remap = false)
public abstract class MixinTooltipBuilder {
    @Shadow
    private IMultiKey translatableKey;
    @Shadow
    private String rawKey;
    @Shadow
    private String[] values;
    @Shadow
    private Component componentValue;
    @Shadow
    private TooltipNumber number;
    @Shadow
    private List<NumberInterval> intervals;
    @Shadow
    private boolean isArray;
    @Shadow
    private boolean isError;
    @Shadow
    private boolean isEmptyForced;
    @Shadow
    private boolean forceVisible;
    @Shadow
    @Final
    private List<TooltipNode> children;

    @Shadow
    private short getFlags() {
        throw new AssertionError();
    }

    @Inject(
            method = "add(Lcom/yanny/aci/tooltip/TooltipBuilder;)Lcom/yanny/aci/tooltip/TooltipBuilder;",
            at = @At("HEAD"),
            cancellable = true
    )
    private void aliopt$skipEmptyBuilder(TooltipBuilder builder, CallbackInfoReturnable<TooltipBuilder> cir) {
        if (AlioptConfig.enableTooltipBuilderOpt() && ((TooltipBuilderAccessor) (Object) builder).aliopt$isEmptyForced()) {
            cir.setReturnValue((TooltipBuilder) (Object) this);
        }
    }

    @Inject(method = "build()Lcom/yanny/aci/tooltip/TooltipNode;", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastBuild(CallbackInfoReturnable<TooltipNode> cir) {
        if (!AlioptConfig.enableTooltipBuilderOpt()) {
            return;
        }
        if (this.isEmptyForced) {
            cir.setReturnValue(TooltipNode.empty());
            return;
        }
        boolean noChildren = this.children.isEmpty();
        if (!this.forceVisible && this.values == null && this.componentValue == null
                && this.number == null && this.intervals == null && noChildren) {
            cir.setReturnValue(TooltipNode.empty());
            return;
        }
        String finalKeyStr = this.rawKey;
        String[] finalValues = this.values;
        Component finalComponent = this.componentValue;
        TooltipNumber finalNumber = this.number;
        List<NumberInterval> finalIntervals = this.intervals;
        short finalFlags = this.getFlags();
        List<TooltipNode> finalChildren = noChildren ? Collections.emptyList() : this.children;

        if (this.translatableKey != null && this.rawKey == null) {
            boolean isSingleSimpleChild = !noChildren
                    && !this.children.get(0).hasChildren()
                    && !this.children.get(0).hasKey();
            boolean parentIsEligible = finalValues == null && finalComponent == null
                    && finalNumber == null && finalIntervals == null && !this.isError;
            boolean potentiallyMergeable = parentIsEligible && isSingleSimpleChild;
            boolean canBeMerged = potentiallyMergeable && !this.isArray && this.children.size() == 1;
            String singular = this.translatableKey.singular();
            String plural = this.translatableKey.plural();
            boolean hasMultiKey = !Objects.equals(plural, singular);
            if (canBeMerged && hasMultiKey) {
                TooltipNode child = this.children.get(0);
                finalKeyStr = singular;
                finalValues = child.getValues();
                finalComponent = child.getComponent();
                finalNumber = child.getNumber();
                finalIntervals = child.getIntervals();
                if (finalValues != null) {
                    finalFlags = (short) (finalFlags | TooltipNode.FLAG_HAS_VALUE);
                }
                if (finalComponent != null) {
                    finalFlags = (short) (finalFlags | TooltipNode.FLAG_COMPONENT);
                }
                if (finalNumber != null) {
                    finalFlags = (short) (finalFlags | TooltipNode.FLAG_NUMBER);
                }
                if (finalIntervals != null) {
                    finalFlags = (short) (finalFlags | TooltipNode.FLAG_INTERVALS);
                }
                finalChildren = Collections.emptyList();
            } else {
                if (potentiallyMergeable && !this.isArray && !hasMultiKey) {
                    TooltipContext.getPalette().reportMergeable(plural, TooltipContext.get());
                }
                finalKeyStr = hasMultiKey && (finalChildren.isEmpty() || this.values != null || this.number != null || this.intervals != null)
                        ? singular
                        : plural;
            }
        }
        cir.setReturnValue(TooltipNode.getOrCreate(
                TooltipContext.getPalette(),
                finalKeyStr,
                finalValues,
                finalComponent,
                finalNumber,
                finalIntervals,
                finalFlags,
                finalChildren
        ));
    }
}
