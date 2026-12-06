package com.hp.aliopt.mixin.accessor;

import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.storage.loot.functions.EnchantRandomlyFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * 访问 EnchantRandomlyFunction 内部候选附魔列表字段。
 */
@Mixin(EnchantRandomlyFunction.class)
public interface EnchantRandomlyFunctionAccessor {
    @Accessor("enchantments")
    List<Enchantment> aliopt$getEnchantments();
}
