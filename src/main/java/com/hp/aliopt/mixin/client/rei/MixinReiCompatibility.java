package com.hp.aliopt.mixin.client.rei;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.ali.compatibility.common.BlockLootType;
import com.yanny.ali.compatibility.common.EntityLootType;
import com.yanny.ali.compatibility.common.GameplayLootType;
import com.yanny.ali.compatibility.common.TradeLootType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * 修复 REI 兼容层注册期的 O(N^2) 配方归属谓词（C3）：
 * 原版对 LinkedList 执行 lootTypes.contains(type) 线性扫描；改为 IdentityHashMap 支撑集合后降至 O(1)。
 * 无需任何 REI 编译期依赖，运行时由 AlioptMixinPlugin 检测 roughlyenoughitems 后加载。
 */
@Mixin(targets = "com.yanny.ali.rei.compatibility.ReiCompatibility", remap = false)
public abstract class MixinReiCompatibility {
    @Inject(method = "blockPredicate", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastBlockPredicate(List<BlockLootType> lootTypes, CallbackInfoReturnable<BiPredicate<Object, ?>> cir) {
        if (AlioptConfig.enableViewerCompatOpt()) {
            Set<Object> set = aliopt$toIdentitySet(lootTypes);
            cir.setReturnValue((o, r) -> o instanceof BlockLootType && set.contains(o));
        }
    }

    @Inject(method = "entityPredicate", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastEntityPredicate(List<EntityLootType> lootTypes, CallbackInfoReturnable<BiPredicate<Object, ?>> cir) {
        if (AlioptConfig.enableViewerCompatOpt()) {
            Set<Object> set = aliopt$toIdentitySet(lootTypes);
            cir.setReturnValue((o, r) -> o instanceof EntityLootType && set.contains(o));
        }
    }

    @Inject(method = "gameplayPredicate", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGameplayPredicate(List<GameplayLootType> lootTypes, CallbackInfoReturnable<BiPredicate<Object, ?>> cir) {
        if (AlioptConfig.enableViewerCompatOpt()) {
            Set<Object> set = aliopt$toIdentitySet(lootTypes);
            cir.setReturnValue((o, r) -> o instanceof GameplayLootType && set.contains(o));
        }
    }

    @Inject(method = "tradePredicate", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastTradePredicate(List<TradeLootType> lootTypes, CallbackInfoReturnable<BiPredicate<Object, ?>> cir) {
        if (AlioptConfig.enableViewerCompatOpt()) {
            Set<Object> set = aliopt$toIdentitySet(lootTypes);
            cir.setReturnValue((o, r) -> o instanceof TradeLootType && set.contains(o));
        }
    }

    @Unique
    private static Set<Object> aliopt$toIdentitySet(List<?> list) {
        Set<Object> set = Collections.newSetFromMap(new IdentityHashMap<>(Math.max(16, list.size() * 2)));
        set.addAll(list);
        return set;
    }
}
