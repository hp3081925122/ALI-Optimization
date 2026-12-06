package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.GlmOptimizationEngine;
import com.yanny.ali.api.IServerRegistry;
import com.yanny.ali.forge.plugin.ForgePlugin;
import net.minecraftforge.common.loot.LootTableIdCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 为 Forge 的 LootTableIdCondition 补充注册 O(1) 页面解析器，避免走 LootContextProbe 分配上下文。
 */
@Mixin(value = ForgePlugin.class, remap = false)
public abstract class MixinForgePlugin {
    @Inject(method = "registerServer", at = @At("TAIL"))
    private void aliopt$registerFastLootTableIdResolver(IServerRegistry registry, CallbackInfo ci) {
        if (AlioptConfig.enableGlmIndexing()) {
            registry.registerPageResolver(LootTableIdCondition.class, GlmOptimizationEngine::resolveLootTableId);
        }
    }
}
