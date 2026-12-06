package com.hp.aliopt.mixin;

import com.hp.aliopt.mixin.accessor.LootContextAccessor;
import com.hp.aliopt.opt.ProbeLootContextAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 为 LootContext 增加极轻量的探测期 queriedLootTableId 访问标记与强制覆盖写入口，供 GLM 快速探测器安全复用上下文。
 */
@Mixin(LootContext.class)
public abstract class MixinLootContext implements ProbeLootContextAccess {
    @Shadow(remap = false)
    private ResourceLocation queriedLootTableId;

    @Unique
    private boolean aliopt$probeTrackTableId;

    @Unique
    private boolean aliopt$accessedTableId;

    @Override
    public void aliopt$beginTableIdTrack() {
        this.aliopt$accessedTableId = false;
        this.aliopt$probeTrackTableId = true;
    }

    @Override
    public boolean aliopt$endTableIdTrack() {
        this.aliopt$probeTrackTableId = false;
        return this.aliopt$accessedTableId;
    }

    @Override
    public void aliopt$clearVisited() {
        ((LootContextAccessor) this).aliopt$getVisitedElements().clear();
    }

    @Override
    public void aliopt$forceSetQueriedLootTableId(ResourceLocation id) {
        this.queriedLootTableId = id;
    }

    @Inject(method = "getQueriedLootTableId", at = @At("HEAD"), remap = false)
    private void aliopt$onGetQueriedLootTableId(CallbackInfoReturnable<ResourceLocation> cir) {
        if (this.aliopt$probeTrackTableId) {
            this.aliopt$accessedTableId = true;
        }
    }
}
