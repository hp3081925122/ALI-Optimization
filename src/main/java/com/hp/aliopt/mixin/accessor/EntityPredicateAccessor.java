package com.hp.aliopt.mixin.accessor;

import net.minecraft.advancements.critereon.DistancePredicate;
import net.minecraft.advancements.critereon.EntityEquipmentPredicate;
import net.minecraft.advancements.critereon.EntityFlagsPredicate;
import net.minecraft.advancements.critereon.EntityPredicate;
import net.minecraft.advancements.critereon.EntitySubPredicate;
import net.minecraft.advancements.critereon.EntityTypePredicate;
import net.minecraft.advancements.critereon.LocationPredicate;
import net.minecraft.advancements.critereon.MobEffectsPredicate;
import net.minecraft.advancements.critereon.NbtPredicate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 1.20.1 EntityPredicate 内部各条件字段（供 GLM 倒排索引静态域分析使用）。
 */
@Mixin(EntityPredicate.class)
public interface EntityPredicateAccessor {
    @Accessor("entityType")
    EntityTypePredicate aliopt$getEntityType();

    @Accessor("distanceToPlayer")
    DistancePredicate aliopt$getDistanceToPlayer();

    @Accessor("location")
    LocationPredicate aliopt$getLocation();

    @Accessor("steppingOnLocation")
    LocationPredicate aliopt$getSteppingOnLocation();

    @Accessor("effects")
    MobEffectsPredicate aliopt$getEffects();

    @Accessor("nbt")
    NbtPredicate aliopt$getNbt();

    @Accessor("flags")
    EntityFlagsPredicate aliopt$getFlags();

    @Accessor("equipment")
    EntityEquipmentPredicate aliopt$getEquipment();

    @Accessor("subPredicate")
    EntitySubPredicate aliopt$getSubPredicate();

    @Accessor("vehicle")
    EntityPredicate aliopt$getVehicle();

    @Accessor("passenger")
    EntityPredicate aliopt$getPassenger();

    @Accessor("targetedEntity")
    EntityPredicate aliopt$getTargetedEntity();

    @Accessor("team")
    String aliopt$getTeam();
}
