package com.hp.aliopt.mixin.accessor;

import net.minecraft.util.context.ContextKey;
import net.minecraft.util.context.ContextMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.Map;

/**
 * 调用 ContextMap 私有构造器，供 GLM 快速探测器注入基于 ContextKeySet 的探测映射。
 */
@Mixin(ContextMap.class)
public interface ContextMapAccessor {
    @Invoker("<init>")
    static ContextMap aliopt$create(Map<ContextKey<?>, Object> params) {
        throw new AssertionError();
    }
}
