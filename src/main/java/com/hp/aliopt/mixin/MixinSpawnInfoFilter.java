package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.configuration.SpawnInfoFilter;
import com.yanny.aci.spawn.SpawnInfo;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** 只在扫描当前世界时使用名单快照，不在用户可修改的配置对象上长期保存缓存。 */
@Mixin(value = SpawnInfo.class, remap = false)
public abstract class MixinSpawnInfoFilter {
    @ModifyVariable(method = "<init>", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private static Predicate<EntityType<?>> aliopt$indexFilter(Predicate<EntityType<?>> predicate) {
        if (!AlioptConfig.enablePageCollectionOpt() || !(predicate instanceof SpawnInfoFilter filter)
                || filter.getClass() != SpawnInfoFilter.class) {
            return predicate;
        }
        List<ResourceLocation> ids = filter.entities;
        if (ids == null || ids.size() <= 4) {
            return predicate;
        }
        Set<ResourceLocation> index = new HashSet<>(ids);
        boolean whitelist = filter.whitelist;
        return type -> index.contains(BuiltInRegistries.ENTITY_TYPE.getKey(type)) == whitelist;
    }
}
