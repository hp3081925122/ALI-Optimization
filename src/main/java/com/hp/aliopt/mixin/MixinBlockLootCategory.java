package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.mojang.datafixers.util.Either;
import com.yanny.ali.configuration.BlockLootCategory;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Optional;

/**
 * 以零分配循环替换 BlockLootCategory.validate 中的 Stream 与 Either.map 装箱开销。
 */
@Mixin(value = BlockLootCategory.class, remap = false)
public abstract class MixinBlockLootCategory {
    @Shadow
    @Final
    private List<Either<TagKey<Block>, Block>> blocks;

    @SuppressWarnings("deprecation")
    @Inject(method = "validate(Lnet/minecraft/world/level/block/Block;)Z", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastValidate(Block block, CallbackInfoReturnable<Boolean> cir) {
        if (!AlioptConfig.enablePageCollectionOpt()) {
            return;
        }
        int size = this.blocks.size();
        if (size == 0) {
            cir.setReturnValue(true);
            return;
        }
        for (int i = 0; i < size; ++i) {
            Either<TagKey<Block>, Block> either = this.blocks.get(i);
            Optional<TagKey<Block>> left = either.left();
            if (left.isPresent()) {
                if (block.builtInRegistryHolder().is(left.get())) {
                    cir.setReturnValue(true);
                    return;
                }
            } else {
                Optional<Block> right = either.right();
                if (right.isPresent() && right.get() == block) {
                    cir.setReturnValue(true);
                    return;
                }
            }
        }
        cir.setReturnValue(false);
    }
}
