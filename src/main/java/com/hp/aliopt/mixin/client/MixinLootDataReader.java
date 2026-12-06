package com.hp.aliopt.mixin.client;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.FastCompressionUtils;
import com.hp.aliopt.opt.WireCodecOptHelper;
import com.yanny.ali.api.IClientUtils;
import com.yanny.ali.api.IDataNode;
import com.yanny.ali.network.LootDataReader;
import com.yanny.ali.plugin.common.trades.TradeNode;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.function.BiFunction;

/**
 * 优化 LootDataReader（C4 & M2）：
 * 1. 同步兼容 decompress 的本地无压缩帧与 64KB 缓冲 GZIP 解压。
 * 2. readLootData 复用高频节点类型 ResourceLocation 缓存，readTradeData 将 TradeNode 工厂查找提到循环外。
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

    @Inject(method = "readLootData", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastReadLootData(
            IClientUtils utils,
            RegistryFriendlyByteBuf readerBuf,
            Map<ResourceLocation, IDataNode> lootData,
            CallbackInfo ci
    ) {
        if (!AlioptConfig.enableEncodeDecodeOpt()) {
            return;
        }
        int lootDataCount = readerBuf.readInt();
        for (int i = 0; i < lootDataCount; ++i) {
            ResourceLocation location = readerBuf.readResourceLocation();
            ResourceLocation id = WireCodecOptHelper.readResourceLocation(readerBuf);
            lootData.put(location, utils.getDataNodeFactory(id).apply(utils, readerBuf));
        }
        ci.cancel();
    }

    @Inject(method = "readTradeData", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastReadTradeData(
            IClientUtils utils,
            RegistryFriendlyByteBuf buf,
            Map<ResourceLocation, IDataNode> tradeData,
            CallbackInfo ci
    ) {
        if (!AlioptConfig.enableEncodeDecodeOpt()) {
            return;
        }
        int tradeDataCount = buf.readInt();
        if (tradeDataCount > 0) {
            BiFunction<IClientUtils, RegistryFriendlyByteBuf, IDataNode> factory = utils.getDataNodeFactory(TradeNode.ID);
            for (int i = 0; i < tradeDataCount; ++i) {
                ResourceLocation location = buf.readResourceLocation();
                tradeData.put(location, factory.apply(utils, buf));
            }
        }
        ci.cancel();
    }
}
