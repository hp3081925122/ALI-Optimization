package com.hp.aliopt.mixin.client;

import com.hp.aliopt.opt.ClientRenderOptHelper;
import com.yanny.aci.api.NumberText;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

import java.util.Locale;

/**
 * 线程局部复用 DecimalFormat，消除客户端悬浮提示逐数字构造 DecimalFormat 的高额分配（C1）。
 */
@Mixin(value = NumberText.class, remap = false)
public interface MixinNumberText {
    /**
     * @author aliopt
     * @reason 通过 ThreadLocal 复用 DecimalFormat，避免逐帧逐数字创建格式化器
     */
    @Overwrite
    @NotNull
    static String formatNumber(double value, Locale locale) {
        return ClientRenderOptHelper.formatNumber(value, locale);
    }
}
