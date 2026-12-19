package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.FastLootServerPipeline;
import com.yanny.ali.network.AbstractServer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.loot.LootDataManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 接管 AbstractServer.readLootTables 与 syncLootTables，切换至支持 GLM 索引、异步构建与本地直传的优化管线。
 */
@Mixin(value = AbstractServer.class, remap = false)
public abstract class MixinAbstractServer {
    @Inject(
            method = "readLootTables(Lnet/minecraft/world/level/storage/loot/LootDataManager;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void aliopt$readLootTables(LootDataManager manager, CallbackInfo ci) {
        if (FastLootServerPipeline.isBuilding()
                || AlioptConfig.enableGlmIndexing()
                || AlioptConfig.enableLegacyModifierOpt()
                || AlioptConfig.enableAsyncServerRead()
                || AlioptConfig.enableFastLocalSync()
                || AlioptConfig.enablePageCollectionOpt()) {
            FastLootServerPipeline.readLootTables((AbstractServer) (Object) this, manager);
            ci.cancel();
        }
    }

    @Inject(method = "syncLootTables", at = @At("HEAD"), cancellable = true)
    private void aliopt$syncLootTables(Player player, CallbackInfo ci) {
        if (FastLootServerPipeline.handlesSync() || AlioptConfig.enableAsyncServerRead() || AlioptConfig.enableFastLocalSync()) {
            FastLootServerPipeline.syncLootTables((AbstractServer) (Object) this, player);
            ci.cancel();
        }
    }
}
