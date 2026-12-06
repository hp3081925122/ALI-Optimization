package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.entity.EntityType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 EntityTypePredicate$TypePredicate 内部实体类型字段。
 */
@Mixin(targets = "net.minecraft.advancements.critereon.EntityTypePredicate$TypePredicate")
public interface EntityTypePredicateTypeAccessor {
    @Accessor("type")
    EntityType<?> aliopt$getType();
}
