package com.hp.aliopt.mixin.client.rei;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.ali.api.IDataNode;
import com.yanny.ali.compatibility.common.BlockLootType;
import com.yanny.ali.compatibility.common.IType;
import com.yanny.ali.compatibility.common.EntityLootType;
import com.yanny.ali.compatibility.common.GameplayLootType;
import com.yanny.ali.compatibility.common.TradeLootType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;

/** 先按掉落节点定位配方，再按上游的记录相等规则判断归属，保留共享节点的不同配方。 */
@Mixin(targets = "com.yanny.ali.rei.compatibility.ReiCompatibility", remap = false)
public abstract class MixinReiCompatibility {
    @Inject(method = "blockPredicate", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastBlockPredicate(List<BlockLootType> lootTypes, CallbackInfoReturnable<BiPredicate<Object, ?>> cir) {
        if (AlioptConfig.enableViewerCompatOpt()) {
            cir.setReturnValue(aliopt$index(BlockLootType.class, lootTypes));
        }
    }

    @Inject(method = "entityPredicate", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastEntityPredicate(List<EntityLootType> lootTypes, CallbackInfoReturnable<BiPredicate<Object, ?>> cir) {
        if (AlioptConfig.enableViewerCompatOpt()) {
            cir.setReturnValue(aliopt$index(EntityLootType.class, lootTypes));
        }
    }

    @Inject(method = "gameplayPredicate", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGameplayPredicate(List<GameplayLootType> lootTypes, CallbackInfoReturnable<BiPredicate<Object, ?>> cir) {
        if (AlioptConfig.enableViewerCompatOpt()) {
            cir.setReturnValue(aliopt$index(GameplayLootType.class, lootTypes));
        }
    }

    @Inject(method = "tradePredicate", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastTradePredicate(List<TradeLootType> lootTypes, CallbackInfoReturnable<BiPredicate<Object, ?>> cir) {
        if (AlioptConfig.enableViewerCompatOpt()) {
            cir.setReturnValue(aliopt$index(TradeLootType.class, lootTypes));
        }
    }

    @Unique
    private static <T extends IType> BiPredicate<Object, ?> aliopt$index(Class<T> type, List<T> recipes) {
        Map<IDataNode, T> first = new HashMap<>(Math.max(16, recipes.size() * 2));
        Set<T> variants = new HashSet<>();
        for (T recipe : recipes) {
            if (recipe != null && first.putIfAbsent(recipe.entry(), recipe) != null) {
                variants.add(recipe);
            }
        }
        return (candidate, reason) -> {
            if (!type.isInstance(candidate)) {
                return false;
            }
            T match = first.get(((IType) candidate).entry());
            return match != null && (match == candidate || candidate.equals(match) || variants.contains(candidate));
        };
    }
}
