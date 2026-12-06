package com.hp.aliopt.mixin.client;

import com.hp.aliopt.Aliopt;
import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ClientProcessHelper;
import com.hp.aliopt.opt.ClientRenderOptHelper;
import com.hp.aliopt.opt.FastCompressionUtils;
import com.hp.aliopt.opt.ParseOptHelper;
import com.yanny.aci.CommonLogUtils;
import com.yanny.aci.tooltip.TooltipLine;
import com.yanny.ali.api.IClientUtils;
import com.yanny.ali.api.IDataNode;
import com.yanny.ali.api.IItemNode;
import com.yanny.ali.compatibility.common.GenericUtils;
import com.yanny.ali.compatibility.common.TradeLootType;
import com.yanny.ali.compatibility.common.TraderHeader;
import com.yanny.ali.network.LootDataReader;
import io.netty.buffer.ByteBuf;
import net.minecraft.client.Minecraft;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import oshi.util.tuples.Pair;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 优化客户端 GenericUtils 的数据解压（兼容本地零压缩直传帧与 64KB 缓冲 GZIP）、物品可见性过滤缓存、
 * 单列表树收集、去重保留判定与村民工作站点查询。
 */
@Mixin(value = GenericUtils.class, remap = false)
public abstract class MixinGenericUtils {
    @Shadow
    @Final
    private static int DOTS_WIDTH;

    @Unique
    private static final ThreadLocal<Long> ALIOPT_PROCESS_START_NS = new ThreadLocal<>();

    @Inject(method = "processData", at = @At("HEAD"))
    private static void aliopt$onProcessDataStart(CallbackInfo ci) {
        ClientRenderOptHelper.clearClientCaches();
        if (AlioptConfig.enableDiagnosticTimingLog()) {
            ALIOPT_PROCESS_START_NS.set(System.nanoTime());
        }
    }

    @Inject(method = "processData", at = @At("RETURN"))
    private static void aliopt$onProcessDataEnd(CallbackInfo ci) {
        if (AlioptConfig.enableDiagnosticTimingLog()) {
            Long start = ALIOPT_PROCESS_START_NS.get();
            ALIOPT_PROCESS_START_NS.remove();
            if (start != null) {
                Aliopt.LOGGER.info(
                        "[aliopt] Client GenericUtils.processData total={}ms",
                        String.format("%.2f", (System.nanoTime() - start) / 1_000_000.0)
                );
            }
        }
    }

