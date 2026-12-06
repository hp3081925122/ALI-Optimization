package com.hp.aliopt.mixin.accessor;

import net.minecraft.core.HolderSet;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.storage.loot.functions.EnchantRandomlyFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Optional;

/**
 * 访问 EnchantRandomlyFunction 私有配置字段，供随机附魔快速扫描路径使用。
 */
@Mixin(EnchantRandomlyFunction.class)
public interface EnchantRandomlyFunctionAccessor {
    @Accessor("options")
    Optional<HolderSet<Enchantment>> aliopt$getOptions();

    @Accessor("onlyCompatible")
    boolean aliopt$isOnlyCompatible();
}
