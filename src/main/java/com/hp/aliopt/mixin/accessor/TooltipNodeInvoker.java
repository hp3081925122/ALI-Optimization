package com.hp.aliopt.mixin.accessor;

import com.yanny.aci.tooltip.CacheKey;
import com.yanny.aci.tooltip.TooltipNode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * 访问 TooltipNode 包级构造器，用于客户端调色板快速直接解码。
 */
@Mixin(value = TooltipNode.class, remap = false)
public interface TooltipNodeInvoker {
    @Invoker("<init>")
    static TooltipNode aliopt$create(CacheKey cacheKey) {
        throw new AssertionError();
    }
}