    @Inject(method = "decompressLootData", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastDecompressLootData(
            IClientUtils utils,
            byte[] fullCompressedData,
            RegistryAccess registryAccess,
            CallbackInfoReturnable<Pair<Map<ResourceLocation, IDataNode>, Map<ResourceLocation, IDataNode>>> cir
    ) {
        if (!AlioptConfig.enableClientProcessOpt() && !FastCompressionUtils.isLocalRawPayload(fullCompressedData)) {
            return;
        }
        long startNs = AlioptConfig.enableDiagnosticTimingLog() ? System.nanoTime() : 0L;
        HashMap<ResourceLocation, IDataNode> lootData = new HashMap<>(4096);
        HashMap<ResourceLocation, IDataNode> tradeData = new HashMap<>(64);
        if (fullCompressedData == null || fullCompressedData.length == 0) {
            cir.setReturnValue(new Pair<>(lootData, tradeData));
            return;
        }
        boolean localRaw = FastCompressionUtils.isLocalRawPayload(fullCompressedData);
        ByteBuf decompressedBuf = FastCompressionUtils.decompressToByteBuf(fullCompressedData);
        long afterDecompNs = AlioptConfig.enableDiagnosticTimingLog() ? System.nanoTime() : 0L;
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(decompressedBuf, registryAccess);
        ParseOptHelper.beginTagCache();
        try {
            LootDataReader.decode(utils, buf, lootData, tradeData);
        } catch (Throwable e) {
            CommonLogUtils.getLogger("ali").warn("Failed to decode loot data!", e);
        } finally {
            ParseOptHelper.endTagCache();
            buf.release();
        }
        if (AlioptConfig.enableDiagnosticTimingLog()) {
            long endNs = System.nanoTime();
            Aliopt.LOGGER.info(
                    "[aliopt] Client decompressLootData (localRaw={}): decompress={}ms, decode={}ms (loot={}, trades={})",
                    localRaw,
                    String.format("%.2f", (afterDecompNs - startNs) / 1_000_000.0),
                    String.format("%.2f", (endNs - afterDecompNs) / 1_000_000.0),
                    lootData.size(),
                    tradeData.size()
            );
        }
        cir.setReturnValue(new Pair<>(lootData, tradeData));
    }

    @Inject(method = "keepItemNode", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastKeepItemNode(
            IItemNode itemNode,
            Predicate<ItemStack> isVisible,
            CallbackInfoReturnable<Boolean> cir
    ) {
        if (!AlioptConfig.enableClientProcessOpt()) {
            return;
        }
        itemNode.retainItems(isVisible);
        List<ItemStack> items = itemNode.getItems();
        if (items.isEmpty()) {
            cir.setReturnValue(itemNode.getItem().left().filter(ItemStack::isEmpty).isPresent());
        } else {
            // retainItems 已过滤掉全部不可见项，非空列表必然满足任意元素可见
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "collectItems", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastCollectItems(IDataNode node, CallbackInfoReturnable<List<ItemStack>> cir) {
        if (AlioptConfig.enableClientProcessOpt()) {
            cir.setReturnValue(ClientProcessHelper.collectItemsFast(node));
        }
    }

    @Inject(method = "getJobSites", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetJobSites(@Nullable VillagerProfession profession, CallbackInfoReturnable<Set<Block>> cir) {
        if (AlioptConfig.enableClientProcessOpt()) {
            cir.setReturnValue(ClientProcessHelper.getJobSitesFast(profession));
        }
    }

    @ModifyVariable(method = "processData", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private static Predicate<ItemStack> aliopt$memoizeVisibility(Predicate<ItemStack> isVisible) {
        if (AlioptConfig.enableClientProcessOpt() && isVisible != null) {
            return ClientProcessHelper.memoizeVisibility(isVisible);
        }
        return isVisible;
    }

    @Inject(method = "getFallbackText", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetFallbackText(String fallback, CallbackInfoReturnable<String> cir) {
        if (AlioptConfig.enableViewerCompatOpt()) {
            cir.setReturnValue(ClientRenderOptHelper.getFallbackTextFast(fallback));
        }
    }

    @Inject(method = "ellipsis", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastEllipsis(String text, String fallback, int maxWidth, CallbackInfoReturnable<Component> cir) {
        if (AlioptConfig.enableViewerCompatOpt()) {
            cir.setReturnValue(ClientRenderOptHelper.ellipsisFast(text, fallback, maxWidth, DOTS_WIDTH));
        }
    }

    @Inject(method = "prepareTraderHeader", at = @At("HEAD"), cancellable = true)
    private static void aliopt$cachedTraderHeaderHead(TradeLootType type, int maxWidth, CallbackInfoReturnable<TraderHeader> cir) {
        if (!AlioptConfig.enableViewerCompatOpt()) {
            return;
        }
        TraderHeader cached = ClientRenderOptHelper.getCachedTraderHeader(type, maxWidth);
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "prepareTraderHeader", at = @At("RETURN"))
    private static void aliopt$cachedTraderHeaderReturn(TradeLootType type, int maxWidth, CallbackInfoReturnable<TraderHeader> cir) {
        if (AlioptConfig.enableViewerCompatOpt() && cir.getReturnValue() != null) {
            ClientRenderOptHelper.putCachedTraderHeader(type, maxWidth, cir.getReturnValue());
        }
    }

    @Inject(method = "getEntityNameTooltip", at = @At("HEAD"), cancellable = true)
    private static void aliopt$cachedEntityNameTooltipHead(EntityType<?> type, CallbackInfoReturnable<List<TooltipLine>> cir) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        boolean advanced = Minecraft.getInstance().options.advancedItemTooltips;
        List<TooltipLine> cached = ClientRenderOptHelper.getCachedEntityNameTooltip(type, advanced);
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "getEntityNameTooltip", at = @At("RETURN"), cancellable = true)
    private static void aliopt$cachedEntityNameTooltipReturn(EntityType<?> type, CallbackInfoReturnable<List<TooltipLine>> cir) {
        if (AlioptConfig.enableClientRenderOpt() && cir.getReturnValue() != null) {
            boolean advanced = Minecraft.getInstance().options.advancedItemTooltips;
            cir.setReturnValue(ClientRenderOptHelper.putCachedEntityNameTooltip(type, advanced, cir.getReturnValue()));
        }
    }
}
