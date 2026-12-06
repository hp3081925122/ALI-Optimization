package com.hp.aliopt.mixin;

import com.google.common.collect.BiMap;
import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.api.ICoreServerUtils;
import com.yanny.aci.manager.CoreCommonRegistry;
import com.yanny.aci.manager.CoreServerRegistry;
import com.yanny.aci.tooltip.CoreTooltipUtils;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * 优化 ACI CoreServerRegistry（S5）：
 * 1. 使用 fastutil Object2IntOpenHashMap 镜像翻译键字典，消除编码期 getTranslationKeyIndex 的 Integer 装箱/拆箱开销。
 * 2. 缓存自动检测枚举类的 snake_case 路径，避免每次读取未注册枚举时重复扫描外部类并拼接字符串。
 */
@Mixin(value = CoreServerRegistry.class, remap = false)
public abstract class MixinCoreServerRegistry<TConfig, TCommonUtils extends CoreCommonRegistry<TConfig>, TServerUtils extends ICoreServerUtils<?>> {
    @Shadow
    @Final
    protected TCommonUtils commonUtils;

    @Unique
    private Object2IntOpenHashMap<String> aliopt$dictIndexCache;

    @Unique
    private int aliopt$dictCachedSize = -1;

    @Unique
    private final IdentityHashMap<Class<?>, String> aliopt$enumOwnerCache = new IdentityHashMap<>(32);

    @Inject(method = "getTranslationKeyIndex", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetTranslationKeyIndex(String key, CallbackInfoReturnable<Integer> cir) {
        if (!AlioptConfig.enableEncodeDecodeOpt()) {
            return;
        }
        BiMap<String, Integer> dict = this.commonUtils.getDictionary();
        int size = dict.size();
        if (this.aliopt$dictIndexCache == null || this.aliopt$dictCachedSize != size) {
            Object2IntOpenHashMap<String> map = new Object2IntOpenHashMap<>(Math.max(16, size * 2));
            map.defaultReturnValue(-1);
            for (Map.Entry<String, Integer> entry : dict.entrySet()) {
                Integer idx = entry.getValue();
                if (idx != null) {
                    map.put(entry.getKey(), idx.intValue());
                }
            }
            this.aliopt$dictIndexCache = map;
            this.aliopt$dictCachedSize = size;
        }
        cir.setReturnValue(this.aliopt$dictIndexCache.getInt(key));
    }

    @Redirect(
            method = "autoDetectedEnum",
            at = @At(value = "INVOKE", target = "Lcom/yanny/aci/tooltip/CoreTooltipUtils;enumOwnerPath(Ljava/lang/Class;)Ljava/lang/String;")
    )
    private String aliopt$cachedEnumOwnerPath(Class<?> type) {
        if (!AlioptConfig.enableEncodeDecodeOpt()) {
            return CoreTooltipUtils.enumOwnerPath(type);
        }
        String cached = this.aliopt$enumOwnerCache.get(type);
        if (cached != null) {
            return cached;
        }
        String computed = CoreTooltipUtils.enumOwnerPath(type);
        this.aliopt$enumOwnerCache.put(type, computed);
        return computed;
    }

    @Inject(method = "clearData", at = @At("TAIL"))
    private void aliopt$onClearData(CallbackInfo ci) {
        this.aliopt$dictIndexCache = null;
        this.aliopt$dictCachedSize = -1;
        this.aliopt$enumOwnerCache.clear();
    }
}
