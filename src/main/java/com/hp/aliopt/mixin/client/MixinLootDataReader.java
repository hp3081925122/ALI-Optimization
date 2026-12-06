package com.hp.aliopt.mixin.client;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.FastCompressionUtils;
import com.yanny.ali.network.LootDataReader;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 同步兼容 LootDataReader.decompress 的本地无压缩帧与 64KB 缓冲 GZIP 解压。
 */
@Mixin(value = LootDataReader.class, remap = false)
public abstract class MixinLootDataReader {
    @Inject(method = "decompress", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastDecompress(
            byte[] fullCompressedData,
            RegistryAccess registryAccess,
            CallbackInfoReturnable<RegistryFriendlyByteBuf> cir
    ) {
        if (!AlioptConfig.enableClientProcessOpt() && !FastCompressionUtils.isLocalRawPayload(fullCompressedData)) {
            return;
        }
        ByteBuf buf = FastCompressionUtils.decompressToByteBuf(fullCompressedData);
        cir.setReturnValue(new RegistryFriendlyByteBuf(buf, registryAccess));
    }
}
