package com.hp.aliopt.mixin.client.jei;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.ali.jei.compatibility.jei.JeiBlockSlotWidget;
import com.yanny.ali.mixin.MixinVegetationBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 优化 JeiBlockSlotWidget 植物底座检测（M4）：
 * 对同一植物方块仅计算一次 invokeAliMayPlaceOn 结果并缓存，避免每帧重复判定耕地/草方块底座。
 */
@Mixin(value = JeiBlockSlotWidget.class, remap = false)
public abstract class MixinJeiBlockSlotWidget {
    @Unique
    private byte aliopt$farmlandAllowed = -1;

    @Redirect(
            method = "drawWidget",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/yanny/ali/mixin/MixinVegetationBlock;invokeAliMayPlaceOn(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Z"
            )
    )
    private boolean aliopt$cachedMayPlaceOn(MixinVegetationBlock instance, BlockState state, BlockGetter level, BlockPos pos) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return instance.invokeAliMayPlaceOn(state, level, pos);
        }
        if (this.aliopt$farmlandAllowed < 0) {
            this.aliopt$farmlandAllowed = instance.invokeAliMayPlaceOn(state, level, pos) ? (byte) 1 : (byte) 0;
        }
        return this.aliopt$farmlandAllowed == 1;
    }
}
