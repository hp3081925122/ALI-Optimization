package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.tooltip.RegistryNames;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.ConcurrentHashMap;

/**
 * 为 ACI RegistryNames.resolve / resolveTag 提供按 Language 实例分代的解析结果缓存（M3），
 * 返回副本（copy）防止外层样式污染，彻底消除大型刷怪/附魔悬浮提示中高频重复的 Identifier 解析与翻译键拼接。
 */
@Mixin(value = RegistryNames.class, remap = false)
public abstract class MixinRegistryNames {
    @Unique
    private static final int ALIOPT_MAX_CACHE_SIZE = 8192;

    @Unique
    private static volatile Language aliopt$cachedLanguage;

    @Unique
    private static final ConcurrentHashMap<String, Component> ALIOPT_RESOLVED_CACHE = new ConcurrentHashMap<>(512);

    @Unique
    private static void aliopt$checkLanguage() {
        Language current = Language.getInstance();
        if (current != aliopt$cachedLanguage) {
            ALIOPT_RESOLVED_CACHE.clear();
            aliopt$cachedLanguage = current;
        }
    }

    @Inject(method = "resolve", at = @At("HEAD"), cancellable = true)
    private static void aliopt$cachedResolveHead(String encoded, CallbackInfoReturnable<MutableComponent> cir) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        aliopt$checkLanguage();
        Component cached = ALIOPT_RESOLVED_CACHE.get(encoded);
        if (cached != null) {
            cir.setReturnValue(cached.copy());
        }
    }

    @Inject(method = "resolve", at = @At("RETURN"))
    private static void aliopt$cachedResolveReturn(String encoded, CallbackInfoReturnable<MutableComponent> cir) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        MutableComponent result = cir.getReturnValue();
        if (result != null && ALIOPT_RESOLVED_CACHE.size() < ALIOPT_MAX_CACHE_SIZE) {
            ALIOPT_RESOLVED_CACHE.putIfAbsent(encoded, result.copy());
        }
    }

    @Inject(method = "resolveTag", at = @At("HEAD"), cancellable = true)
    private static void aliopt$cachedResolveTagHead(String encoded, CallbackInfoReturnable<MutableComponent> cir) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        aliopt$checkLanguage();
        Component cached = ALIOPT_RESOLVED_CACHE.get(encoded);
        if (cached != null) {
            cir.setReturnValue(cached.copy());
        }
    }

    @Inject(method = "resolveTag", at = @At("RETURN"))
    private static void aliopt$cachedResolveTagReturn(String encoded, CallbackInfoReturnable<MutableComponent> cir) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        MutableComponent result = cir.getReturnValue();
        if (result != null && ALIOPT_RESOLVED_CACHE.size() < ALIOPT_MAX_CACHE_SIZE) {
            ALIOPT_RESOLVED_CACHE.putIfAbsent(encoded, result.copy());
        }
    }
}
