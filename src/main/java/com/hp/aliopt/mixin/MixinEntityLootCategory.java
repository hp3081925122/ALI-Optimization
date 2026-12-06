package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.mojang.datafixers.util.Either;
import com.yanny.ali.configuration.EntityLootCategory;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Optional;

/**
 * 以零分配循环替换 EntityLootCategory.validate 中的 Stream 管道。
 */
@Mixin(value = EntityLootCategory.class, remap = false)
public abstract class MixinEntityLootCategory {
    @Shadow
    @Final
    private List<Either<TagKey<EntityType<?>>, EntityType<?>>> entityTypes;

    @SuppressWarnings("deprecation")
    @Inject(method = "validate(Lnet/minecraft/world/entity/EntityType;)Z", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastValidate(EntityType<?> entityType, CallbackInfoReturnable<Boolean> cir) {
        if (!AlioptConfig.enablePageCollectionOpt()) {
            return;
        }
        int size = this.entityTypes.size();
        if (size == 0) {
            cir.setReturnValue(true);
            return;
        }
        for (int i = 0; i < size; ++i) {
            Either<TagKey<EntityType<?>>, EntityType<?>> either = this.entityTypes.get(i);
            Optional<TagKey<EntityType<?>>> left = either.left();
            if (left.isPresent()) {
                if (entityType.builtInRegistryHolder().is(left.get())) {
                    cir.setReturnValue(true);
                    return;
                }
            } else {
                Optional<EntityType<?>> right = either.right();
                if (right.isPresent() && right.get() == entityType) {
                    cir.setReturnValue(true);
                    return;
                }
            }
        }
        cir.setReturnValue(false);
    }
}
