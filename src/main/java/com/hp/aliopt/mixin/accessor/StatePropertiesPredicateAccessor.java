package com.hp.aliopt.mixin.accessor;

import net.minecraft.advancements.critereon.StatePropertiesPredicate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * 访问 StatePropertiesPredicate 内部属性匹配器列表，用于判定属性条件是否为空。
 */
@Mixin(StatePropertiesPredicate.class)
public interface StatePropertiesPredicateAccessor {
    @Accessor("properties")
    List<?> aliopt$getProperties();
}
