package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.ali.plugin.common.EntityClasses;
import net.minecraft.world.entity.EntityType;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 为 EntityClasses.find 增加进程级静态缓存（JVM 类结构与 EntityType 工厂在运行期不可变），避免重复全类反射扫描。
 */
@Mixin(value = EntityClasses.class, remap = false)
public abstract class MixinEntityClasses {
    @Unique
    private static final ConcurrentHashMap<EntityType<?>, Optional<Class<?>>> ALIOPT_CLASS_CACHE = new ConcurrentHashMap<>(512);

    @Inject(method = "find", at = @At("HEAD"), cancellable = true)
    private void aliopt$cachedFindHead(EntityType<?> type, CallbackInfoReturnable<@Nullable Class<?>> cir) {
        if (!AlioptConfig.enablePageCollectionOpt()) {
            return;
        }
        Optional<Class<?>> cached = ALIOPT_CLASS_CACHE.get(type);
        if (cached != null) {
            cir.setReturnValue(cached.orElse(null));
        }
    }

    @Inject(method = "find", at = @At("RETURN"))
    private void aliopt$cachedFindReturn(EntityType<?> type, CallbackInfoReturnable<@Nullable Class<?>> cir) {
        if (AlioptConfig.enablePageCollectionOpt()) {
            ALIOPT_CLASS_CACHE.putIfAbsent(type, Optional.ofNullable(cir.getReturnValue()));
        }
    }
}
