package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.ali.configuration.GameplayLootCategory;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 优化 GameplayLootCategory.validate：仅拼接一次 ResourceLocation.toString()，避免循环内重复创建 String 与 Stream。
 */
@Mixin(value = GameplayLootCategory.class, remap = false)
public abstract class MixinGameplayLootCategory {
    @Shadow
    @Final
    private List<Pattern> patterns;

    @Inject(method = "validate(Lnet/minecraft/resources/ResourceLocation;)Z", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastValidate(ResourceLocation path, CallbackInfoReturnable<Boolean> cir) {
        if (!AlioptConfig.enablePageCollectionOpt()) {
            return;
        }
        int size = this.patterns.size();
        if (size == 0) {
            cir.setReturnValue(false);
            return;
        }
        String str = path.toString();
        for (int i = 0; i < size; ++i) {
            if (this.patterns.get(i).matcher(str).find()) {
                cir.setReturnValue(true);
                return;
            }
        }
        cir.setReturnValue(false);
    }
}
