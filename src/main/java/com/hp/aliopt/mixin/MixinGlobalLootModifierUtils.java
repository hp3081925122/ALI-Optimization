package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.GlmOptimizationEngine;
import com.yanny.ali.api.IOperation;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.plugin.glm.GlobalLootModifierUtils;
import com.yanny.ali.plugin.glm.IGlobalLootModifierWrapper;
import com.yanny.ali.plugin.glm.IPageLootModifier;
import com.yanny.ali.plugin.glm.LootPage;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;

/**
 * 捕获 GlobalLootModifierUtils 创建的 IPageLootModifier 与其原始条件列表，并为自动探测 GLM 提供序列化/反射双路径缓存。
 */
@Mixin(value = GlobalLootModifierUtils.class, remap = false)
public abstract class MixinGlobalLootModifierUtils {
    @Inject(method = "getLootModifier", at = @At("RETURN"))
    private static void aliopt$onGetLootModifier(
            IServerUtils utils,
            @Nullable Object modifier,
            List<LootItemCondition> conditions,
            BiFunction<LootPage, List<LootItemCondition>, List<IOperation>> operationSupplier,
            CallbackInfoReturnable<IPageLootModifier> cir
    ) {
        GlmOptimizationEngine.recordModifierMeta(cir.getReturnValue(), modifier, conditions);
    }

    @Inject(method = "getMissingGlobalLootModifier", at = @At("HEAD"), cancellable = true)
    private static void aliopt$cachedMissingGlobalLootModifier(
            IServerUtils utils,
            IGlobalLootModifierWrapper modifier,
            CallbackInfoReturnable<Optional<IPageLootModifier>> cir
    ) {
        if (AlioptConfig.enableGlmIndexing() || AlioptConfig.enableParseAndEncodeOpt()) {
            cir.setReturnValue(GlmOptimizationEngine.createCachedAutoDetectedModifier(utils, modifier));
        }
    }

    @Inject(method = "getMissingGlobalLootModifier", at = @At("RETURN"))
    private static void aliopt$onGetMissingGlobalLootModifier(
            IServerUtils utils,
            IGlobalLootModifierWrapper modifier,
            CallbackInfoReturnable<Optional<IPageLootModifier>> cir
    ) {
        Optional<IPageLootModifier> opt = cir.getReturnValue();
        if (opt != null && opt.isPresent()) {
            GlmOptimizationEngine.recordAutoDetectedWrapper(opt.get());
        }
    }

    @Inject(method = "clearCaches", at = @At("TAIL"))
    private static void aliopt$onClearCaches(CallbackInfo ci) {
        GlmOptimizationEngine.clearModifierMeta();
    }
}
