package com.hp.aliopt.opt;

import com.google.common.base.Suppliers;
import com.hp.aliopt.AliGeneration;
import com.hp.aliopt.Aliopt;
import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.AbstractServerAccessor;
import com.hp.aliopt.mixin.accessor.AliServerRegistryAccessor;
import com.hp.aliopt.mixin.accessor.CompositeEntryBaseAccessor;
import com.hp.aliopt.mixin.accessor.LootItemAccessor;
import com.hp.aliopt.mixin.accessor.LootPoolAccessor;
import com.hp.aliopt.mixin.accessor.LootPoolEntryAccessor;
import com.hp.aliopt.mixin.accessor.LootPoolSingletonAccessor;
import com.hp.aliopt.mixin.accessor.LootTableAccessor;
import com.hp.aliopt.mixin.accessor.NestedLootTableAccessor;
import com.hp.aliopt.mixin.accessor.TagEntryAccessor;
import com.yanny.aci.CommonLogUtils;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.network.NetworkUtils;
import com.yanny.aci.spawn.SpawnInfo;
import com.yanny.aci.tooltip.TooltipBuilder;
import com.yanny.aci.tooltip.TooltipContext;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.ali.Utils;
import com.yanny.ali.api.IDataNode;
import com.yanny.ali.api.IItemNode;
import com.yanny.ali.api.ILootModifier;
import com.yanny.ali.api.ListNode;
import com.yanny.ali.configuration.AliConfig;
import com.yanny.ali.configuration.BlockLootCategory;
import com.yanny.ali.configuration.EntityLootCategory;
import com.yanny.ali.configuration.GameplayLootCategory;
import com.yanny.ali.configuration.TradeLootCategory;
import com.yanny.ali.language.Lang;
import com.yanny.ali.manager.AliCommonRegistry;
import com.yanny.ali.manager.AliServerRegistry;
import com.yanny.ali.manager.PluginManager;
import com.yanny.ali.network.AbstractServer;
import com.yanny.ali.network.DoneMessage;
import com.yanny.ali.network.LootDataChunkMessage;
import com.yanny.ali.network.StartMessage;
import com.yanny.ali.platform.Services;
import com.yanny.ali.plugin.common.EntityLootTableResolver;
import com.yanny.ali.plugin.common.NodeUtils;
import com.yanny.ali.plugin.common.TraderDetector;
import com.yanny.ali.plugin.common.nodes.EntityLootTableNode;
import com.yanny.ali.plugin.common.nodes.LootTableNode;
import com.yanny.ali.plugin.common.trades.TradeNode;
import com.yanny.ali.plugin.server.TooltipUtils;
import com.yanny.ali.plugin.glm.IPageLootModifier;
import com.yanny.ali.plugin.glm.LootPage;
import com.yanny.ali.plugin.glm.Match;
import com.yanny.ali.plugin.glm.PageMatch;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.context.ContextKeySet;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.AlternativesEntry;
import net.minecraft.world.level.storage.loot.entries.EmptyLootItem;
import net.minecraft.world.level.storage.loot.entries.EntryGroup;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.NestedLootTable;
import net.minecraft.world.level.storage.loot.entries.SequentialEntry;
import net.minecraft.world.level.storage.loot.entries.TagEntry;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.NumberProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 优化后的服务端战利品解析与同步管线：
 * - 第一阶段（服务端主线程，约百毫秒级）：采集战利品表、实体页、未注册商人检测与交易解析（涉及 ServerLevel / Entity.create）。
 * - 第二阶段（可选后台单线程异步执行）：SpawnInfo、GLM 倒排索引评估、页面节点构建、编码与压缩/本地直传打包。
 * - 同步阶段：若后台尚未完成则无阻塞挂起回调，单人内存连接优先零压缩直传，远程/局域网玩家按需兼容分片发送。
 */
