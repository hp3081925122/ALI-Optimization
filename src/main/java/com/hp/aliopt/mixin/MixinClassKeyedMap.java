package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.manager.ClassKeyedMap;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * 优化 ACI ClassKeyedMap（S3）：
 * 维护单层 IdentityHashMap 解析结果缓存，将原版每次 get(Class) 的 2~3 次 HashMap 查表合并为 1 次引用哈希查表。
 */
@Mixin(value = ClassKeyedMap.class, remap = false)
public abstract class MixinClassKeyedMap<T> {
    @Unique
    private static final Object ALIOPT_NOT_FOUND = new Object();

    @Shadow
    @Final
    private Map<Class<?>, T> exactMatchMap;

    @Shadow
    @Nullable
    private Class<?> findClosestSupertypeKey(Class<?> requestedType) {
        throw new AssertionError();
    }

    @Unique
    private final IdentityHashMap<Class<?>, Object> aliopt$resolvedCache = new IdentityHashMap<>(64);

    @Unique
    private boolean aliopt$viewsExposed;

    // 原映射的集合视图可绕过 put 修改值。暴露视图后缓存最接近的键，每次再读当前值。
    @Inject(method = {"entrySet", "values", "keySet"}, at = @At("HEAD"))
    private void aliopt$trackViews(CallbackInfoReturnable<?> cir) {
        if (!this.aliopt$viewsExposed) {
            this.aliopt$viewsExposed = true;
            this.aliopt$resolvedCache.clear();
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "get", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGet(Object object, CallbackInfoReturnable<@Nullable T> cir) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        if (!(object instanceof Class<?> requestedType)) {
            cir.setReturnValue(null);
            return;
        }
        Object cached = this.aliopt$resolvedCache.get(requestedType);
        if (cached != null) {
            cir.setReturnValue(cached == ALIOPT_NOT_FOUND ? null
                    : this.aliopt$viewsExposed ? this.exactMatchMap.get(cached) : (T) cached);
            return;
        }
        T exact = this.exactMatchMap.get(requestedType);
        if (exact != null || this.exactMatchMap.containsKey(requestedType)) {
            this.aliopt$resolvedCache.put(requestedType, this.aliopt$viewsExposed ? requestedType : exact == null ? ALIOPT_NOT_FOUND : exact);
            cir.setReturnValue(exact);
            return;
        }
        Class<?> closestKey = this.findClosestSupertypeKey(requestedType);
        if (closestKey != null) {
            T val = this.exactMatchMap.get(closestKey);
            this.aliopt$resolvedCache.put(requestedType, this.aliopt$viewsExposed ? closestKey : val == null ? ALIOPT_NOT_FOUND : val);
            cir.setReturnValue(val);
            return;
        }
        this.aliopt$resolvedCache.put(requestedType, ALIOPT_NOT_FOUND);
        cir.setReturnValue(null);
    }

    @Inject(method = "put(Ljava/lang/Class;Ljava/lang/Object;)Ljava/lang/Object;", at = @At("TAIL"))
    private void aliopt$onPut(Class<?> key, T value, CallbackInfoReturnable<T> cir) {
        this.aliopt$resolvedCache.clear();
    }

    @Inject(method = "clear", at = @At("TAIL"))
    private void aliopt$onClear(CallbackInfo ci) {
        this.aliopt$resolvedCache.clear();
    }
}
