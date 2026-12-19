package com.hp.aliopt.mixin.accessor;

import com.yanny.aci.manager.CoreClientRegistry;
import com.yanny.aci.manager.ManagedRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 访问 CoreClientRegistry 的活跃数据 Promise，支持单人本地内存直传。
 */
@Mixin(value = CoreClientRegistry.class, remap = false)
public interface CoreClientRegistryAccessor {
    @Accessor("widgetMap")
    ManagedRegistry<?, ?> aliopt$getWidgetMap();

    @Accessor("activeDataPromise")
    AtomicReference<CompletableFuture<byte[]>> aliopt$getActiveDataPromise();
}
