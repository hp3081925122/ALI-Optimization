package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ParseOptHelper;
import com.yanny.aci.manager.ManagedRegistry;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.manager.AliServerRegistry;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collections;
import java.util.List;
import java.util.function.BiFunction;

/**
 * 优化 AliServerRegistry 的函数/条件展开：绝大多数函数与条件未注册展开器，直接返回单元素列表，
 * 消除每次调用分配 ArrayList 与 IdentityHashMap 的巨量开销；同时在清理缓存时同步释放解析期辅助缓存。
 */
@Mixin(value = AliServerRegistry.class, remap = false)
public abstract class MixinAliServerRegistry {
    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, LootItemFunction, List<LootItemFunction>>> functionUnwrappers;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, LootItemCondition, List<LootItemCondition>>> conditionUnwrappers;

    @Inject(method = "unwrapFunction", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastUnwrapFunction(
            IServerUtils utils,
            LootItemFunction function,
            CallbackInfoReturnable<List<LootItemFunction>> cir
    ) {
        if (AlioptConfig.enableParseAndEncodeOpt()
                && this.functionUnwrappers.find(function.getClass()).isEmpty()) {
            cir.setReturnValue(Collections.singletonList(function));
        }
    }

    @Inject(method = "unwrapCondition", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastUnwrapCondition(
            IServerUtils utils,
            LootItemCondition condition,
            CallbackInfoReturnable<List<LootItemCondition>> cir
    ) {
        if (AlioptConfig.enableParseAndEncodeOpt()
                && this.conditionUnwrappers.find(condition.getClass()).isEmpty()) {
            cir.setReturnValue(Collections.singletonList(condition));
        }
    }

    @Inject(method = "clearCaches", at = @At("TAIL"))
    private void aliopt$onClearCaches(CallbackInfo ci) {
        ParseOptHelper.clearServerCaches();
    }
}
