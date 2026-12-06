package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.FastCompressionUtils;
import com.yanny.aci.network.NetworkUtils;
import io.netty.buffer.ByteBuf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.BiConsumer;

/**
 * 优化 ACI NetworkUtils.compressAndStoreData，采用 64KB 缓冲与可配置快速 GZIP 压缩等级。
 */
@Mixin(value = NetworkUtils.class, remap = false)
public abstract class MixinNetworkUtils {
    @Inject(method = "compressAndStoreData", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastCompress(String modId, ByteBuf rawBuf, BiConsumer<Integer, byte[]> chunkConsumer, CallbackInfo ci) {
        if (AlioptConfig.enableFastCompression()) {
            FastCompressionUtils.compressAndStoreData(modId, rawBuf, chunkConsumer);
            ci.cancel();
        }
    }
}
