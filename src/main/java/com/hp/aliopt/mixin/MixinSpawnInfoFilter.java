package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.configuration.SpawnInfoFilter;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 为 SpawnInfoFilter.test 提供 O(1) HashSet 实体名单查询，替代每次遍历 List（H3）。
 */
@Mixin(value = SpawnInfoFilter.class, remap = false)
public abstract class MixinSpawnInfoFilter {
    @Shadow
    public List<ResourceLocation> entities;

    @Shadow
    public boolean whitelist;

    @Unique
    @Nullable
    private List<ResourceLocation> aliopt$cachedListRef;

    @Unique
    private int aliopt$cachedListSize = -1;

    @Unique
    @Nullable
    private Set<ResourceLocation> aliopt$cachedSet;

    @Inject(method = "test(Lnet/minecraft/world/entity/EntityType;)Z", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastTest(EntityType<?> type, CallbackInfoReturnable<Boolean> cir) {
        if (!AlioptConfig.enablePageCollectionOpt()) {
            return;
        }
        List<ResourceLocation> list = this.entities;
        if (list == null || list.isEmpty()) {
            cir.setReturnValue(!this.whitelist);
            return;
        }
        if (list.size() <= 4) {
            return;
        }
        Set<ResourceLocation> set = this.aliopt$cachedSet;
        if (set == null || this.aliopt$cachedListRef != list || this.aliopt$cachedListSize != list.size()) {
            HashSet<ResourceLocation> rebuilt = new HashSet<>(list.size() * 2);
            rebuilt.addAll(list);
            this.aliopt$cachedSet = rebuilt;
            this.aliopt$cachedListRef = list;
            this.aliopt$cachedListSize = list.size();
            set = rebuilt;
        }
        cir.setReturnValue(set.contains(BuiltInRegistries.ENTITY_TYPE.getKey(type)) == this.whitelist);
    }
}
