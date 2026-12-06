package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ManagedRegistryAccess;
import com.yanny.aci.manager.ManagedRegistry;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 优化 ACI ManagedRegistry（S3）：
 * 1. 为 reportMissing / reportAutoDetected 增加已上报键集合，命中后 O(1) 早退，避免反复调用 keyNameGetter/classKeyName。
 * 2. 提供无 Optional 装箱的 aliopt$findRaw / aliopt$getRaw 直查接口供热路径复用。
 */
@Mixin(value = ManagedRegistry.class, remap = false)
public abstract class MixinManagedRegistry<K, V> implements ManagedRegistryAccess<K, V> {
    @Shadow
    @Final
    private Map<K, V> storage;

    @Shadow
    @Final
    @Nullable
    private Set<String> missing;

    @Shadow
    @Final
    @Nullable
    private Set<String> autoDetected;

    @Shadow
    public abstract void reportMissing(K key);

    @Unique
    @Nullable
    private Set<K> aliopt$reportedMissingKeys;

    @Unique
    @Nullable
    private Set<K> aliopt$reportedAutoDetectedKeys;

    @Override
    @Nullable
    public V aliopt$findRaw(K key) {
        return this.storage.get(key);
    }

    @Override
    @Nullable
    public V aliopt$getRaw(K key) {
        V value = this.storage.get(key);
        if (value == null) {
            this.reportMissing(key);
        }
        return value;
    }

    @Inject(method = "reportMissing", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastReportMissing(K key, CallbackInfo ci) {
        if (!AlioptConfig.enableRegistryHotPathOpt() || this.missing == null || key == null) {
            return;
        }
        if (this.aliopt$reportedMissingKeys == null) {
            this.aliopt$reportedMissingKeys = Collections.newSetFromMap(new IdentityHashMap<>(32));
        }
        if (!this.aliopt$reportedMissingKeys.add(key)) {
            ci.cancel();
        }
    }

    @Inject(method = "reportAutoDetected", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastReportAutoDetected(K key, CallbackInfo ci) {
        if (!AlioptConfig.enableRegistryHotPathOpt() || this.autoDetected == null || key == null) {
            return;
        }
        if (this.aliopt$reportedAutoDetectedKeys == null) {
            this.aliopt$reportedAutoDetectedKeys = Collections.newSetFromMap(new IdentityHashMap<>(32));
        }
        if (!this.aliopt$reportedAutoDetectedKeys.add(key)) {
            ci.cancel();
        }
    }

    @Inject(method = "clear", at = @At("TAIL"))
    private void aliopt$onClear(CallbackInfo ci) {
        if (this.aliopt$reportedMissingKeys != null) {
            this.aliopt$reportedMissingKeys.clear();
        }
        if (this.aliopt$reportedAutoDetectedKeys != null) {
            this.aliopt$reportedAutoDetectedKeys.clear();
        }
    }
}
