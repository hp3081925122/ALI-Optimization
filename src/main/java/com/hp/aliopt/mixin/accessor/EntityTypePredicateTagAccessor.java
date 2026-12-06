package com.hp.aliopt.mixin.accessor;

import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问 EntityTypePredicate$TagPredicate 内部实体标签字段。
 */
@Mixin(targets = "net.minecraft.advancements.critereon.EntityTypePredicate$TagPredicate")
public interface EntityTypePredicateTagAccessor {
    @Accessor("tag")
    TagKey<EntityType<?>> aliopt$getTag();
}
