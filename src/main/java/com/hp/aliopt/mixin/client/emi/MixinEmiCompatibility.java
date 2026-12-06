package com.hp.aliopt.mixin.client.emi;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.ali.configuration.LootCategory;
import com.yanny.ali.emi.compatibility.EmiCompatibility;
import dev.emi.emi.api.EmiRegistry;
import net.minecraft.world.item.crafting.Ingredient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * 修复 EMI 兼容层每个配方重复注册整套工作站催化剂的问题（C4）：
 * 原版在 addRecipe 中对同一分类的每条配方都重复调用 registry.addWorkstation；
 * 改为每轮 registerData 仅在分类首次注册配方时返回完整催化剂列表，后续配方直接跳过。
 */
@Mixin(value = EmiCompatibility.class, remap = false)
public abstract class MixinEmiCompatibility {
    @Unique
    private static final ThreadLocal<Set<LootCategory<?>>> ALIOPT_REGISTERED_CATEGORIES = new ThreadLocal<>();

    @Inject(method = "registerData", at = @At("HEAD"))
    private void aliopt$onRegisterDataStart(EmiRegistry registry, byte[] fullCompressedData, CallbackInfo ci) {
        if (AlioptConfig.enableViewerCompatOpt()) {
            ALIOPT_REGISTERED_CATEGORIES.set(Collections.newSetFromMap(new IdentityHashMap<>(32)));
        } else {
            ALIOPT_REGISTERED_CATEGORIES.remove();
        }
    }

    @Inject(method = "registerData", at = @At("RETURN"))
    private void aliopt$onRegisterDataEnd(EmiRegistry registry, byte[] fullCompressedData, CallbackInfo ci) {
        ALIOPT_REGISTERED_CATEGORIES.remove();
    }

    @Redirect(
            method = "addRecipe",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/yanny/ali/configuration/LootCategory;getCatalysts()Ljava/util/List;",
                    ordinal = 0
            )
    )
    private static List<Ingredient> aliopt$dedupWorkstationCatalysts(LootCategory<?> category) {
        if (!AlioptConfig.enableViewerCompatOpt()) {
            return category.getCatalysts();
        }
        Set<LootCategory<?>> registered = ALIOPT_REGISTERED_CATEGORIES.get();
        if (registered != null && !registered.add(category)) {
            return Collections.emptyList();
        }
        return category.getCatalysts();
    }
}