public final class FastLootServerPipeline {
    private static final Logger ALI_LOGGER = CommonLogUtils.getLogger("ali");
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "aliopt-loot-worker");
        t.setDaemon(true);
        return t;
    });

    private static final AtomicLong GENERATION = new AtomicLong();
    private static final Set<ServerPlayer> WAITING = Collections.newSetFromMap(new IdentityHashMap<>());

    // 以下状态只由服务端主线程更新，后台只构建本轮的私有快照。
    private static @Nullable CompletableFuture<Encoded> currentBuildFuture;
    private static @Nullable Runnable pendingRead;
    private static boolean pendingRegistration;
    private static byte @Nullable [] localRawPayload;
    private static @Nullable AbstractServer publishedServer;

    private FastLootServerPipeline() {
    }

    private record Encoded(byte @Nullable [] raw, List<LootDataChunkMessage> chunks) {
    }

    public static boolean isBuilding() {
        return currentBuildFuture != null;
    }

    public static boolean handlesSync() {
        return isBuilding() || localRawPayload != null;
    }

    // 上游会在同一个主线程任务中先重注册，再读表。合并连续重载，只执行最后一次。
    public static boolean deferRegistryReload() {
        if (!isBuilding()) {
            return false;
        }
        GENERATION.incrementAndGet();
        pendingRegistration = true;
        Aliopt.LOGGER.debug("[aliopt] Postponing registry reset until the previous loot build has exited");
        return true;
    }

    public static boolean stop() {
        GENERATION.incrementAndGet();
        pendingRegistration = false;
        pendingRead = null;
        WAITING.clear();
        localRawPayload = null;
        if (publishedServer != null) {
            ((AbstractServerAccessor) (Object) publishedServer).aliopt$getChunks().clear();
            publishedServer = null;
        }
        CompletableFuture<Encoded> future = currentBuildFuture;
        currentBuildFuture = null;
        if (future != null && !future.isDone()) {
            try {
                future.get(15L, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (java.util.concurrent.ExecutionException e) {
                Aliopt.LOGGER.warn("[aliopt] Loot build failed during shutdown", e.getCause());
            } catch (java.util.concurrent.TimeoutException e) {
                Aliopt.LOGGER.warn("[aliopt] Detaching the stopped server's busy loot registry");
            }
            if (!future.isDone()) {
                // 不在工作线程仍使用注册表时清空它。该注册表不再用于新世界。
                PluginManager.getInstance().serverRegistry = null;
                return true;
            }
        }
        return false;
    }

    public static void readLootTables(AbstractServer server, ReloadableServerRegistries.Holder manager) {
        if (isBuilding()) {
            GENERATION.incrementAndGet();
            pendingRead = () -> readLootTables(server, manager);
            return;
        }
        startBuild(server, manager, null);
    }

    private static void startBuild(AbstractServer server, ReloadableServerRegistries.Holder manager,
                                   @Nullable Map<Identifier, LootTable> recoveryTables) {
        long gen = GENERATION.incrementAndGet();
        AliServerRegistry serverRegistry = PluginManager.getInstance().serverRegistry;
        if (serverRegistry == null) {
            return;
        }

        long totalStart = System.currentTimeMillis();
        ALI_LOGGER.info("Started reading loot info");
        AliConfig config = PluginManager.getInstance().commonRegistry.getConfiguration();
        ServerLevel serverLevel = serverRegistry.getServerLevel();
        RegistryAccess registryAccess = serverLevel.registryAccess();
        HolderLookup.Provider lootLookup = manager.lookup();
        MinecraftServer mcServer = serverLevel.getServer();
        boolean isDedicated = mcServer.isDedicatedServer();

        // 资源重载会向同一管理器写入下一批附加表。只在主线程取出本批，后台不能再清它。
        Map<Identifier, LootTable> fakeTables = recoveryTables;
        if (fakeTables == null) {
            var source = server.getFakeLootDataManager(lootLookup);
            fakeTables = new HashMap<>(source.getLootTables());
            source.clearLootTables();
        }
        PhaseOneSnapshot snapshot;
        TooltipContext.setPalette(serverRegistry.getTooltipCache());
        ParseOptHelper.beginTagCache();
        try {
            snapshot = runServerThreadPhase(fakeTables, manager, serverRegistry, config, serverLevel, registryAccess, lootLookup, isDedicated, totalStart);
        } catch (Throwable error) {
            ParseOptHelper.clearServerCaches();
            serverRegistry.clearCaches();
            throw error;
        } finally {
            ParseOptHelper.endTagCache();
            LootApi.INSTANCE.clearParseCaches();
            TooltipContext.clear();
            TooltipContext.clearPalette();
        }
        boolean async = AlioptConfig.enableAsyncServerRead();
        if (AlioptConfig.enableDiagnosticTimingLog()) {
            Aliopt.LOGGER.info("[aliopt] Server phase1 (main thread) finished in {}ms (pages={}, trades={}, async={})",
                    System.currentTimeMillis() - totalStart, snapshot.pages.size(), snapshot.tradeNodes.size(), async);
        }

        if (!async) {
            Encoded result = runWorkerPhase(serverRegistry, config, snapshot, gen);
            if (result != null && !isCancelled(gen)) {
                publish(server, result);
            }
            return;
        }

        CompletableFuture<Encoded> future = CompletableFuture.supplyAsync(
                () -> runWorkerPhase(serverRegistry, config, snapshot, gen), WORKER);
        currentBuildFuture = future;
        future.whenCompleteAsync((result, error) -> {
            if (currentBuildFuture != future || PluginManager.getInstance().serverRegistry != serverRegistry) {
                return;
            }
            currentBuildFuture = null;
            Runnable next = pendingRead;
            pendingRead = null;
            boolean register = pendingRegistration;
            pendingRegistration = false;
            try {
                if (register) {
                    PluginManager.getInstance().reloadServer();
                }
                if (next != null) {
                    next.run();
                    return;
                }
                if (isCancelled(gen)) {
                    return;
                }
                if (error == null && result != null) {
                    publish(server, result);
                    return;
                }
                if (recoveryTables == null) {
                    Aliopt.LOGGER.warn("[aliopt] Loot build {} failed, rebuilding the snapshot once", gen, error);
                    PluginManager.getInstance().reloadServer();
                    startBuild(server, manager, snapshot.fakeLootTables);
                    return;
                }
                handleFailure(server, error);
            } catch (Throwable failure) {
                handleFailure(server, failure);
            }
        }, mcServer);
    }

    private static void handleFailure(AbstractServer server, @Nullable Throwable failure) {
        Aliopt.LOGGER.error("[aliopt] Loot build failed after recovery", failure);
        if (publishedServer != server) {
            // 首次构建也失败时发送协议规定的三个空集合，零分片会使 ACI 以接收不完整结束。
            ByteBuf empty = Unpooled.buffer(9);
            empty.writeByte(0).writeInt(0).writeInt(0);
            ArrayList<LootDataChunkMessage> chunks = new ArrayList<>(1);
            FastCompressionUtils.compressAndStoreData("ali", empty, (i, data) -> chunks.add(new LootDataChunkMessage(i, data)));
            publish(server, new Encoded(null, chunks));
        } else {
            Aliopt.LOGGER.warn("[aliopt] Keeping the last complete loot snapshot for this server");
            notifyWaiting(server);
        }
    }

    private static void publish(AbstractServer server, Encoded result) {
        List<LootDataChunkMessage> chunks = ((AbstractServerAccessor) (Object) server).aliopt$getChunks();
        chunks.clear();
        chunks.addAll(result.chunks);
        localRawPayload = result.raw;
        publishedServer = server;
        if (AlioptConfig.enableDiagnosticTimingLog()) {
            Aliopt.LOGGER.info("[aliopt] Published loot snapshot (chunks={}, local={}, waiting={})",
                    chunks.size(), localRawPayload != null, WAITING.size());
        }
        notifyWaiting(server);
    }

    private static void notifyWaiting(AbstractServer server) {
        if (WAITING.isEmpty()) {
            return;
        }
        List<ServerPlayer> recipients = List.copyOf(WAITING);
        WAITING.clear();
        for (ServerPlayer player : recipients) {
            if (!player.hasDisconnected()) {
                try {
                    deliverToPlayer(server, player);
                } catch (Throwable failure) {
                    ALI_LOGGER.warn("Failed to sync deferred loot data to {}", player.getScoreboardName(), failure);
                }
            }
        }
    }

    public static void syncLootTables(AbstractServer server, Player player) {
        if (player instanceof ServerPlayer serverPlayer && !serverPlayer.hasDisconnected()) {
            if (isBuilding()) {
                WAITING.add(serverPlayer);
            } else {
                deliverToPlayer(server, serverPlayer);
            }
        }
    }

    private static void deliverToPlayer(AbstractServer server, ServerPlayer serverPlayer) {
        // 单人内置服务端本地内存连接：直接将未压缩原始数据写入本地 AliClientRegistry，零分片零压缩
        byte[] raw = localRawPayload;
        if (AlioptConfig.enableFastLocalSync()
                && raw != null
                && serverPlayer.connection.getConnection().isMemoryConnection()) {
            if (LocalSyncBridge.tryDeliverToLocalClient(raw)) {
                ALI_LOGGER.info("Started syncing loot info to {}", serverPlayer.getScoreboardName());
                ALI_LOGGER.info("Finished syncing loot info to {}", serverPlayer.getScoreboardName());
                if (AlioptConfig.enableDiagnosticTimingLog()) {
                    Aliopt.LOGGER.info("[aliopt] Delivered {} bytes via fast local memory handoff to {}", raw.length, serverPlayer.getScoreboardName());
                }
                return;
            }
        }

        // 远程/局域网玩家或回退路径：按需惰性压缩为标准 GZIP 分片后按原版 ALI 协议发送
        AbstractServerAccessor accessor = (AbstractServerAccessor) (Object) server;
        List<LootDataChunkMessage> chunks = accessor.aliopt$getChunks();
        if (chunks.isEmpty() && raw != null) {
            ArrayList<LootDataChunkMessage> remote = new ArrayList<>();
            FastCompressionUtils.compressLocalRawToChunks("ali", raw, (i, data) -> remote.add(new LootDataChunkMessage(i, data)));
            chunks.addAll(remote);
        }
        List<LootDataChunkMessage> chunksSnapshot = List.copyOf(chunks);
        ALI_LOGGER.info("Started syncing loot info to {}", serverPlayer.getScoreboardName());
        accessor.aliopt$sendStartMessage(serverPlayer, new StartMessage(chunksSnapshot.size()));
        for (LootDataChunkMessage message : chunksSnapshot) {
            try {
                accessor.aliopt$sendLootDataChunkMessage(serverPlayer, message);
            } catch (Throwable e) {
                ALI_LOGGER.warn("Failed to send message with error: {}", e.getMessage(), e);
            }
        }
        accessor.aliopt$sendDoneMessage(serverPlayer, new DoneMessage());
        ALI_LOGGER.info("Finished syncing loot info to {}", serverPlayer.getScoreboardName());
    }

    private static PhaseOneSnapshot runServerThreadPhase(
            Map<Identifier, LootTable> fakeLootTables,
            ReloadableServerRegistries.Holder manager,
            AliServerRegistry serverRegistry,
            AliConfig config,
            ServerLevel serverLevel,
            RegistryAccess registryAccess,
            HolderLookup.Provider lootLookup,
            boolean isDedicated,
            long totalStart
    ) {
        Map<Identifier, LootTable> lootTables = collectLootTables(manager);
        HashMap<Identifier, LootTable> unprocessedLootTables = new HashMap<>(lootTables);

        List<ILootModifier<?>> lootModifiers = serverRegistry.getLootModifiers();
        List<IPageLootModifier> pageLootModifiers = serverRegistry.getPageLootModifiers();
        List<ILootModifier<?>> blockLootModifiers = new ArrayList<>();
        List<ILootModifier<?>> entityLootModifiers = new ArrayList<>();
        List<ILootModifier<?>> lootTableLootModifiers = new ArrayList<>();
        List<ILootModifier<?>> unboundedLootModifiers = new ArrayList<>();
        for (ILootModifier<?> modifier : lootModifiers) {
            ILootModifier.IType type = modifier.getType();
            if (type == ILootModifier.IType.BLOCK) {
                blockLootModifiers.add(modifier);
            } else if (type == ILootModifier.IType.ENTITY) {
                entityLootModifiers.add(modifier);
            } else if (type == ILootModifier.IType.LOOT_TABLE) {
                lootTableLootModifiers.add(modifier);
            } else if (type == ILootModifier.IType.UNBOUNDED) {
                unboundedLootModifiers.add(modifier);
            }
        }

        lootTables.forEach(serverRegistry::addLootTable);
        LootApi.Tables tables = LootApi.INSTANCE.tables(serverRegistry);
        Set<Identifier> referencedLootTables = tables.references(lootTables, fakeLootTables);

        boolean offloadLegacy = AlioptConfig.enableLegacyModifierOpt() && !lootModifiers.isEmpty();
        LegacyLootModifierIndex.EntityIndex entityIndex = offloadLegacy
                ? LegacyLootModifierIndex.EntityIndex.build(entityLootModifiers)
                : null;

        ArrayList<PendingPage> pages = new ArrayList<>(lootTables.size() + 4096);
        long collectionStart = System.currentTimeMillis();
        if (offloadLegacy) {
            // 将 BLOCK / LOOT_TABLE / UNBOUNDED 旧版修改器推迟到后台线程索引与匹配，仅在主线程按需处理 ENTITY 修改器
            collectBlockPages(config, unprocessedLootTables, Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), pages);
            collectEntityPages(serverRegistry, config, serverLevel, unprocessedLootTables, fakeLootTables, entityLootModifiers, entityIndex, Collections.emptyList(), Collections.emptyList(), !pageLootModifiers.isEmpty(), referencedLootTables, pages);
            collectGameplayPages(config, unprocessedLootTables, Collections.emptyList(), Collections.emptyList(), pages);
        } else {
            collectBlockPages(config, unprocessedLootTables, blockLootModifiers, lootTableLootModifiers, unboundedLootModifiers, pages);
            collectEntityPages(serverRegistry, config, serverLevel, unprocessedLootTables, fakeLootTables, entityLootModifiers, null, lootTableLootModifiers, unboundedLootModifiers, !pageLootModifiers.isEmpty(), referencedLootTables, pages);
            collectGameplayPages(config, unprocessedLootTables, lootTableLootModifiers, unboundedLootModifiers, pages);
        }
        ALI_LOGGER.info("Collecting {} pages took {}ms", pages.size(), System.currentTimeMillis() - collectionStart);

        if (!AlioptConfig.skipUnregisteredTraderScan()) {
            logUnregisteredTraders(serverRegistry, config, serverLevel);
        }
        HashMap<Identifier, IDataNode> tradeNodes = new HashMap<>(processTrades(serverRegistry, config));

        return new PhaseOneSnapshot(
                tables,
                pages,
                fakeLootTables,
                lootModifiers,
                blockLootModifiers,
                lootTableLootModifiers,
                unboundedLootModifiers,
                entityIndex,
                offloadLegacy,
                pageLootModifiers,
                tradeNodes,
                registryAccess,
                lootLookup,
                isDedicated,
                totalStart
        );
    }

    private static @Nullable Encoded runWorkerPhase(
            AliServerRegistry serverRegistry,
            AliConfig config,
            PhaseOneSnapshot snap,
            long gen
    ) {
        TooltipContext.setPalette(serverRegistry.getTooltipCache());
        ParseOptHelper.beginTagCache();
        GlmOptimizationEngine.FastPageProbe fastProbe = null;
        ByteBuf rawBuf = null;
        try {
            if (isCancelled(gen)) {
                return null;
            }

            SpawnInfo spawnInfo = null;
            if (!config.spawnInfo.isDisabled()) {
                long spawnInfoStart = System.currentTimeMillis();
                spawnInfo = new SpawnInfo(
                        "ali",
                        snap.registryAccess,
                        Services.getPlatform()::getStructureSettings,
                        config.spawnInfo,
                        config.showInGameNames
                );
                if (config.logMoreStatistics || AlioptConfig.enableDiagnosticTimingLog()) {
                    ALI_LOGGER.info("Collecting mob spawns took {}ms", System.currentTimeMillis() - spawnInfoStart);
                }
            }

            if (isCancelled(gen)) {
                return null;
            }

            Set<Object> attachedLootModifiers = Collections.newSetFromMap(new IdentityHashMap<>());
            List<IPageLootModifier> pageLootModifiers = snap.pageLootModifiers;
            List<IPageLootModifier> lazyLootModifiers;
            List<IPageLootModifier> eagerLootModifiers;
            if (config.showUnboundedGlobalLootModifiers) {
                lazyLootModifiers = List.of();
                eagerLootModifiers = pageLootModifiers;
            } else {
                ArrayList<IPageLootModifier> lazy = new ArrayList<>();
                ArrayList<IPageLootModifier> eager = new ArrayList<>();
                for (IPageLootModifier m : pageLootModifiers) {
                    if (m.isAutoDetected()) {
                        lazy.add(m);
                    } else {
                        eager.add(m);
                    }
                }
                lazyLootModifiers = lazy;
                eagerLootModifiers = eager;
            }

            Set<ContextKeySet> allParamSets = Collections.newSetFromMap(new IdentityHashMap<>());
            for (PendingPage p : snap.pages) {
                allParamSets.add(p.page.paramSet());
            }

            GlmOptimizationEngine.GlmIndex eagerIndex = null;
            GlmOptimizationEngine.GlmIndex lazyIndex = null;
            if (AlioptConfig.enableGlmIndexing() && !pageLootModifiers.isEmpty()) {
                long indexStart = System.currentTimeMillis();
                fastProbe = GlmOptimizationEngine.bindProbe(serverRegistry, snap.lootLookup, allParamSets);
                if (!eagerLootModifiers.isEmpty()) {
                    eagerIndex = GlmOptimizationEngine.buildIndex(serverRegistry, eagerLootModifiers, allParamSets, fastProbe, !config.showUnboundedGlobalLootModifiers);
                }
                if (!lazyLootModifiers.isEmpty()) {
                    lazyIndex = GlmOptimizationEngine.buildIndex(serverRegistry, lazyLootModifiers, allParamSets, fastProbe, true);
                }
                if (AlioptConfig.enableDiagnosticTimingLog()) {
                    Aliopt.LOGGER.info("[aliopt] GLM index build took {}ms", System.currentTimeMillis() - indexStart);
                }
            }

            if (isCancelled(gen)) {
                return null;
            }

            if (snap.offloadLegacy) {
                long legacyBuildStart = System.currentTimeMillis();
                LegacyLootModifierIndex.BlockIndex blockIndex = LegacyLootModifierIndex.BlockIndex.build(snap.blockLootModifiers);
                LegacyLootModifierIndex.TableIndex tableIndex = LegacyLootModifierIndex.TableIndex.build(snap.lootTableLootModifiers);
                long legacyBuildMs = System.currentTimeMillis() - legacyBuildStart;

                long legacyMatchStart = System.currentTimeMillis();
                resolveLegacyModifiers(snap.pages, blockIndex, tableIndex, snap.unboundedLootModifiers, gen);
                if (isCancelled(gen)) {
                    return null;
                }
                long legacyMatchMs = System.currentTimeMillis() - legacyMatchStart;
                if (AlioptConfig.enableDiagnosticTimingLog()) {
                    LegacyLootModifierIndex.logStats(
                            snap.entityIndex,
                            blockIndex,
                            tableIndex,
                            snap.unboundedLootModifiers.size(),
                            legacyBuildMs,
                            legacyMatchMs
                    );
                    verifyLegacyBlockAndTableMatches(snap.pages, snap.blockLootModifiers, snap.lootTableLootModifiers, snap.unboundedLootModifiers);
                }
            }

            long evaluationStart = System.currentTimeMillis();
            Set<IPageLootModifier> boundLootModifiers = evaluatePages(config, snap.pages, eagerLootModifiers, eagerIndex, gen);
            if (isCancelled(gen)) {
                return null;
            }
            ALI_LOGGER.info("Evaluating {} global loot modifiers against {} pages took {}ms",
                    eagerLootModifiers.size(), snap.pages.size(), System.currentTimeMillis() - evaluationStart);

            long buildStart = System.currentTimeMillis();
            Map<Identifier, IDataNode> lootNodes = buildPages(
                    serverRegistry, config, spawnInfo, snap.tables, snap.pages, snap.fakeLootTables,
                    pageLootModifiers, lazyLootModifiers, lazyIndex, boundLootModifiers, attachedLootModifiers, gen
            );
            if (isCancelled(gen)) {
                return null;
            }
            ALI_LOGGER.info("Building {} pages took {}ms", snap.pages.size(), System.currentTimeMillis() - buildStart);

            int totalLootModifiers = snap.lootModifiers.size() + pageLootModifiers.size();
            if (totalLootModifiers > attachedLootModifiers.size()) {
                ALI_LOGGER.info("{} of {} loot modifiers ended up on no page", totalLootModifiers - attachedLootModifiers.size(), totalLootModifiers);
            }

            lootNodes = removeEmptyLootTable(serverRegistry, lootNodes);
            if (config.showEntitiesWithoutLoot && spawnInfo != null) {
                addEntitiesWithoutLoot(config, spawnInfo, lootNodes);
            }

            if (isCancelled(gen)) {
                return null;
            }

            ALI_LOGGER.info("Processing {} loot tables, {} fake loot tables and {} trades took {}ms",
                    lootNodes.size(), snap.fakeLootTables.size(), snap.tradeNodes.size(), System.currentTimeMillis() - snap.totalStart);

            long encodeStart = System.currentTimeMillis();
            boolean diagEncode = AlioptConfig.enableDiagnosticTimingLog();
            rawBuf = Unpooled.buffer(2 * 1024 * 1024);
            RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(rawBuf, snap.registryAccess);
            long enc0 = diagEncode ? System.nanoTime() : 0L;
            serverRegistry.getTooltipCache().encode(serverRegistry, buf);
            long enc1 = diagEncode ? System.nanoTime() : 0L;
            int lootBufStart = rawBuf.writerIndex();
            writeLootData(serverRegistry, buf, lootNodes);
            long enc2 = diagEncode ? System.nanoTime() : 0L;
            int tradeBufStart = rawBuf.writerIndex();
            NetworkUtils.writeMapData("ali", serverRegistry, buf, snap.tradeNodes);
            long enc3 = diagEncode ? System.nanoTime() : 0L;
            long encodeElapsed = System.currentTimeMillis() - encodeStart;
            if (diagEncode) {
                Aliopt.LOGGER.info(
                        "[aliopt] Encode breakdown: tooltip={}ms ({} bytes), loot={}ms ({} bytes), trades={}ms ({} bytes)",
                        String.format("%.1f", (enc1 - enc0) / 1_000_000.0), lootBufStart,
                        String.format("%.1f", (enc2 - enc1) / 1_000_000.0), tradeBufStart - lootBufStart,
                        String.format("%.1f", (enc3 - enc2) / 1_000_000.0), rawBuf.writerIndex() - tradeBufStart
                );
            }

            if (isCancelled(gen)) {
                return null;
            }

            long compressStart = System.currentTimeMillis();
            Encoded output;
            if (!snap.isDedicated && AlioptConfig.enableFastLocalSync()) {
                byte[] packed = FastCompressionUtils.packLocalRawPayload(rawBuf);
                output = new Encoded(packed, List.of());
                if (AlioptConfig.enableDiagnosticTimingLog()) {
                    Aliopt.LOGGER.info("[aliopt] Encoded in {}ms, packed local raw payload ({} bytes) in {}ms (skipped GZIP for singleplayer)",
                            encodeElapsed, packed.length, System.currentTimeMillis() - compressStart);
                }
            } else {
                ArrayList<LootDataChunkMessage> builtChunks = new ArrayList<>();
                if (AlioptConfig.enableFastCompression()) {
                    FastCompressionUtils.compressAndStoreData("ali", rawBuf, (i, data) -> builtChunks.add(new LootDataChunkMessage(i, data)));
                } else {
                    NetworkUtils.compressAndStoreData("ali", rawBuf, (i, data) -> builtChunks.add(new LootDataChunkMessage(i, data)));
                }
                output = new Encoded(null, builtChunks);
                if (AlioptConfig.enableDiagnosticTimingLog()) {
                    Aliopt.LOGGER.info("[aliopt] Encoded in {}ms, compressed in {}ms", encodeElapsed, System.currentTimeMillis() - compressStart);
                }
            }

            serverRegistry.printRuntimeInfo(config.logMoreStatistics);
            return output;
        } finally {
            if (rawBuf != null && rawBuf.refCnt() > 0) {
                rawBuf.release();
            }
            if (fastProbe != null) {
                GlmOptimizationEngine.unbindProbe();
            }
            ParseOptHelper.clearServerCaches();
            try {
                serverRegistry.clearCaches();
            } finally {
                TooltipContext.clear();
                TooltipContext.clearPalette();
            }
        }
    }

    private static boolean isCancelled(long gen) {
        return gen != GENERATION.get();
    }

    @NotNull
    private static Map<Identifier, LootTable> collectLootTables(ReloadableServerRegistries.Holder manager) {
        HashMap<Identifier, LootTable> lootTables = new HashMap<>(4096);
        manager.lookup().lookup(Registries.LOOT_TABLE).ifPresent(lookup -> {
            if (lookup instanceof Registry<LootTable> registry) {
                for (Map.Entry<ResourceKey<LootTable>, LootTable> e : registry.entrySet()) {
                    lootTables.put(e.getKey().identifier(), e.getValue());
                }
            } else {
                lookup.listElements().forEach(ref -> lootTables.put(ref.key().identifier(), ref.value()));
            }
        });
        return lootTables;
    }

    private static void collectBlockPages(
            AliConfig config,
            Map<Identifier, LootTable> lootTables,
            List<ILootModifier<?>> blockLootModifiers,
            List<ILootModifier<?>> lootTableLootModifiers,
            List<ILootModifier<?>> unboundedLootModifiers,
            List<PendingPage> pages
    ) {
        LinkedHashMap<Identifier, List<Block>> blocksByLootTable = new LinkedHashMap<>(16384);
        for (Block block : BuiltInRegistries.BLOCK) {
            Identifier location = Utils.getLootTableKey(block);
            if (location == null) {
                continue;
            }
            blocksByLootTable.computeIfAbsent(location, k -> new ArrayList<>(1)).add(block);
        }
        List<BlockLootCategory> categories = config.blockCategories;
        boolean hasBlockMods = !blockLootModifiers.isEmpty();
        boolean hasTableMods = !lootTableLootModifiers.isEmpty();
        boolean hasUnbounded = !unboundedLootModifiers.isEmpty();

        for (Map.Entry<Identifier, List<Block>> entry : blocksByLootTable.entrySet()) {
            Identifier location = entry.getKey();
            List<Block> rawBlocks = entry.getValue();
            List<Block> blocks;
            if (rawBlocks.size() == 1) {
                Block only = rawBlocks.get(0);
                blocks = isBlockShown(categories, only) ? rawBlocks : Collections.emptyList();
            } else {
                ArrayList<Block> filtered = new ArrayList<>(rawBlocks.size());
                for (int i = 0; i < rawBlocks.size(); ++i) {
                    Block b = rawBlocks.get(i);
                    if (isBlockShown(categories, b)) {
                        filtered.add(b);
                    }
                }
                blocks = filtered;
            }
            LootTable lootTable = lootTables.remove(location);
            if (blocks.isEmpty()) {
                continue;
            }
            List<ILootModifier<?>> mods;
            if (!hasBlockMods && !hasTableMods && !hasUnbounded) {
                mods = Collections.emptyList();
            } else {
                ArrayList<ILootModifier<?>> matched = new ArrayList<>();
                if (hasBlockMods) {
                    for (ILootModifier<?> m : blockLootModifiers) {
                        for (int i = 0; i < blocks.size(); ++i) {
                            if (predicateModifier(m, blocks.get(i))) {
                                matched.add(m);
                                break;
                            }
                        }
                    }
                }
                if (hasTableMods) {
                    for (ILootModifier<?> m : lootTableLootModifiers) {
                        if (predicateModifier(m, location)) {
                            matched.add(m);
                        }
                    }
                }
                if (hasUnbounded) {
                    matched.addAll(unboundedLootModifiers);
                }
                mods = matched.isEmpty() ? Collections.emptyList() : matched;
            }
            LootPage page = new LootPage(location, LootContextParamSets.BLOCK, blocks, Collections.emptyList(), Collections::emptyList);
            pages.add(new PendingPage(PageKind.BLOCK, page, lootTable, mods));
        }
    }

    private static boolean isBlockShown(List<BlockLootCategory> categories, Block block) {
        for (int i = 0; i < categories.size(); ++i) {
            BlockLootCategory c = categories.get(i);
            if (c.validate(block)) {
                return !c.isHidden();
            }
        }
        return false;
    }

    private static boolean isEntityShown(List<EntityLootCategory> categories, EntityType<?> type) {
        for (int i = 0; i < categories.size(); ++i) {
            EntityLootCategory c = categories.get(i);
            if (c.validate(type)) {
                return !c.isHidden();
            }
        }
        return false;
    }

    private static boolean isGameplayShown(List<GameplayLootCategory> categories, Identifier location) {
        for (int i = 0; i < categories.size(); ++i) {
            GameplayLootCategory c = categories.get(i);
            if (c.validate(location)) {
                return !c.isHidden();
            }
        }
        return false;
    }

    private static boolean isTradeShown(List<TradeLootCategory> categories, Identifier location) {
        for (int i = 0; i < categories.size(); ++i) {
            TradeLootCategory c = categories.get(i);
            if (c.validate(location)) {
                return !c.isHidden();
            }
        }
        return false;
    }

    private static void collectEntityPages(
            AliServerRegistry serverRegistry,
            AliConfig config,
            ServerLevel level,
            Map<Identifier, LootTable> lootTables,
            Map<Identifier, LootTable> fakeLootTables,
            List<ILootModifier<?>> entityLootModifiers,
            @Nullable LegacyLootModifierIndex.EntityIndex entityIndex,
            List<ILootModifier<?>> lootTableLootModifiers,
            List<ILootModifier<?>> unboundedLootModifiers,
            boolean hasPageLootModifiers,
            Set<Identifier> referencedLootTables,
            List<PendingPage> pages
    ) {
        EntityLootTableResolver resolver = new EntityLootTableResolver(serverRegistry, level, serverRegistry.getEntityLootTables(), referencedLootTables);
        HashSet<Identifier> candidates = new HashSet<>(lootTables.keySet());
        HashSet<Identifier> disabledLootTables = new HashSet<>();
        HashSet<Identifier> disabledEntitiesSet = new HashSet<>(config.disabledEntities);
        candidates.addAll(fakeLootTables.keySet());
        if (!entityLootModifiers.isEmpty() || hasPageLootModifiers) {
            for (EntityType<?> entityType : BuiltInRegistries.ENTITY_TYPE) {
                if (DefaultAttributes.hasSupplier(entityType)) {
                    entityType.getDefaultLootTable().ifPresent(key -> candidates.add(key.identifier()));
                }
            }
        }

        List<EntityLootCategory> entityCategories = config.entityCategories;
        boolean hasEntityMods = !entityLootModifiers.isEmpty();
        boolean hasTableMods = !lootTableLootModifiers.isEmpty();
        boolean hasUnbounded = !unboundedLootModifiers.isEmpty();

        for (EntityLootTableResolver.EntityPage entityPage : resolver.resolveAll(candidates)) {
            Identifier location = entityPage.id();
            List<EntityType<?>> pageTypes = entityPage.types();
            boolean allDisabled = !pageTypes.isEmpty();
            for (int i = 0; i < pageTypes.size(); ++i) {
                if (!disabledEntitiesSet.contains(BuiltInRegistries.ENTITY_TYPE.getKey(pageTypes.get(i)))) {
                    allDisabled = false;
                    break;
                }
            }
            if (allDisabled) {
                disabledLootTables.add(location);
                continue;
            }
            ArrayList<EntityType<?>> entityTypes = new ArrayList<>(pageTypes.size());
            for (int i = 0; i < pageTypes.size(); ++i) {
                EntityType<?> t = pageTypes.get(i);
                if (isEntityShown(entityCategories, t)) {
                    entityTypes.add(t);
                }
            }
            LootTable lootTable = lootTables.remove(location);
            if (entityTypes.isEmpty()) {
                continue;
            }
            Supplier<List<Entity>> samples = Suppliers.memoize(() -> {
                ArrayList<Entity> list = new ArrayList<>();
                for (EntityType<?> t : entityTypes) {
                    list.addAll(sampleEntities(resolver, t, location));
                }
                return list;
            });
            LootPage page = new LootPage(location, LootContextParamSets.ENTITY, Collections.emptyList(), entityTypes, samples);
            List<ILootModifier<?>> mods;
            if (!hasEntityMods && !hasTableMods && !hasUnbounded) {
                mods = Collections.emptyList();
            } else if (entityIndex != null && !hasTableMods && !hasUnbounded) {
                // 后台分流模式：主线程仅通过索引按需采样匹配 ENTITY 修改器，绝大多数未命中实体的页面跳过 Entity 创建
                mods = entityIndex.matchPage(entityTypes, samples, FastLootServerPipeline::predicateModifier);
            } else {
                ArrayList<ILootModifier<?>> matched = new ArrayList<>();
                if (hasEntityMods) {
                    if (entityIndex != null) {
                        matched.addAll(entityIndex.matchPage(entityTypes, samples, FastLootServerPipeline::predicateModifier));
                    } else {
                        List<Entity> sampled = samples.get();
                        for (ILootModifier<?> m : entityLootModifiers) {
                            for (int i = 0; i < sampled.size(); ++i) {
                                if (predicateModifier(m, sampled.get(i))) {
                                    matched.add(m);
                                    break;
                                }
                            }
                        }
                    }
                }
                if (hasTableMods) {
                    for (ILootModifier<?> m : lootTableLootModifiers) {
                        if (predicateModifier(m, location)) {
                            matched.add(m);
                        }
                    }
                }
                if (hasUnbounded) {
                    matched.addAll(unboundedLootModifiers);
                }
                mods = matched.isEmpty() ? Collections.emptyList() : matched;
            }
            pages.add(new PendingPage(PageKind.ENTITY, page, lootTable, mods, entityPage.reason()));
        }
        lootTables.keySet().removeAll(disabledLootTables);
    }

    private static void collectGameplayPages(
            AliConfig config,
            Map<Identifier, LootTable> lootTables,
            List<ILootModifier<?>> lootTableLootModifiers,
            List<ILootModifier<?>> unboundedLootModifiers,
            List<PendingPage> pages
    ) {
        List<GameplayLootCategory> categories = config.gameplayCategories;
        boolean hasTableMods = !lootTableLootModifiers.isEmpty();
        boolean hasUnbounded = !unboundedLootModifiers.isEmpty();

        for (Map.Entry<Identifier, LootTable> entry : lootTables.entrySet()) {
            Identifier location = entry.getKey();
            if (!isGameplayShown(categories, location)) {
                continue;
            }
            LootTable lootTable = entry.getValue();
            List<ILootModifier<?>> mods;
            if (!hasTableMods && !hasUnbounded) {
                mods = Collections.emptyList();
            } else {
                ArrayList<ILootModifier<?>> matched = new ArrayList<>();
                if (hasTableMods) {
                    for (ILootModifier<?> m : lootTableLootModifiers) {
                        if (predicateModifier(m, location)) {
                            matched.add(m);
                        }
                    }
                }
                if (hasUnbounded) {
                    matched.addAll(unboundedLootModifiers);
                }
                mods = matched.isEmpty() ? Collections.emptyList() : matched;
            }
            LootPage page = new LootPage(location, lootTable.getParamSet(), Collections.emptyList(), Collections.emptyList(), Collections::emptyList);
            pages.add(new PendingPage(PageKind.GAMEPLAY, page, lootTable, mods));
        }
        lootTables.clear();
    }

    @NotNull
    private static Set<IPageLootModifier> evaluatePages(
            AliConfig config,
            List<PendingPage> pages,
            List<IPageLootModifier> eagerLootModifiers,
            @Nullable GlmOptimizationEngine.GlmIndex eagerIndex,
            long gen
    ) {
        Set<IPageLootModifier> boundLootModifiers = Collections.newSetFromMap(new IdentityHashMap<>());
        if (eagerLootModifiers.isEmpty()) {
            return boundLootModifiers;
        }
        boolean showUnbounded = config.showUnboundedGlobalLootModifiers;
        for (int pIdx = 0; pIdx < pages.size(); ++pIdx) {
            if ((pIdx & 1023) == 0 && isCancelled(gen)) {
                return boundLootModifiers;
            }
            PendingPage pending = pages.get(pIdx);
            if (eagerIndex != null) {
                List<GlmOptimizationEngine.IndexedModifier> candidates = eagerIndex.queryCandidates(pending.page);
                for (int i = 0; i < candidates.size(); ++i) {
                    IPageLootModifier modifier = candidates.get(i).modifier();
                    PageMatch match = testModifier(modifier, pending.page);
                    if (match.match() == Match.YES) {
                        pending.boundLootModifiers.add(new MatchedModifier(modifier, match));
                        boundLootModifiers.add(modifier);
                    } else if (match.match() == Match.UNKNOWN && showUnbounded) {
                        pending.unknownLootModifiers.add(new MatchedModifier(modifier, match));
                    }
                }
            } else {
                for (int i = 0; i < eagerLootModifiers.size(); ++i) {
                    IPageLootModifier modifier = eagerLootModifiers.get(i);
                    PageMatch match = testModifier(modifier, pending.page);
                    if (match.match() == Match.YES) {
                        pending.boundLootModifiers.add(new MatchedModifier(modifier, match));
                        boundLootModifiers.add(modifier);
                    } else if (match.match() == Match.UNKNOWN && showUnbounded) {
                        pending.unknownLootModifiers.add(new MatchedModifier(modifier, match));
                    }
                }
            }
        }
        return boundLootModifiers;
    }

    @NotNull
    private static Map<Identifier, IDataNode> buildPages(
            AliServerRegistry serverRegistry,
            AliConfig config,
            @Nullable SpawnInfo spawnInfo,
            LootApi.Tables tables,
            List<PendingPage> pages,
            Map<Identifier, LootTable> fakeLootTables,
            List<IPageLootModifier> pageLootModifiers,
            List<IPageLootModifier> lazyLootModifiers,
            @Nullable GlmOptimizationEngine.GlmIndex lazyIndex,
            Set<IPageLootModifier> boundLootModifiers,
            Set<Object> attachedLootModifiers,
            long gen
    ) {
        HashMap<Identifier, IDataNode> lootNodes = new HashMap<>(16384);
        IdentityHashMap<IPageLootModifier, Integer> modifierOrder = new IdentityHashMap<>(pageLootModifiers.size() * 2);
        for (int i = 0; i < pageLootModifiers.size(); ++i) {
            modifierOrder.put(pageLootModifiers.get(i), i);
        }
        Set<Identifier> defaultFunctions = new HashSet<>(config.defaultBlockLootFunctions);
        Set<Identifier> defaultConditions = new HashSet<>(config.defaultBlockLootConditions);
        boolean hideDefaultBlockLoot = config.hideDefaultBlockLoot;
        boolean hasLazy = !lazyLootModifiers.isEmpty();

        int defaultDropLootTables = 0;
        int itemlessPages = 0;
        boolean diag = AlioptConfig.enableDiagnosticTimingLog();
        long defaultDropNs = 0L;
        long lazyNs = 0L;
        long parseNodeNs = 0L;
        long filterInitialNs = 0L;
        long[] lazyBreakdown = diag ? new long[6] : null;
        long[] plainNodeNsBox = diag ? new long[1] : null;
        ArrayList<PendingPage> survivingPages = diag ? new ArrayList<>(20000) : null;

        for (int pIdx = 0; pIdx < pages.size(); ++pIdx) {
            if ((pIdx & 511) == 0 && isCancelled(gen)) {
                return lootNodes;
            }
            PendingPage pending = pages.get(pIdx);
            LootPage page = pending.page;
            Identifier location = page.tableId();
            TooltipContext.set(location);
            try {
                boolean preferPlainNode = pending.lootTable != null
                        && (pending.kind != PageKind.BLOCK || !hideDefaultBlockLoot);
                PageTable table = new PageTable(tables, serverRegistry, pending.lootTable, location, fakeLootTables, plainNodeNsBox, preferPlainNode);
                long t0 = diag ? System.nanoTime() : 0L;
                List<Candidate> lootModifiers = filterByItems(getCandidates(pending, boundLootModifiers), table, attachedLootModifiers);
                if (diag) {
                    filterInitialNs += System.nanoTime() - t0;
                }

                if (pending.lootTable == null
                        && (!lootModifiers.isEmpty() || hasLazy)
                        && !fakeLootTables.containsKey(location)
                        && noneAddsItems(lootModifiers)) {
                    ++itemlessPages;
                    continue;
                }

                long t1 = diag ? System.nanoTime() : 0L;
                boolean isDefaultBlock = pending.kind == PageKind.BLOCK
                        && hideDefaultBlockLoot
                        && allAutoDetected(lootModifiers)
                        && !fakeLootTables.containsKey(location)
                        && anyDefaultBlockDrop(serverRegistry, defaultFunctions, defaultConditions, page.blocks(), pending.lootTable);
                if (diag) {
                    defaultDropNs += System.nanoTime() - t1;
                }
                if (isDefaultBlock) {
                    ++defaultDropLootTables;
                    continue;
                }

                if (survivingPages != null) {
                    survivingPages.add(pending);
                }

                if (hasLazy) {
                    long t2 = diag ? System.nanoTime() : 0L;
                    lootModifiers = addLazyCandidates(pending, lazyLootModifiers, lazyIndex, modifierOrder, lootModifiers, table, attachedLootModifiers, lazyBreakdown);
                    if (diag) {
                        lazyNs += System.nanoTime() - t2;
                    }
                }

                long t3 = diag ? System.nanoTime() : 0L;
                IDataNode node = parseNode(serverRegistry, lootModifiers, table);
                if (diag) {
                    parseNodeNs += System.nanoTime() - t3;
                }
                if (node != null) {
                    lootNodes.put(location, pending.kind == PageKind.ENTITY
                            ? asEntityNode(node, location, page.entityTypes(), spawnInfo, pending.reason)
                            : node);
                    continue;
                }
                if (pending.kind == PageKind.BLOCK && noneEmptyBlockTable(page.blocks())) {
                    ALI_LOGGER.debug("Missing block loot table for {}", location);
                } else if (pending.kind == PageKind.ENTITY) {
                    ALI_LOGGER.debug("Missing entity loot table for {}", location);
                }
            } catch (Throwable e) {
                ALI_LOGGER.warn("Failed to parse {} loot table {} with error {}", pending.kind.name().toLowerCase(Locale.ROOT), location, e.getMessage(), e);
            } finally {
                TooltipContext.clear();
            }
        }

        if (diag) {
            Aliopt.LOGGER.info(
                    "[aliopt] buildPages breakdown: initialFilter={}ms, defaultBlockCheck={}ms, addLazy={}ms (test={}ms, ops={}ms, filter={}ms, tested={}, matched={}), plainNodeParse={}ms, parseNode={}ms, surviving={}",
                    String.format("%.1f", filterInitialNs / 1_000_000.0),
                    String.format("%.1f", defaultDropNs / 1_000_000.0),
                    String.format("%.1f", lazyNs / 1_000_000.0),
                    String.format("%.1f", lazyBreakdown[2] / 1_000_000.0),
                    String.format("%.1f", lazyBreakdown[3] / 1_000_000.0),
                    String.format("%.1f", lazyBreakdown[4] / 1_000_000.0),
                    lazyBreakdown[0],
                    lazyBreakdown[1],
                    String.format("%.1f", plainNodeNsBox[0] / 1_000_000.0),
                    String.format("%.1f", parseNodeNs / 1_000_000.0),
                    survivingPages.size()
            );
            verifyUnattachedModifiers(pageLootModifiers, attachedLootModifiers, pages, survivingPages, lazyIndex);
        }

        if (defaultDropLootTables > 0) {
            ALI_LOGGER.info("Skipped {} block loot tables dropping only the block itself", defaultDropLootTables);
        }
        if (itemlessPages > 0) {
            ALI_LOGGER.info("Skipped {} pages without a loot table that no loot modifier adds items to", itemlessPages);
        }
        return lootNodes;
    }

    /**
     * 仅诊断模式启用：对所有未挂载到任何页面的修改器执行线性复核，定位与原版 ALI 之间的任何微小差异。
     */
    private static void verifyUnattachedModifiers(
            List<IPageLootModifier> allPageModifiers,
            Set<Object> attachedLootModifiers,
            List<PendingPage> allPages,
            List<PendingPage> survivingPages,
            @Nullable GlmOptimizationEngine.GlmIndex lazyIndex
    ) {
        long start = System.currentTimeMillis();
        ArrayList<IPageLootModifier> unattached = new ArrayList<>();
        for (IPageLootModifier m : allPageModifiers) {
            if (!attachedLootModifiers.contains(m)) {
                unattached.add(m);
            }
        }
        int diffWithProbe = 0;
        for (IPageLootModifier m : unattached) {
            List<PendingPage> targetPages = m.isAutoDetected() ? survivingPages : allPages;
            for (int i = 0; i < targetPages.size(); ++i) {
                PendingPage p = targetPages.get(i);
                PageMatch match = testModifier(m, p.page);
                if (match.match() == Match.YES) {
                    ++diffWithProbe;
                    boolean inIndex = false;
                    if (lazyIndex != null && m.isAutoDetected()) {
                        for (GlmOptimizationEngine.IndexedModifier im : lazyIndex.queryCandidates(p.page)) {
                            if (im.modifier() == m) {
                                inIndex = true;
                                break;
                            }
                        }
                    }
                    Aliopt.LOGGER.warn(
                            "[aliopt] DIFF(withFastProbe): unattached modifier {} matched page {} (kind={}, ps={}, blocks={}, entities={}, inIndex={})",
                            GlmOptimizationEngine.describeModifier(m), p.page.tableId(), p.kind, p.page.paramSet(),
                            p.page.blocks().size(), p.page.entityTypes().size(), inIndex
                    );
                    break;
                }
            }
        }
        // 解绑快速探测器，用原版 LootContextProbe 再测一次未命中项，排查 FastPageProbe 差异
        GlmOptimizationEngine.unbindProbe();
        int diffRawProbe = 0;
        for (IPageLootModifier m : unattached) {
            List<PendingPage> targetPages = m.isAutoDetected() ? survivingPages : allPages;
            for (int i = 0; i < targetPages.size(); ++i) {
                PendingPage p = targetPages.get(i);
                PageMatch match = testModifier(m, p.page);
                if (match.match() == Match.YES) {
                    ++diffRawProbe;
                    Aliopt.LOGGER.warn(
                            "[aliopt] DIFF(rawVanillaProbe): unattached modifier {} matched page {} (kind={}, ps={}, blocks={}, entities={})",
                            GlmOptimizationEngine.describeModifier(m), p.page.tableId(), p.kind, p.page.paramSet(),
                            p.page.blocks().size(), p.page.entityTypes().size()
                    );
                    break;
                }
            }
        }
        Aliopt.LOGGER.info(
                "[aliopt] Unattached modifier verifier checked {} modifiers in {}ms: diffWithProbe={}, diffRawProbe={}",
                unattached.size(), System.currentTimeMillis() - start, diffWithProbe, diffRawProbe
        );
    }

    @NotNull
    private static List<Candidate> addLazyCandidates(
            PendingPage pending,
            List<IPageLootModifier> lazyLootModifiers,
            @Nullable GlmOptimizationEngine.GlmIndex lazyIndex,
            Map<IPageLootModifier, Integer> modifierOrder,
            List<Candidate> candidates,
            PageTable table,
            Set<Object> attachedLootModifiers,
            long @Nullable [] statsOut
    ) {
        ArrayList<Candidate> lazyCandidates = null;
        if (lazyIndex != null) {
            long tTest = statsOut != null ? System.nanoTime() : 0L;
            List<GlmOptimizationEngine.IndexedModifier> indexed = lazyIndex.queryCandidates(pending.page);
            if (statsOut != null) {
                statsOut[0] += indexed.size();
            }
            for (int i = 0; i < indexed.size(); ++i) {
                IPageLootModifier modifier = indexed.get(i).modifier();
                long tSingle = statsOut != null ? System.nanoTime() : 0L;
                PageMatch match = testModifier(modifier, pending.page);
                if (statsOut != null) {
                    statsOut[2] += System.nanoTime() - tSingle;
                }
                if (match.match() != Match.YES) {
                    continue;
                }
                if (statsOut != null) {
                    statsOut[1]++;
                }
                if (lazyCandidates == null) {
                    lazyCandidates = new ArrayList<>(4);
                }
                long tOps = statsOut != null ? System.nanoTime() : 0L;
                addCandidate(lazyCandidates, modifier, () -> LootApi.INSTANCE.operations(modifier, pending.page, match), false);
                if (statsOut != null) {
                    statsOut[3] += System.nanoTime() - tOps;
                }
            }
            if (statsOut != null && tTest == 0L) {
                statsOut[5] = 0L;
            }
        } else {
            if (statsOut != null) {
                statsOut[0] += lazyLootModifiers.size();
            }
            for (int i = 0; i < lazyLootModifiers.size(); ++i) {
                IPageLootModifier modifier = lazyLootModifiers.get(i);
                long tSingle = statsOut != null ? System.nanoTime() : 0L;
                PageMatch match = testModifier(modifier, pending.page);
                if (statsOut != null) {
                    statsOut[2] += System.nanoTime() - tSingle;
                }
                if (match.match() != Match.YES) {
                    continue;
                }
                if (statsOut != null) {
                    statsOut[1]++;
                }
                if (lazyCandidates == null) {
                    lazyCandidates = new ArrayList<>(4);
                }
                long tOps = statsOut != null ? System.nanoTime() : 0L;
                addCandidate(lazyCandidates, modifier, () -> LootApi.INSTANCE.operations(modifier, pending.page, match), false);
                if (statsOut != null) {
                    statsOut[3] += System.nanoTime() - tOps;
                }
            }
        }

        if (lazyCandidates == null || lazyCandidates.isEmpty()) {
            return candidates;
        }
        long tFilt = statsOut != null ? System.nanoTime() : 0L;
        List<Candidate> filteredLazy = filterByItems(lazyCandidates, table, attachedLootModifiers);
        if (statsOut != null) {
            statsOut[4] += System.nanoTime() - tFilt;
        }
        if (filteredLazy.isEmpty()) {
            return candidates;
        }
        if (candidates.isEmpty()) {
            if (filteredLazy.size() > 1) {
                ArrayList<Candidate> sorted = new ArrayList<>(filteredLazy);
                sortCandidates(sorted, modifierOrder);
                return sorted;
            }
            return filteredLazy;
        }
        ArrayList<Candidate> merged = new ArrayList<>(candidates.size() + filteredLazy.size());
        merged.addAll(candidates);
        merged.addAll(filteredLazy);
        sortCandidates(merged, modifierOrder);
        return merged;
    }

    private static void sortCandidates(List<Candidate> merged, Map<IPageLootModifier, Integer> modifierOrder) {
        merged.sort(Comparator.comparingInt(c -> {
            if (c.source instanceof IPageLootModifier m) {
                Integer idx = modifierOrder.get(m);
                return idx != null ? 1 + idx : 1;
            }
            return 0;
        }));
    }

    private static boolean anyDefaultBlockDrop(
            AliServerRegistry serverRegistry,
            Set<Identifier> defaultFunctions,
            Set<Identifier> defaultConditions,
            List<Block> blocks,
            @Nullable LootTable lootTable
    ) {
        if (lootTable == null) {
            return false;
        }
        for (int i = 0; i < blocks.size(); ++i) {
            if (isDefaultBlockDrop(serverRegistry, defaultFunctions, defaultConditions, blocks.get(i), lootTable)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDefaultBlockDrop(
            AliServerRegistry serverRegistry,
            Set<Identifier> defaultFunctions,
            Set<Identifier> defaultConditions,
            Block block,
            LootTable lootTable
    ) {
        LootTableAccessor tableAcc = (LootTableAccessor) (Object) lootTable;
        if (!isIgnoredFunctions(defaultFunctions, tableAcc.aliopt$getFunctions())) {
            return false;
        }
        List<LootPool> allPools = tableAcc.aliopt$getPools();
        LootPool singlePool = null;
        for (int i = 0; i < allPools.size(); ++i) {
            LootPool p = allPools.get(i);
            if (!((LootPoolAccessor) (Object) p).aliopt$getEntries().isEmpty()) {
                if (singlePool != null) {
                    return false;
                }
                singlePool = p;
            }
        }
        if (singlePool == null) {
            return false;
        }
        LootPoolAccessor poolAcc = (LootPoolAccessor) (Object) singlePool;
        List<LootPoolEntryContainer> entries = poolAcc.aliopt$getEntries();
        if (entries.size() != 1
                || !isIgnoredFunctions(defaultFunctions, poolAcc.aliopt$getFunctions())
                || !isIgnoredConditions(defaultConditions, poolAcc.aliopt$getConditions())) {
            return false;
        }

        // 先走 ConstantValue 零分配快速通道，绝大多数原版/模组方块掉落池均为 rolls=1, bonusRolls=0
        NumberProvider rolls = singlePool.getRolls();
        if (rolls instanceof ConstantValue cv) {
            if (cv.value() != 1.0f) {
                return false;
            }
        } else if (!isConstant(serverRegistry.convertIntNumber(serverRegistry, rolls, new ArrayList<>()), 1.0f)) {
            return false;
        }

        NumberProvider bonusRolls = singlePool.getBonusRolls();
        if (bonusRolls instanceof ConstantValue cv) {
            if (cv.value() != 0.0f) {
                return false;
            }
        } else if (!isConstant(serverRegistry.convertNumber(serverRegistry, bonusRolls, new ArrayList<>()), 0.0f)) {
            return false;
        }

        LootPoolEntryContainer entry = entries.get(0);
        if (!(entry instanceof LootItem lootItem)) {
            return false;
        }
        if (((LootItemAccessor) (Object) lootItem).aliopt$getItem().value() != block.asItem()) {
            return false;
        }
        if (!isIgnoredFunctions(defaultFunctions, ((LootPoolSingletonAccessor) (Object) lootItem).aliopt$getFunctions())) {
            return false;
        }
        return isIgnoredConditions(defaultConditions, ((LootPoolEntryAccessor) (Object) lootItem).aliopt$getConditions());
    }

    private static boolean isIgnoredFunctions(Set<Identifier> allowed, List<LootItemFunction> functions) {
        for (int i = 0; i < functions.size(); ++i) {
            if (!allowed.contains(BuiltInRegistries.LOOT_FUNCTION_TYPE.getKey(functions.get(i).codec()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isIgnoredConditions(Set<Identifier> allowed, List<LootItemCondition> conditions) {
        for (int i = 0; i < conditions.size(); ++i) {
            if (!allowed.contains(BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(conditions.get(i).codec()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isConstant(NumberExpr expr, float value) {
        return expr instanceof NumberExpr.Const c && c.value() == (double) value;
    }

    private static boolean noneEmptyBlockTable(List<Block> blocks) {
        for (int i = 0; i < blocks.size(); ++i) {
            if (blocks.get(i).getLootTable().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static boolean allAutoDetected(List<Candidate> candidates) {
        for (int i = 0; i < candidates.size(); ++i) {
            if (!(candidates.get(i).source instanceof IPageLootModifier m && m.isAutoDetected())) {
                return false;
            }
        }
        return true;
    }

    private static boolean noneAddsItems(List<Candidate> candidates) {
        for (int i = 0; i < candidates.size(); ++i) {
            List<?> ops = candidates.get(i).operations;
            for (int j = 0; j < ops.size(); ++j) {
                if (LootApi.INSTANCE.addsItems(ops.get(j))) {
                    return false;
                }
            }
        }
        return true;
    }

    static boolean hasAnyItems(IDataNode node) {
        if (node instanceof ListNode listNode) {
            for (IDataNode child : listNode.nodes()) {
                if (hasAnyItems(child)) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof IItemNode itemNode) {
            List<ItemStack> items = itemNode.getItems();
            for (int i = 0; i < items.size(); ++i) {
                if (!items.get(i).isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    @Nullable
    private static IDataNode parseNode(AliServerRegistry serverRegistry, List<Candidate> lootModifiers, PageTable table) {
        List<?> operations;
        if (lootModifiers.isEmpty()) {
            operations = Collections.emptyList();
        } else {
            ArrayList<Object> flat = new ArrayList<>();
            for (int i = 0; i < lootModifiers.size(); ++i) {
                flat.addAll(lootModifiers.get(i).operations);
            }
            operations = flat;
        }
        IDataNode node;
        if (table.lootTable != null) {
            if (operations.isEmpty()) {
                node = table.getPlainNode();
            } else {
                node = table.tables.parse(table.lootTable, operations, table.plainNode);
            }
        } else if (!lootModifiers.isEmpty()) {
            node = table.tables.parse(null, operations, null);
        } else {
            LootTable fakeLootTable = table.fakeLootTables.get(table.location);
            return fakeLootTable != null ? table.tables.parse(fakeLootTable, List.of(), null) : null;
        }
        if (node instanceof LootTableNode lootTableNode) {
            for (IDataNode fakePool : table.getFakePools()) {
                lootTableNode.addChildren(fakePool);
            }
        }
        return node;
    }

    @NotNull
    private static Map<Identifier, IDataNode> removeEmptyLootTable(AliServerRegistry serverRegistry, Map<Identifier, IDataNode> lootNodes) {
        HashMap<Identifier, IDataNode> result = new HashMap<>(lootNodes.size());
        int emptyLootTables = 0;
        int injectedLootTables = 0;
        for (Map.Entry<Identifier, IDataNode> entry : lootNodes.entrySet()) {
            IDataNode node = entry.getValue();
            NodeUtils.replaceEmptyItems(node);
            if (node instanceof ListNode listNode) {
                listNode.optimizeList();
            }
            if (hasAnyItems(node)) {
                if (!serverRegistry.isSubTable(entry.getKey())) {
                    result.put(entry.getKey(), node);
                } else {
                    ++injectedLootTables;
                }
            } else {
                ++emptyLootTables;
            }
        }
        ALI_LOGGER.info("Skipped {} empty or hidden loot tables and {} injected loot tables", emptyLootTables, injectedLootTables);
        return result;
    }

    private static void addEntitiesWithoutLoot(AliConfig config, SpawnInfo spawnInfo, Map<Identifier, IDataNode> lootNodes) {
        Set<EntityType<?>> shownEntities = Collections.newSetFromMap(new IdentityHashMap<>());
        for (IDataNode n : lootNodes.values()) {
            if (n instanceof EntityLootTableNode en) {
                shownEntities.add(en.getEntityType());
            }
        }
        Set<Identifier> disabledEntitiesSet = new HashSet<>(config.disabledEntities);
        int addedEntities = 0;
        for (EntityType<?> entityType : spawnInfo.getEntityTypes()) {
            try {
                Identifier location = entityType.getDefaultLootTable().map(ResourceKey::identifier).orElse(null);
                if (location == null
                        || shownEntities.contains(entityType)
                        || lootNodes.containsKey(location)
                        || disabledEntitiesSet.contains(BuiltInRegistries.ENTITY_TYPE.getKey(entityType))
                        || !isEntityShown(config.entityCategories, entityType)) {
                    continue;
                }
                LootTableNode emptyTable = new LootTableNode(Collections.emptyList(), TooltipNode.empty());
                lootNodes.put(location, new EntityLootTableNode(emptyTable, entityType, spawnInfo.getEntityTooltip(entityType)));
                ++addedEntities;
            } catch (Throwable e) {
                ALI_LOGGER.warn("Failed to add spawning entity {} without loot", BuiltInRegistries.ENTITY_TYPE.getKey(entityType), e);
            }
        }
        ALI_LOGGER.info("Added {} spawning entities without loot", addedEntities);
    }

    private static void logUnregisteredTraders(AliServerRegistry serverRegistry, AliConfig config, ServerLevel level) {
        long startTime = System.currentTimeMillis();
        Set<EntityType<?>> registered = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AliServerRegistry.Trades t : serverRegistry.getTrades().values()) {
            registered.add(t.entityType());
        }
        TraderDetector detector = new TraderDetector(serverRegistry, level);
        detector.findTraders(type -> !registered.contains(type)).forEach((type, entityClass) ->
                ALI_LOGGER.warn("Unregistered trading entity {} ({})", BuiltInRegistries.ENTITY_TYPE.getKey(type), entityClass.getName()));
        if (config.logMoreStatistics || AlioptConfig.enableDiagnosticTimingLog()) {
            ALI_LOGGER.info("Detecting unregistered trading entities took {}ms, {} entity types had to be created",
                    System.currentTimeMillis() - startTime, detector.getCreatedTypes());
        }
    }

    @NotNull
    private static Map<Identifier, IDataNode> processTrades(AliServerRegistry serverRegistry, AliConfig config) {
        HashMap<Identifier, IDataNode> nodes = new HashMap<>();
        List<TradeLootCategory> categories = config.tradeCategories;
        for (Map.Entry<Identifier, AliServerRegistry.Trades> entry : serverRegistry.getTrades().entrySet()) {
            Identifier location = entry.getKey();
            TooltipContext.set(location);
            try {
                if (isTradeShown(categories, location)) {
                    TradeNode tradeNode = serverRegistry.parseTrade(location, entry.getValue());
                    if (!tradeNode.nodes().isEmpty()) {
                        nodes.put(location, tradeNode);
                    } else {
                        ALI_LOGGER.warn("No trades defined for {}", location);
                    }
                }
            } catch (Throwable e) {
                ALI_LOGGER.warn("Failed to parse trade for {} with error {}", location, e.getMessage(), e);
            } finally {
                TooltipContext.clear();
            }
        }
        return nodes;
    }

    private static void writeLootData(AliServerRegistry serverRegistry, RegistryFriendlyByteBuf buf, Map<Identifier, IDataNode> lootNodes) {
        int countIndex = buf.writerIndex();
        int successfulNodes = 0;
        buf.writeInt(lootNodes.size());
        for (Map.Entry<Identifier, IDataNode> entry : lootNodes.entrySet()) {
            int startOfEntry = buf.writerIndex();
            if (AlioptConfig.enableEncodeDecodeOpt()) {
                WireCodecOptHelper.writeIdentifier(buf, entry.getKey());
                WireCodecOptHelper.writeIdentifier(buf, entry.getValue().getId());
            } else {
                buf.writeIdentifier(entry.getKey());
                buf.writeIdentifier(entry.getValue().getId());
            }
            if (NetworkUtils.writeNodeData("ali", serverRegistry, buf, entry.getKey(), entry.getValue())) {
                ++successfulNodes;
            } else {
                buf.writerIndex(startOfEntry);
            }
        }
        if (successfulNodes != lootNodes.size()) {
            ALI_LOGGER.warn("Only {} of {} node(s) were encoded successfully", successfulNodes, lootNodes.size());
            int endIndex = buf.writerIndex();
            buf.writerIndex(countIndex);
            buf.writeInt(successfulNodes);
            buf.writerIndex(endIndex);
        }
        lootNodes.clear();
    }

    @NotNull
    private static List<Entity> sampleEntities(EntityLootTableResolver resolver, EntityType<?> type, Identifier lootTable) {
        List<Entity> entities = resolver.getEntities(type);
        ArrayList<Entity> variants = null;
        for (int i = 0; i < entities.size(); ++i) {
            Entity e = entities.get(i);
            if (e instanceof Mob mob) {
                var mobTable = mob.getLootTable();
                if (mobTable.isPresent() && lootTable.equals(mobTable.get().identifier())) {
                    if (variants == null) {
                        variants = new ArrayList<>();
                    }
                    variants.add(e);
                }
            }
        }
        return variants == null ? entities : variants;
    }

    @NotNull
    private static IDataNode asEntityNode(IDataNode node, Identifier location, List<EntityType<?>> entityTypes, @Nullable SpawnInfo spawnInfo, @Nullable EntityLootTableResolver.PageReason reason) {
        if (node instanceof LootTableNode lootTableNode) {
            TooltipNode spawnTooltip = spawnInfo != null ? spawnInfo.getEntityTooltip(entityTypes.getFirst()) : TooltipNode.empty();
            return new EntityLootTableNode(lootTableNode, entityTypes.getFirst(), infoTooltip(location, reason, spawnTooltip));
        }
        return node;
    }

    @NotNull
    private static TooltipNode infoTooltip(Identifier location, @Nullable EntityLootTableResolver.PageReason reason, TooltipNode spawnTooltip) {
        if (reason == null) {
            return spawnTooltip;
        }
        return TooltipBuilder.branch(b -> {
            b.add(TooltipBuilder.keyOnly(switch (reason) {
                case VARIANT -> Lang.Description.VARIANT_LOOT;
                case CONFIGURATION -> Lang.Description.CONFIGURED_LOOT;
                case PLUGIN -> Lang.Description.PLUGIN_LOOT;
            }));
            b.add(TooltipBuilder.value(location).key(Lang.Value.LOOT_TABLE));
            b.add(spawnTooltip);
        }).build();
    }

    @NotNull
    private static PageMatch testModifier(IPageLootModifier modifier, LootPage page) {
        try {
            return modifier.test(page);
        } catch (Throwable e) {
            ALI_LOGGER.warn("Failed to evaluate loot modifier for {}: {}", page.tableId(), e.getMessage(), e);
            return PageMatch.NO;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> boolean predicateModifier(ILootModifier<?> modifier, T value) {
        try {
            return ((ILootModifier<T>) modifier).predicate(value);
        } catch (Throwable e) {
            ALI_LOGGER.warn("Failed to evaluate loot modifier predicate for {}: {}", value, e.getMessage(), e);
            return false;
        }
    }

    @NotNull
    private static List<Candidate> getCandidates(PendingPage pending, Set<IPageLootModifier> boundLootModifiers) {
        if (pending.lootModifiers.isEmpty() && pending.boundLootModifiers.isEmpty() && pending.unknownLootModifiers.isEmpty()) {
            return Collections.emptyList();
        }
        ArrayList<Candidate> candidates = new ArrayList<>(
                pending.lootModifiers.size() + pending.boundLootModifiers.size() + pending.unknownLootModifiers.size()
        );
        for (int i = 0; i < pending.lootModifiers.size(); ++i) {
            ILootModifier<?> m = pending.lootModifiers.get(i);
            addCandidate(candidates, m, () -> LootApi.INSTANCE.operations(m), m.getType() == ILootModifier.IType.UNBOUNDED);
        }
        for (int i = 0; i < pending.boundLootModifiers.size(); ++i) {
            MatchedModifier mm = pending.boundLootModifiers.get(i);
            addCandidate(candidates, mm.modifier, () -> LootApi.INSTANCE.operations(mm.modifier, pending.page, mm.match), false);
        }
        for (int i = 0; i < pending.unknownLootModifiers.size(); ++i) {
            MatchedModifier mm = pending.unknownLootModifiers.get(i);
            if (!boundLootModifiers.contains(mm.modifier)) {
                addCandidate(candidates, mm.modifier, () -> LootApi.INSTANCE.operations(mm.modifier, pending.page, mm.match), true);
            }
        }
        return candidates;
    }

    private static void addCandidate(List<Candidate> candidates, Object source, Supplier<List<?>> operations, boolean unbounded) {
        try {
            candidates.add(new Candidate(source, operations.get(), unbounded));
        } catch (Throwable e) {
            ALI_LOGGER.warn("Failed to get loot modifier operations: {}", e.getMessage(), e);
        }
    }

    @NotNull
    private static List<Candidate> filterByItems(List<Candidate> candidates, PageTable table, Set<Object> attachedLootModifiers) {
        if (candidates.isEmpty()) {
            return candidates;
        }
        boolean allDecided = true;
        boolean anyRejected = false;
        for (int i = 0; i < candidates.size(); ++i) {
            Candidate c = candidates.get(i);
            if (isAlwaysMatchingBounded(c)) {
                continue;
            }
            if (c.unbounded && c.operations.isEmpty()) {
                anyRejected = true;
                continue;
            }
            allDecided = false;
            break;
        }
        if (allDecided) {
            if (!anyRejected) {
                for (int i = 0; i < candidates.size(); ++i) {
                    attachedLootModifiers.add(candidates.get(i).source);
                }
                return candidates;
            }
            ArrayList<Candidate> kept = new ArrayList<>(candidates.size());
            for (int i = 0; i < candidates.size(); ++i) {
                Candidate c = candidates.get(i);
                if (!(c.unbounded && c.operations.isEmpty())) {
                    kept.add(c);
                    attachedLootModifiers.add(c.source);
                }
            }
            return kept;
        }
        List<ItemStack> items = table.getItems();
        ArrayList<Candidate> matched = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); ++i) {
            Candidate c = candidates.get(i);
            if (c.unbounded && c.operations.isEmpty()) {
                continue;
            }
            if (isAlwaysMatchingBounded(c) || matchesItems(c, items)) {
                matched.add(c);
                attachedLootModifiers.add(c.source);
            }
        }
        return matched;
    }

    private static boolean isAlwaysMatchingBounded(Candidate c) {
        if (c.unbounded) {
            return false;
        }
        List<?> ops = c.operations;
        boolean checkLootJs = AlioptConfig.enableLegacyModifierOpt();
        for (int i = 0; i < ops.size(); ++i) {
            if (LootApi.INSTANCE.alwaysMatches(c.source, ops.get(i), checkLootJs)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesItems(Candidate candidate, List<ItemStack> items) {
        if (items.isEmpty()) {
            return !candidate.unbounded;
        }
        List<?> ops = candidate.operations;
        if (ops.isEmpty()) {
            return false;
        }
        try {
            for (int i = 0; i < items.size(); ++i) {
                ItemStack stack = items.get(i);
                for (int j = 0; j < ops.size(); ++j) {
                    if (LootApi.INSTANCE.matches(ops.get(j), stack)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Throwable e) {
            ALI_LOGGER.warn("Failed to evaluate loot modifier operation predicate: {}", e.getMessage(), e);
            return !candidate.unbounded;
        }
    }

    /**
     * 在后台线程为所有页面补齐 BLOCK / LOOT_TABLE / UNBOUNDED 旧版修改器，严格保持原版顺序：
     * 方块页：BLOCK -> LOOT_TABLE -> UNBOUNDED；实体页：ENTITY -> LOOT_TABLE -> UNBOUNDED；玩法页：LOOT_TABLE -> UNBOUNDED。
     */
    private static void resolveLegacyModifiers(
            List<PendingPage> pages,
            LegacyLootModifierIndex.BlockIndex blockIndex,
            LegacyLootModifierIndex.TableIndex tableIndex,
            List<ILootModifier<?>> unboundedLootModifiers,
            long gen
    ) {
        boolean hasBlock = blockIndex.totalCount > 0;
        boolean hasTable = tableIndex.totalCount > 0;
        boolean hasUnbounded = !unboundedLootModifiers.isEmpty();
        if (!hasBlock && !hasTable && !hasUnbounded) {
            return;
        }
        ArrayList<ILootModifier<?>> scratch = new ArrayList<>(16);
        for (int i = 0; i < pages.size(); ++i) {
            if ((i & 1023) == 0 && isCancelled(gen)) {
                return;
            }
            PendingPage pending = pages.get(i);
            scratch.clear();
            if (pending.kind == PageKind.BLOCK) {
                if (hasBlock) {
                    blockIndex.appendMatches(pending.page.blocks(), scratch, FastLootServerPipeline::predicateModifier);
                }
            } else if (pending.kind == PageKind.ENTITY && !pending.lootModifiers.isEmpty()) {
                scratch.addAll(pending.lootModifiers);
            }
            if (hasTable) {
                tableIndex.appendMatches(pending.page.tableId(), scratch, FastLootServerPipeline::predicateModifier);
            }
            if (hasUnbounded) {
                scratch.addAll(unboundedLootModifiers);
            }
            if (!scratch.isEmpty()) {
                pending.lootModifiers = new ArrayList<>(scratch);
            }
        }
    }

    /**
     * 仅诊断模式启用：将索引得到的 BLOCK / LOOT_TABLE / UNBOUNDED 匹配结果与原版线性 predicate 逐页核对。
     */
    private static void verifyLegacyBlockAndTableMatches(
            List<PendingPage> pages,
            List<ILootModifier<?>> blockLootModifiers,
            List<ILootModifier<?>> lootTableLootModifiers,
            List<ILootModifier<?>> unboundedLootModifiers
    ) {
        long start = System.currentTimeMillis();
        int diffs = 0;
        ArrayList<ILootModifier<?>> expected = new ArrayList<>(16);
        for (int pIdx = 0; pIdx < pages.size(); ++pIdx) {
            PendingPage pending = pages.get(pIdx);
            expected.clear();
            if (pending.kind == PageKind.BLOCK) {
                List<Block> blocks = pending.page.blocks();
                for (int i = 0; i < blockLootModifiers.size(); ++i) {
                    ILootModifier<?> m = blockLootModifiers.get(i);
                    for (int b = 0; b < blocks.size(); ++b) {
                        if (predicateModifier(m, blocks.get(b))) {
                            expected.add(m);
                            break;
                        }
                    }
                }
            } else if (pending.kind == PageKind.ENTITY) {
                for (int i = 0; i < pending.lootModifiers.size(); ++i) {
                    ILootModifier<?> m = pending.lootModifiers.get(i);
                    if (m.getType() == ILootModifier.IType.ENTITY) {
                        expected.add(m);
                    }
                }
            }
            Identifier loc = pending.page.tableId();
            for (int i = 0; i < lootTableLootModifiers.size(); ++i) {
                ILootModifier<?> m = lootTableLootModifiers.get(i);
                if (predicateModifier(m, loc)) {
                    expected.add(m);
                }
            }
            expected.addAll(unboundedLootModifiers);
            if (!expected.equals(pending.lootModifiers)) {
                ++diffs;
                if (diffs <= 5) {
                    Aliopt.LOGGER.warn(
                            "[aliopt] LEGACY_DIFF on {} (kind={}): expected={}, actual={}",
                            loc, pending.kind, expected.size(), pending.lootModifiers.size()
                    );
                }
            }
        }
        Aliopt.LOGGER.info(
                "[aliopt] Legacy ILootModifier verifier checked {} pages in {}ms: diffs={}",
                pages.size(), System.currentTimeMillis() - start, diffs
        );
    }

    /**
     * 针对仅含原版标准条目（LootItem / EmptyLootItem / TagEntry / 组合条目 / NestedLootTable）的战利品表直接提取物品列表，
     * 避免在 filterByItems 阶段为最终会被跳过的默认方块表构建整棵 LootTableNode 与 TooltipNode 树。
     * 遇到 DynamicLoot 或任意自定义模组条目时返回 false 并回退到原版 getPlainNode()。
     */
    private static boolean tryCollectSimpleTableItems(
            AliServerRegistry serverRegistry,
            LootTable lootTable,
            List<LootItemFunction> inheritedFunctions,
            List<ItemStack> out,
            @Nullable Set<Identifier> visited,
            int depth
    ) {
        if (depth > 16) {
            return false;
        }
        LootTableAccessor tableAcc = (LootTableAccessor) (Object) lootTable;
        List<LootPool> pools = tableAcc.aliopt$getPools();
        List<LootItemFunction> tableFunctions = combineFunctions(inheritedFunctions, tableAcc.aliopt$getFunctions());
        for (int i = 0; i < pools.size(); ++i) {
            LootPoolAccessor poolAcc = (LootPoolAccessor) (Object) pools.get(i);
            List<LootItemFunction> poolFunctions = combineFunctions(tableFunctions, poolAcc.aliopt$getFunctions());
            List<LootPoolEntryContainer> entries = poolAcc.aliopt$getEntries();
            if (!tryCollectSimpleEntries(serverRegistry, entries, poolFunctions, out, visited, depth)) {
                return false;
            }
        }
        return true;
    }

    private static List<LootItemFunction> combineFunctions(List<LootItemFunction> outer, List<LootItemFunction> inner) {
        if (outer.isEmpty()) {
            return inner;
        }
        if (inner.isEmpty()) {
            return outer;
        }
        ArrayList<LootItemFunction> merged = new ArrayList<>(outer.size() + inner.size());
        merged.addAll(outer);
        merged.addAll(inner);
        return merged;
    }

    private static boolean tryCollectSimpleEntries(
            AliServerRegistry serverRegistry,
            List<LootPoolEntryContainer> entries,
            List<LootItemFunction> inheritedFunctions,
            List<ItemStack> out,
            @Nullable Set<Identifier> visited,
            int depth
    ) {
        if (depth > 16) {
            return false;
        }
        for (int i = 0; i < entries.size(); ++i) {
            LootPoolEntryContainer entry = entries.get(i);
            Class<?> cls = entry.getClass();
            if (cls == LootItem.class) {
                ItemStack stack = ((LootItemAccessor) (Object) entry).aliopt$getItem().value().getDefaultInstance();
                List<LootItemFunction> entryFunctions = ((LootPoolSingletonAccessor) (Object) entry).aliopt$getFunctions();
                if (!inheritedFunctions.isEmpty()) {
                    stack = TooltipUtils.getItemStack(serverRegistry, stack, inheritedFunctions);
                }
                if (!entryFunctions.isEmpty()) {
                    stack = TooltipUtils.getItemStack(serverRegistry, stack, entryFunctions);
                }
                if (!stack.isEmpty()) {
                    out.add(stack);
                }
            } else if (cls == EmptyLootItem.class) {
                // 空条目不产出任何物品
            } else if (cls == TagEntry.class) {
                out.addAll(ParseOptHelper.resolveTagToStacks(((TagEntryAccessor) (Object) entry).aliopt$getTag()));
            } else if (cls == AlternativesEntry.class || cls == EntryGroup.class || cls == SequentialEntry.class) {
                List<LootPoolEntryContainer> children = ((CompositeEntryBaseAccessor) (Object) entry).aliopt$getChildren();
                if (!tryCollectSimpleEntries(serverRegistry, children, inheritedFunctions, out, visited, depth + 1)) {
                    return false;
                }
            } else if (cls == NestedLootTable.class) {
                List<LootItemFunction> nestedFunctions = combineFunctions(
                        inheritedFunctions,
                        ((LootPoolSingletonAccessor) (Object) entry).aliopt$getFunctions()
                );
                var contents = ((NestedLootTableAccessor) (Object) entry).aliopt$getContents();
                if (contents.left().isPresent()) {
                    Identifier refId = contents.left().get().identifier();
                    LootTable nested = ((AliServerRegistryAccessor) (Object) serverRegistry).aliopt$getLootTableMap().get(refId);
                    if (nested == null) {
                        continue;
                    }
                    Set<Identifier> seen = visited != null ? visited : new HashSet<>(4);
                    if (!seen.add(refId)) {
                        continue;
                    }
                    try {
                        if (!tryCollectSimpleTableItems(serverRegistry, nested, nestedFunctions, out, seen, depth + 1)) {
                            return false;
                        }
                    } finally {
                        seen.remove(refId);
                    }
                } else if (contents.right().isPresent()) {
                    if (!tryCollectSimpleTableItems(serverRegistry, contents.right().get(), nestedFunctions, out, visited, depth + 1)) {
                        return false;
                    }
                }
            } else {
                return false;
            }
        }
        return true;
    }

    private static void collectItemsInto(IDataNode node, List<ItemStack> out) {
        if (node instanceof ListNode listNode) {
            for (IDataNode n : listNode.nodes()) {
                collectItemsInto(n, out);
            }
        } else if (node instanceof IItemNode itemNode) {
            List<ItemStack> items = itemNode.getItems();
            for (int i = 0; i < items.size(); ++i) {
                ItemStack stack = items.get(i);
                if (!stack.isEmpty()) {
                    out.add(stack);
                }
            }
        }
    }

    @NotNull
    private static List<IDataNode> getFakeLootPools(Identifier location, LootApi.Tables tables, Map<Identifier, LootTable> fakeLootTables) {
        LootTable fakeLootTable = fakeLootTables.get(location);
        if (fakeLootTable != null) {
            IDataNode fakeNode = tables.parse(fakeLootTable, List.of(), null);
            if (fakeNode instanceof LootTableNode fakeLootTableNode) {
                return fakeLootTableNode.nodes();
            }
        }
        return Collections.emptyList();
    }

    private enum PageKind {
        BLOCK,
        ENTITY,
        GAMEPLAY
    }

    private record MatchedModifier(IPageLootModifier modifier, PageMatch match) {
    }

    private record Candidate(Object source, List<?> operations, boolean unbounded) {
    }

    private record PhaseOneSnapshot(
            LootApi.Tables tables,
            List<PendingPage> pages,
            Map<Identifier, LootTable> fakeLootTables,
            List<ILootModifier<?>> lootModifiers,
            List<ILootModifier<?>> blockLootModifiers,
            List<ILootModifier<?>> lootTableLootModifiers,
            List<ILootModifier<?>> unboundedLootModifiers,
            @Nullable LegacyLootModifierIndex.EntityIndex entityIndex,
            boolean offloadLegacy,
            List<IPageLootModifier> pageLootModifiers,
            Map<Identifier, IDataNode> tradeNodes,
            RegistryAccess registryAccess,
            HolderLookup.Provider lootLookup,
            boolean isDedicated,
            long totalStart
    ) {
    }

    private static final class PendingPage {
        final PageKind kind;
        final LootPage page;
        @Nullable
        final LootTable lootTable;
        List<ILootModifier<?>> lootModifiers;
        @Nullable
        final EntityLootTableResolver.PageReason reason;
        final List<MatchedModifier> boundLootModifiers = new ArrayList<>();
        final List<MatchedModifier> unknownLootModifiers = new ArrayList<>();

        private PendingPage(PageKind kind, LootPage page, @Nullable LootTable lootTable, List<ILootModifier<?>> lootModifiers) {
            this(kind, page, lootTable, lootModifiers, null);
        }

        private PendingPage(PageKind kind, LootPage page, @Nullable LootTable lootTable, List<ILootModifier<?>> lootModifiers, @Nullable EntityLootTableResolver.PageReason reason) {
            this.kind = kind;
            this.page = page;
            this.lootTable = lootTable;
            this.lootModifiers = lootModifiers;
            this.reason = reason;
        }
    }

    private static final class PageTable {
        private final LootApi.Tables tables;
        private final AliServerRegistry serverRegistry;
        @Nullable
        private final LootTable lootTable;
        private final Identifier location;
        private final Map<Identifier, LootTable> fakeLootTables;
        private final long @Nullable [] plainNodeNsBox;
        private final boolean preferPlainNode;
        @Nullable
        private LootTableNode plainNode;
        @Nullable
        private List<IDataNode> fakePools;
        @Nullable
        private List<ItemStack> items;

        private PageTable(LootApi.Tables tables, AliServerRegistry serverRegistry, @Nullable LootTable lootTable, Identifier location, Map<Identifier, LootTable> fakeLootTables, long @Nullable [] plainNodeNsBox, boolean preferPlainNode) {
            this.tables = tables;
            this.serverRegistry = serverRegistry;
            this.lootTable = lootTable;
            this.location = location;
            this.fakeLootTables = fakeLootTables;
            this.plainNodeNsBox = plainNodeNsBox;
            this.preferPlainNode = preferPlainNode;
        }

        @NotNull
        private LootTableNode getPlainNode() {
            if (this.plainNode == null) {
                long t = this.plainNodeNsBox != null ? System.nanoTime() : 0L;
                this.plainNode = (LootTableNode) this.tables.parse(Objects.requireNonNull(this.lootTable), List.of(), null);
                if (this.plainNodeNsBox != null) {
                    this.plainNodeNsBox[0] += System.nanoTime() - t;
                }
            }
            return this.plainNode;
        }

        @NotNull
        private List<IDataNode> getFakePools() {
            if (this.fakePools == null) {
                this.fakePools = getFakeLootPools(this.location, this.tables, this.fakeLootTables);
            }
            return this.fakePools;
        }

        @NotNull
        private List<ItemStack> getItems() {
            if (this.items == null) {
                ArrayList<ItemStack> collected = new ArrayList<>();
                try {
                    if (this.lootTable != null) {
                        if (this.plainNode != null) {
                            collectItemsInto(this.plainNode, collected);
                        } else if (this.preferPlainNode
                                || !AlioptConfig.enablePageCollectionOpt()
                                || !(AliGeneration.MODERN ? this.tables.collectItems(this.lootTable, collected)
                                : tryCollectSimpleTableItems(this.serverRegistry, this.lootTable, Collections.emptyList(), collected, null, 0))) {
                            collected.clear();
                            collectItemsInto(this.getPlainNode(), collected);
                        }
                    }
                    if (this.fakeLootTables.containsKey(this.location)) {
                        for (IDataNode node : this.getFakePools()) {
                            collectItemsInto(node, collected);
                        }
                    }
                } catch (Throwable e) {
                    ALI_LOGGER.warn("Failed to collect items of loot table {} with error {}", this.location, e.getMessage(), e);
                }
                this.items = collected;
            }
            return this.items;
        }
    }
}
