package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.TooltipNodeAccess;
import com.hp.aliopt.opt.TooltipPaletteAccess;
import com.yanny.aci.api.NumberInterval;
import com.yanny.aci.tooltip.CacheKey;
import com.yanny.aci.tooltip.TooltipContext;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.aci.tooltip.TooltipNodePalette;
import com.yanny.aci.tooltip.TooltipNumber;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Arrays;
import java.util.List;

/**
 * 优化 TooltipNode（S2 & S5 & C1 & M6）：
 * 1. empty() / getOrCreate(FLAG_EMPTY) 直接返回调色板缓存空节点，消除每次分配 CacheKey。
 * 2. 记录所属调色板与直查索引 ID，使编码期 getNodeId 为 O(1) 字段读取。
 * 3. 记忆化不可变节点的 isBlank(false/true) 结果，避免客户端逐帧重复递归判断。
 * 4. 预建缩进字符串常量表并对无自有文本的容器节点跳过 currentLine.getString() 全树展开（M6）。
 */
@Mixin(value = TooltipNode.class, remap = false)
public abstract class MixinTooltipNode implements TooltipNodeAccess {
    @Shadow @Final private String key;
    @Shadow @Final private String[] values;
    @Shadow @Final private Component component;
    @Shadow @Final private TooltipNumber number;
    @Shadow @Final private List<NumberInterval> intervals;
    @Shadow @Final private short flags;
    @Shadow @Final private List<TooltipNode> children;

    @Override
    public CacheKey aliopt$decodedKey() {
        return new CacheKey(this.key, this.values == null ? null : Arrays.asList(this.values),
                this.component, this.number, this.intervals, this.flags, this.children);
    }

    @Unique
    private static final String[] ALIOPT_INDENTS = aliopt$buildIndents();

    @Shadow
    private boolean hasOwnLine() {
        throw new AssertionError();
    }

    @Shadow
    boolean is(short flag) {
        throw new AssertionError();
    }

    @Unique
    @Nullable
    private TooltipNodePalette aliopt$paletteOwner;

    @Unique
    private int aliopt$paletteId = -1;

    @Unique
    private byte aliopt$blankMask = 0;

    @Unique
    private static String[] aliopt$buildIndents() {
        String[] arr = new String[33];
        StringBuilder sb = new StringBuilder(64);
        for (int i = 0; i < arr.length; ++i) {
            arr[i] = sb.toString();
            sb.append("  ");
        }
        return arr;
    }

    @Override
    public int aliopt$getPaletteId(TooltipNodePalette owner) {
        return this.aliopt$paletteOwner == owner ? this.aliopt$paletteId : -1;
    }

    @Override
    public void aliopt$setPaletteId(TooltipNodePalette owner, int id) {
        this.aliopt$paletteOwner = owner;
        this.aliopt$paletteId = id;
    }

    @Inject(method = "empty", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastEmpty(CallbackInfoReturnable<TooltipNode> cir) {
        if (AlioptConfig.enableTooltipBuilderOpt()) {
            cir.setReturnValue(((TooltipPaletteAccess) (Object) TooltipContext.getPalette()).aliopt$getOrCreateEmpty());
        }
    }

    @Inject(method = "getOrCreate", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetOrCreateEmpty(
            TooltipNodePalette cache,
            @Nullable String key,
            String @Nullable [] values,
            @Nullable Component component,
            @Nullable TooltipNumber number,
            @Nullable List<NumberInterval> intervals,
            short flags,
            List<TooltipNode> children,
            CallbackInfoReturnable<TooltipNode> cir
    ) {
        if (AlioptConfig.enableTooltipBuilderOpt() && (flags & TooltipNode.FLAG_EMPTY) != 0) {
            cir.setReturnValue(((TooltipPaletteAccess) (Object) cache).aliopt$getOrCreateEmpty());
        }
    }

    @Inject(method = "isBlank", at = @At("HEAD"), cancellable = true)
    private void aliopt$cachedIsBlankHead(boolean isAdvanced, CallbackInfoReturnable<Boolean> cir) {
        if (!AlioptConfig.enableTooltipBuilderOpt()) {
            return;
        }
        int cachedBit = isAdvanced ? 4 : 1;
        if ((this.aliopt$blankMask & cachedBit) != 0) {
            int valueBit = isAdvanced ? 8 : 2;
            cir.setReturnValue((this.aliopt$blankMask & valueBit) != 0);
        }
    }

    @Inject(method = "isBlank", at = @At("RETURN"))
    private void aliopt$cachedIsBlankReturn(boolean isAdvanced, CallbackInfoReturnable<Boolean> cir) {
        if (!AlioptConfig.enableTooltipBuilderOpt()) {
            return;
        }
        int cachedBit = isAdvanced ? 4 : 1;
        int valueBit = isAdvanced ? 8 : 2;
        int mask = this.aliopt$blankMask | cachedBit;
        if (cir.getReturnValueZ()) {
            mask |= valueBit;
        } else {
            mask &= ~valueBit;
        }
        this.aliopt$blankMask = (byte) mask;
    }

    @Inject(method = "indent", at = @At("HEAD"), cancellable = true)
    private void aliopt$cachedIndent(int level, CallbackInfoReturnable<MutableComponent> cir) {
        if (AlioptConfig.enableTooltipBuilderOpt() && level >= 0 && level < ALIOPT_INDENTS.length) {
            cir.setReturnValue(Component.literal(ALIOPT_INDENTS[level]));
        }
    }

    @Redirect(
            method = "getLines",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/network/chat/MutableComponent;getString()Ljava/lang/String;", remap = true)
    )
    private String aliopt$skipEmptyContainerGetString(MutableComponent currentLine) {
        // 无自有文本的纯分支容器节点仅含缩进与 "-> "，无需展平整个 Component 树再 replace/trim
        if (AlioptConfig.enableTooltipBuilderOpt() && !this.hasOwnLine() && !this.is(TooltipNode.FLAG_ERROR)) {
            return "";
        }
        return currentLine.getString();
    }
}
