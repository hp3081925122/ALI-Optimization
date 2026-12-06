package com.hp.aliopt.opt;

import com.hp.aliopt.Aliopt;
import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.AliServerRegistryAccessor;
import com.hp.aliopt.mixin.accessor.BlockStateConditionAccessor;
import com.hp.aliopt.mixin.accessor.CompositeConditionAccessor;
import com.hp.aliopt.mixin.accessor.EntityPredicateAccessor;
import com.hp.aliopt.mixin.accessor.EntityPropertyConditionAccessor;
import com.hp.aliopt.mixin.accessor.EntityTypePredicateTagAccessor;
import com.hp.aliopt.mixin.accessor.EntityTypePredicateTypeAccessor;
import com.hp.aliopt.mixin.accessor.InvertedConditionAccessor;
import com.hp.aliopt.mixin.accessor.LootContextAccessor;
import com.hp.aliopt.mixin.accessor.LootTableIdConditionAccessor;
import com.yanny.aci.CommonLogUtils;
import com.yanny.aci.language.CoreLang;
import com.yanny.aci.manager.ManagedRegistry;
import com.yanny.aci.tooltip.CoreTooltipUtils;
import com.yanny.aci.tooltip.TooltipBuilder;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.ali.api.IOperation;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.configuration.AliConfig;
import com.yanny.ali.manager.AliServerRegistry;
import com.yanny.ali.plugin.common.nodes.GlobalLootModifierNode;
import com.yanny.ali.plugin.glm.GlobalLootModifierUtils;
import com.yanny.ali.plugin.glm.IGlobalLootModifierWrapper;
import com.yanny.ali.plugin.glm.ILootContextPreparer;
import com.yanny.ali.plugin.glm.IPageLootModifier;
import com.yanny.ali.plugin.glm.IPageResolver;
import com.yanny.ali.plugin.glm.LootPage;
import com.yanny.ali.plugin.glm.Match;
import com.yanny.ali.plugin.glm.PageMatch;
import com.yanny.ali.plugin.glm.ParamState;
import com.yanny.ali.plugin.glm.Verdict;
import com.yanny.ali.plugin.server.TooltipUtils;
import net.minecraft.advancements.critereon.DistancePredicate;
import net.minecraft.advancements.critereon.EntityEquipmentPredicate;
import net.minecraft.advancements.critereon.EntityFlagsPredicate;
import net.minecraft.advancements.critereon.EntityPredicate;
import net.minecraft.advancements.critereon.EntitySubPredicate;
import net.minecraft.advancements.critereon.EntityTypePredicate;
import net.minecraft.advancements.critereon.LocationPredicate;
import net.minecraft.advancements.critereon.MobEffectsPredicate;
import net.minecraft.advancements.critereon.NbtPredicate;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootDataResolver;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSet;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.DamageSourceCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemBlockStatePropertyCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemEntityPropertyCondition;
import net.minecraftforge.common.loot.LootTableIdCondition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 全局战利品修改器（GLM）优化引擎：
 * 1. 注册 Forge LootTableIdCondition 快速页面解析器，避免走反射/异常探测。
 * 2. 自动识别 ParamSet 纯条件（不读取 queriedLootTableId），每个 ParamSet 仅探测一次并缓存结论。
 * 3. 对表 ID、方块、实体类型与 ParamSet 构建 O(1) 倒排索引，将 O(页面×GLM) 线性探测压缩到只测试候选子集。
 * 4. 复用每 ParamSet 单例 LootContext，消除热点探测期的百万级对象分配。
 */
public final class GlmOptimizationEngine {
    private static final ResourceLocation PROBE_SENTINEL_TABLE =
            new ResourceLocation("aliopt", "__probe_sentinel__");

    /** 无堆栈开销的哨兵异常，语义与 ALI 原版 LootContextProbe.Trap 完全一致 */
    private static final Trap TRAP = new Trap();

    /** 记录通过 GlobalLootModifierUtils 创建的每个 IPageLootModifier 对应的原始对象与条件列表 */
    private static final Map<IPageLootModifier, GlmMeta> MODIFIER_META =
            Collections.synchronizedMap(new IdentityHashMap<>());

    /** 在 getMissingGlobalLootModifier 包装 AutoDetected 期间传递刚创建的内层元数据 */
    private static final ThreadLocal<GlmMeta> LAST_CREATED_META = new ThreadLocal<>();

    /** 恒为真的物品过滤谓词常量，供 filterByItems 识别并跳过无意义的物品树遍历 */
    public static final Predicate<ItemStack> ALWAYS_TRUE_PREDICATE = stack -> true;

    /** 自动探测 GLM 序列化结果缓存 */
    private static final Map<IGlobalLootModifierWrapper, Optional<List<IOperation>>> CACHED_SERIALIZED_OPS =
            Collections.synchronizedMap(new IdentityHashMap<>());

    /** 自动探测 GLM 反射字段节点缓存（序列化失败时按 modifier 实例仅反射一次） */
    private static final Map<IGlobalLootModifierWrapper, TooltipNode> CACHED_FALLBACK_FIELDS =
            Collections.synchronizedMap(new IdentityHashMap<>());

    /** 自动探测 GLM 反射回退操作列表缓存（按 modifier + unexplained 条件列表复用） */
    private static final Map<IGlobalLootModifierWrapper, Map<List<LootItemCondition>, List<IOperation>>> CACHED_FALLBACK_OPS =
            Collections.synchronizedMap(new IdentityHashMap<>());

    /** 当前构建线程绑定的快速探测器 */
    private static final ThreadLocal<FastPageProbe> ACTIVE_PROBE = new ThreadLocal<>();

    private GlmOptimizationEngine() {
    }

    /**
     * 记录由 GlobalLootModifierUtils.getLootModifier 创建的修改器元数据。
     */
    public static void recordModifierMeta(IPageLootModifier created, @Nullable Object modifierObj, List<LootItemCondition> conditions) {
        if (created == null) {
            return;
        }
        GlmMeta meta = new GlmMeta(modifierObj, conditions != null ? List.copyOf(conditions) : List.of());
        MODIFIER_META.put(created, meta);
        LAST_CREATED_META.set(meta);
    }

    /**
     * 将最近一次内层修改器元数据关联到 AutoDetected 包装对象上。
     */
    public static void recordAutoDetectedWrapper(IPageLootModifier wrapper) {
        GlmMeta meta = LAST_CREATED_META.get();
        LAST_CREATED_META.remove();
        if (wrapper != null && meta != null) {
            MODIFIER_META.put(wrapper, meta);
        }
    }

    /**
     * 清理元数据缓存（随 GlobalLootModifierUtils.clearCaches 同步触发）。
     */
    public static void clearModifierMeta() {
        MODIFIER_META.clear();
        LAST_CREATED_META.remove();
        CACHED_SERIALIZED_OPS.clear();
        CACHED_FALLBACK_FIELDS.clear();
        CACHED_FALLBACK_OPS.clear();
    }

    /**
     * 替代 GlobalLootModifierUtils.getMissingGlobalLootModifier：
     * 对 Codec 序列化成功与反射回退两条路径均做缓存，避免匹配上万页面的修改器重复执行反射与提示词构建。
     */
    public static Optional<IPageLootModifier> createCachedAutoDetectedModifier(IServerUtils utils, IGlobalLootModifierWrapper modifier) {
        if (!modifier.isLootModifier()) {
            return Optional.empty();
        }
        IPageLootModifier inner = GlobalLootModifierUtils.getLootModifier(
                utils,
                modifier.getLootModifier(),
                modifier.getConditions(),
                (page, conditions) -> resolveAutoDetectedOperations(utils, modifier, conditions)
        );
        IPageLootModifier wrapped = new CachedAutoDetectedModifier(inner);
        GlmMeta meta = MODIFIER_META.get(inner);
        if (meta != null) {
            MODIFIER_META.put(wrapped, meta);
        }
        LAST_CREATED_META.remove();
        return Optional.of(wrapped);
    }

    private static List<IOperation> resolveAutoDetectedOperations(
            IServerUtils utils,
            IGlobalLootModifierWrapper modifier,
            List<LootItemCondition> conditions
    ) {
        Optional<List<IOperation>> serialized = CACHED_SERIALIZED_OPS.computeIfAbsent(
                modifier,
                m -> buildSerializedOperations(utils, m)
        );
        if (serialized.isPresent()) {
            return serialized.get();
        }
        Map<List<LootItemCondition>, List<IOperation>> byConds =
                CACHED_FALLBACK_OPS.computeIfAbsent(modifier, m -> new HashMap<>(4));
        List<IOperation> cachedOps = byConds.get(conditions);
        if (cachedOps != null) {
            return cachedOps;
        }
        TooltipNode fieldsNode = CACHED_FALLBACK_FIELDS.computeIfAbsent(modifier, m -> {
            TooltipBuilder fieldsTooltip = utils.getValueTooltip(utils, m.getName())
                    .add(CoreTooltipUtils.getClassTooltip(m.getLootModifier().getClass()));
            TooltipUtils.addObjectFields(utils, fieldsTooltip, m.getLootModifier(), m.getLootModifierClass());
            return fieldsTooltip.build(CoreLang.Utils.AUTO_DETECTED);
        });
        TooltipBuilder tooltip = TooltipBuilder.array(b -> {
            b.add(fieldsNode);
            b.add(utils.getValueTooltip(utils, conditions));
        });
        List<IOperation> built = List.of(new IOperation.AddOperation(ALWAYS_TRUE_PREDICATE, new GlobalLootModifierNode(tooltip.build())));
        byConds.put(List.copyOf(conditions), built);
        return built;
    }

    private static Optional<List<IOperation>> buildSerializedOperations(IServerUtils utils, IGlobalLootModifierWrapper modifier) {
        try {
            TooltipBuilder tooltip = utils.getValueTooltip(utils, modifier.getName())
                    .add(CoreTooltipUtils.getClassTooltip(modifier.getLootModifier().getClass()));
            tooltip.add(TooltipUtils.getJsonTooltip(utils, modifier.serialize()));
            return Optional.of(List.of(new IOperation.AddOperation(
                    ALWAYS_TRUE_PREDICATE,
                    new GlobalLootModifierNode(tooltip.build(CoreLang.Utils.AUTO_DETECTED))
            )));
        } catch (Throwable e) {
            if (((AliConfig) utils.getConfiguration()).logMoreStatistics) {
                CommonLogUtils.getLogger("ali").warn("Failed to get GLM info from serialized data for {}", modifier.getName(), e);
            }
            return Optional.empty();
        }
    }

    private record CachedAutoDetectedModifier(IPageLootModifier delegate) implements IPageLootModifier {
        @Override
        @NotNull
        public PageMatch test(LootPage page) {
            return this.delegate.test(page);
        }

        @Override
        @NotNull
        public List<IOperation> getOperations(LootPage page, PageMatch match) {
            return this.delegate.getOperations(page, match);
        }

        @Override
        public boolean isAutoDetected() {
            return true;
        }
    }

    /**
     * Forge LootTableIdCondition 的 O(1) 页面解析器，返回值与原版 LootContextProbe 语义完全等价。
     */
    public static Verdict resolveLootTableId(IServerUtils ignoredUtils, LootTableIdCondition condition, LootPage page) {
        ResourceLocation target = ((LootTableIdConditionAccessor) (Object) condition).aliopt$getTargetLootTableId();
        return target.equals(page.tableId()) ? Verdict.yes(true) : Verdict.NO;
    }

    /**
     * 创建并绑定当前线程的快速探测器。
     */
    public static FastPageProbe bindProbe(AliServerRegistry serverRegistry, LootDataResolver lootData, Collection<LootContextParamSet> paramSets) {
        List<ILootContextPreparer> preparers = ((AliServerRegistryAccessor) (Object) serverRegistry).aliopt$getLootContextPreparers();
        // 仅当只存在 Forge 默认的 queriedLootTableId 准备器（或无准备器）时启用 ParamSet 纯条件缓存
        boolean standardPreparersOnly = preparers.size() <= 1;
        FastPageProbe probe = new FastPageProbe(lootData, standardPreparersOnly, paramSets);
        ACTIVE_PROBE.set(probe);
        return probe;
    }

    /**
     * 解除当前线程的快速探测器绑定。
     */
    public static void unbindProbe() {
        ACTIVE_PROBE.remove();
    }

    /**
     * 供 MixinLootContextProbe 调用：若当前线程已绑定快速探测器则返回快速结果，否则返回 null 回退原版逻辑。
     */
    @Nullable
    public static Verdict tryFastProbe(LootItemCondition condition, LootPage page) {
        FastPageProbe probe = ACTIVE_PROBE.get();
        if (probe == null || !probe.standardPreparersOnly) {
            return null;
        }
        return probe.probe(condition, page);
    }

    /**
     * 构建 GLM 倒排索引。
     */
    public static GlmIndex buildIndex(
            AliServerRegistry serverRegistry,
            List<IPageLootModifier> modifiers,
            Set<LootContextParamSet> allParamSets,
            FastPageProbe fastProbe,
            boolean requireYes
    ) {
        GlmIndex index = new GlmIndex(modifiers.size());
        ManagedRegistry<Class<?>, IPageResolver<Object>> pageResolvers =
                ((AliServerRegistryAccessor) (Object) serverRegistry).aliopt$getPageResolvers();

        int exactTableCount = 0;
        int blockBucketCount = 0;
        int entityBucketCount = 0;
        int paramSetBucketCount = 0;
        int prunedImpossibleCount = 0;
        int prunedNeverYesCount = 0;
        int unindexedCount = 0;
        Map<String, Integer> paramSetCondClassCounts = AlioptConfig.enableDiagnosticTimingLog() ? new HashMap<>() : null;
        List<String> prunedDetails = AlioptConfig.enableDiagnosticTimingLog() ? new ArrayList<>() : null;

        for (int i = 0; i < modifiers.size(); ++i) {
            IPageLootModifier modifier = modifiers.get(i);
            GlmMeta meta = MODIFIER_META.get(modifier);
            if (meta == null) {
                index.unindexed.add(new IndexedModifier(i, modifier));
                ++unindexedCount;
                continue;
            }

            List<Object> terms = new ArrayList<>(meta.conditions.size() + (meta.modifierObj != null ? 1 : 0));
            if (meta.modifierObj != null) {
                terms.add(meta.modifierObj);
            }
            terms.addAll(meta.conditions);

            List<DomainConstraint> constraints = new ArrayList<>(terms.size());
            boolean impossible = false;
            boolean anyCanYes = false;
            boolean anyCanYesOutsideBlock = false;
            boolean anyCanYesOutsideEntity = false;

            for (Object term : terms) {
                DomainConstraint c = analyzeTerm(term, allParamSets, pageResolvers, fastProbe);
                if (c.impossible) {
                    impossible = true;
                    if (prunedDetails != null && prunedDetails.size() < 40) {
                        prunedDetails.add("IMPOSSIBLE(" + describeMeta(meta) + " via " + term.getClass().getName() + ")");
                    }
                    break;
                }
                constraints.add(c);
                if (c.canEverReturnYes) {
                    anyCanYes = true;
                    if (!c.yesOnlyOnBlockPages) {
                        anyCanYesOutsideBlock = true;
                    }
                    if (!c.yesOnlyOnEntityPages) {
                        anyCanYesOutsideEntity = true;
                    }
                }
            }

            if (impossible) {
                ++prunedImpossibleCount;
                continue;
            }
            if (requireYes && !anyCanYes) {
                ++prunedNeverYesCount;
                if (prunedDetails != null && prunedDetails.size() < 40) {
                    prunedDetails.add("NEVER_YES(" + describeMeta(meta) + ")");
                }
                continue;
            }

            Set<ResourceLocation> allowedTables = null;
            Set<Block> allowedBlocks = null;
            Set<EntityType<?>> allowedEntities = null;
            Set<LootContextParamSet> allowedParamSets = null;

            for (DomainConstraint c : constraints) {
                if (c.allowedTables != null) {
                    allowedTables = intersect(allowedTables, c.allowedTables);
                    if (allowedTables.isEmpty()) {
                        impossible = true;
                        break;
                    }
                }
                if (c.allowedBlocks != null) {
                    allowedBlocks = intersect(allowedBlocks, c.allowedBlocks);
                }
                if (c.allowedEntities != null) {
                    allowedEntities = intersect(allowedEntities, c.allowedEntities);
                }
                if (c.allowedParamSets != null) {
                    allowedParamSets = intersect(allowedParamSets, c.allowedParamSets);
                    if (allowedParamSets.isEmpty()) {
                        impossible = true;
                        break;
                    }
                }
            }

            if (impossible) {
                ++prunedImpossibleCount;
                continue;
            }

            IndexedModifier entry = new IndexedModifier(i, modifier);

            // 优先级 1：按精确战利品表 ID 索引（最高选择性，几乎均为 O(1)）
            if (allowedTables != null) {
                for (ResourceLocation id : allowedTables) {
                    index.byTableId.computeIfAbsent(id, k -> new ArrayList<>(2)).add(entry);
                }
                ++exactTableCount;
                continue;
            }

            // 优先级 2：按方块集合索引
            if (allowedBlocks != null) {
                for (Block block : allowedBlocks) {
                    index.byBlock.computeIfAbsent(block, k -> new ArrayList<>(2)).add(entry);
                }
                // 仅当在非方块页（如 ALL_PARAMS 玩法表）上仍有可能通过时才放入非方块兜底桶
                if (!requireYes || anyCanYesOutsideBlock) {
                    Set<LootContextParamSet> targetParamSets = allowedParamSets != null ? allowedParamSets : allParamSets;
                    for (LootContextParamSet ps : targetParamSets) {
                        if (getParamState(ps, LootContextParams.BLOCK_STATE) != ParamState.DISALLOWED) {
                            index.nonBlockByParamSet.computeIfAbsent(ps, k -> new ArrayList<>()).add(entry);
                        }
                    }
                }
                ++blockBucketCount;
                continue;
            }

            // 优先级 3：按实体类型集合索引
            if (allowedEntities != null) {
                for (EntityType<?> entityType : allowedEntities) {
                    index.byEntityType.computeIfAbsent(entityType, k -> new ArrayList<>(2)).add(entry);
                }
                // 仅当在非实体页上仍有可能通过时才放入非实体兜底桶
                if (!requireYes || anyCanYesOutsideEntity) {
                    Set<LootContextParamSet> targetParamSets = allowedParamSets != null ? allowedParamSets : allParamSets;
                    for (LootContextParamSet ps : targetParamSets) {
                        if (getParamState(ps, LootContextParams.THIS_ENTITY) != ParamState.DISALLOWED) {
                            index.nonEntityByParamSet.computeIfAbsent(ps, k -> new ArrayList<>()).add(entry);
                        }
                    }
                }
                ++entityBucketCount;
                continue;
            }

            // 优先级 4：按兼容的 ParamSet 分桶
            Set<LootContextParamSet> targetParamSets = allowedParamSets != null ? allowedParamSets : allParamSets;
            for (LootContextParamSet ps : targetParamSets) {
                index.byParamSet.computeIfAbsent(ps, k -> new ArrayList<>()).add(entry);
            }
            if (paramSetCondClassCounts != null) {
                String sig = describeMeta(meta);
                paramSetCondClassCounts.merge(sig, 1, Integer::sum);
            }
            ++paramSetBucketCount;
        }

        if (AlioptConfig.enableDiagnosticTimingLog()) {
            Aliopt.LOGGER.info(
                    "[aliopt] Built GLM index (requireYes={}, total={}): byTable={}, byBlock={}, byEntity={}, byParamSet={}, prunedImpossible={}, prunedNeverYes={}, unindexed={}",
                    requireYes, modifiers.size(), exactTableCount, blockBucketCount, entityBucketCount,
                    paramSetBucketCount, prunedImpossibleCount, prunedNeverYesCount, unindexedCount
            );
            if (paramSetCondClassCounts != null && !paramSetCondClassCounts.isEmpty()) {
                List<Map.Entry<String, Integer>> top = new ArrayList<>(paramSetCondClassCounts.entrySet());
                top.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
                int limit = Math.min(20, top.size());
                for (int k = 0; k < limit; ++k) {
                    Map.Entry<String, Integer> e = top.get(k);
                    Aliopt.LOGGER.info("[aliopt]   byParamSet[{}]: {} x {}", k, e.getValue(), e.getKey());
                }
            }
            if (prunedDetails != null && !prunedDetails.isEmpty()) {
                for (String d : prunedDetails) {
                    Aliopt.LOGGER.info("[aliopt]   pruned: {}", d);
                }
            }
        }
        return index;
    }

    public static String describeModifier(IPageLootModifier modifier) {
        GlmMeta meta = MODIFIER_META.get(modifier);
        return meta != null ? describeMeta(meta) : ("untracked:" + modifier.getClass().getName());
    }

    private static String describeMeta(GlmMeta meta) {
        StringBuilder sb = new StringBuilder();
        sb.append(meta.modifierObj != null ? meta.modifierObj.getClass().getSimpleName() : "null");
        sb.append("[");
        for (int i = 0; i < meta.conditions.size(); ++i) {
            if (i > 0) {
                sb.append(", ");
            }
            LootItemCondition c = meta.conditions.get(i);
            sb.append(c.getClass().getName());
            if (c instanceof AnyOfCondition anyOf) {
                LootItemCondition[] sub = ((CompositeConditionAccessor) (Object) anyOf).aliopt$getTerms();
                sb.append("(").append(sub.length).append(":");
                if (sub.length > 0) {
                    sb.append(sub[0].getClass().getSimpleName());
                }
                sb.append(")");
            } else if (c instanceof AllOfCondition allOf) {
                LootItemCondition[] sub = ((CompositeConditionAccessor) (Object) allOf).aliopt$getTerms();
                sb.append("(").append(sub.length).append(":");
                if (sub.length > 0) {
                    sb.append(sub[0].getClass().getSimpleName());
                }
                sb.append(")");
            } else if (c instanceof InvertedLootItemCondition inv) {
                LootItemCondition inner = ((InvertedConditionAccessor) (Object) inv).aliopt$getTerm();
                sb.append("(").append(inner.getClass().getSimpleName()).append(")");
            }
        }
        sb.append("]");
        return sb.toString();
    }

    private static DomainConstraint analyzeTerm(
            Object term,
            Set<LootContextParamSet> allParamSets,
            ManagedRegistry<Class<?>, IPageResolver<Object>> pageResolvers,
            FastPageProbe fastProbe
    ) {
        if (term instanceof LootTableIdCondition cond) {
            ResourceLocation target = ((LootTableIdConditionAccessor) (Object) cond).aliopt$getTargetLootTableId();
            return DomainConstraint.exactTable(target);
        }

        if (term instanceof LootItemBlockStatePropertyCondition cond) {
            Block block = ((BlockStateConditionAccessor) (Object) cond).aliopt$getBlock();
            Set<LootContextParamSet> compatible = new HashSet<>();
            for (LootContextParamSet ps : allParamSets) {
                if (ps == LootContextParamSets.BLOCK || getParamState(ps, LootContextParams.BLOCK_STATE) != ParamState.DISALLOWED) {
                    compatible.add(ps);
                }
            }
            if (compatible.isEmpty()) {
                return DomainConstraint.IMPOSSIBLE;
            }
            return DomainConstraint.forBlock(block, compatible);
        }

        if (term instanceof LootItemEntityPropertyCondition cond) {
            EntityPropertyConditionAccessor condAcc = (EntityPropertyConditionAccessor) (Object) cond;
            EntityPredicate predicate = condAcc.aliopt$getPredicate();
            if (predicate == EntityPredicate.ANY) {
                return DomainConstraint.UNRESTRICTED_CAN_YES;
            }
            LootContext.EntityTarget target = condAcc.aliopt$getEntityTarget();
            LootContextParam<?> targetParam = target.getParam();
            Set<LootContextParamSet> compatible = new HashSet<>();
            for (LootContextParamSet ps : allParamSets) {
                if (getParamState(ps, targetParam) != ParamState.DISALLOWED) {
                    compatible.add(ps);
                }
            }
            if (compatible.isEmpty()) {
                return DomainConstraint.IMPOSSIBLE;
            }
            if (target != LootContext.EntityTarget.THIS) {
                return DomainConstraint.forParamSets(compatible, false);
            }
            EntityPredicateAccessor predAcc = (EntityPredicateAccessor) (Object) predicate;
            EntityTypePredicate entityTypePredicate = predAcc.aliopt$getEntityType();
            if (entityTypePredicate != EntityTypePredicate.ANY) {
                Set<EntityType<?>> types = extractEntityTypes(entityTypePredicate);
                return DomainConstraint.forEntities(types, compatible);
            }
            boolean canYes = predAcc.aliopt$getSubPredicate() != EntitySubPredicate.ANY || !hasUntestableParts(predAcc);
            return DomainConstraint.forParamSets(compatible, canYes, true);
        }

        if (term instanceof DamageSourceCondition) {
            Set<LootContextParamSet> compatible = new HashSet<>();
            for (LootContextParamSet ps : allParamSets) {
                if (getParamState(ps, LootContextParams.DAMAGE_SOURCE) != ParamState.DISALLOWED) {
                    compatible.add(ps);
                }
            }
            return compatible.isEmpty() ? DomainConstraint.IMPOSSIBLE : DomainConstraint.forParamSets(compatible, false);
        }

        if (term instanceof AllOfCondition allOf) {
            LootItemCondition[] children = ((CompositeConditionAccessor) (Object) allOf).aliopt$getTerms();
            if (children.length == 0) {
                return DomainConstraint.UNRESTRICTED_CAN_YES;
            }
            Set<ResourceLocation> tables = null;
            Set<Block> blocks = null;
            Set<EntityType<?>> entities = null;
            Set<LootContextParamSet> paramSets = null;
            boolean allCanYes = true;
            boolean anyYesOnlyBlock = false;
            boolean anyYesOnlyEntity = false;
            for (int i = 0; i < children.length; ++i) {
                DomainConstraint c = analyzeTerm(children[i], allParamSets, pageResolvers, fastProbe);
                if (c.impossible) {
                    return DomainConstraint.IMPOSSIBLE;
                }
                allCanYes &= c.canEverReturnYes;
                anyYesOnlyBlock |= c.yesOnlyOnBlockPages;
                anyYesOnlyEntity |= c.yesOnlyOnEntityPages;
                if (c.allowedTables != null) {
                    tables = intersect(tables, c.allowedTables);
                    if (tables.isEmpty()) {
                        return DomainConstraint.IMPOSSIBLE;
                    }
                }
                if (c.allowedBlocks != null) {
                    blocks = intersect(blocks, c.allowedBlocks);
                }
                if (c.allowedEntities != null) {
                    entities = intersect(entities, c.allowedEntities);
                }
                if (c.allowedParamSets != null) {
                    paramSets = intersect(paramSets, c.allowedParamSets);
                    if (paramSets.isEmpty()) {
                        return DomainConstraint.IMPOSSIBLE;
                    }
                }
            }
            return new DomainConstraint(false, tables, blocks, entities, paramSets, allCanYes, allCanYes && anyYesOnlyBlock, allCanYes && anyYesOnlyEntity);
        }

        if (term instanceof AnyOfCondition anyOf) {
            LootItemCondition[] children = ((CompositeConditionAccessor) (Object) anyOf).aliopt$getTerms();
            if (children.length == 0) {
                return DomainConstraint.IMPOSSIBLE;
            }
            Set<ResourceLocation> tables = new HashSet<>();
            boolean allHaveTables = true;
            Set<Block> blocks = new HashSet<>();
            boolean allHaveBlocks = true;
            Set<EntityType<?>> entities = new HashSet<>();
            boolean allHaveEntities = true;
            Set<LootContextParamSet> paramSets = new HashSet<>();
            boolean allHaveParamSets = true;
            boolean anyCanYes = false;
            boolean allYesOnlyBlock = true;
            boolean allYesOnlyEntity = true;
            int viableBranches = 0;

            for (int i = 0; i < children.length; ++i) {
                DomainConstraint c = analyzeTerm(children[i], allParamSets, pageResolvers, fastProbe);
                if (c.impossible) {
                    continue;
                }
                ++viableBranches;
                if (c.canEverReturnYes) {
                    anyCanYes = true;
                    allYesOnlyBlock &= c.yesOnlyOnBlockPages;
                    allYesOnlyEntity &= c.yesOnlyOnEntityPages;
                }
                if (c.allowedTables != null) {
                    tables.addAll(c.allowedTables);
                } else {
                    allHaveTables = false;
                }
                if (c.allowedBlocks != null) {
                    blocks.addAll(c.allowedBlocks);
                } else {
                    allHaveBlocks = false;
                }
                if (c.allowedEntities != null) {
                    entities.addAll(c.allowedEntities);
                } else {
                    allHaveEntities = false;
                }
                if (c.allowedParamSets != null) {
                    paramSets.addAll(c.allowedParamSets);
                } else {
                    allHaveParamSets = false;
                }
            }
            if (viableBranches == 0) {
                return DomainConstraint.IMPOSSIBLE;
            }
            return new DomainConstraint(
                    false,
                    allHaveTables ? tables : null,
                    allHaveBlocks ? blocks : null,
                    allHaveEntities ? entities : null,
                    allHaveParamSets ? paramSets : null,
                    anyCanYes,
                    anyCanYes && allYesOnlyBlock,
                    anyCanYes && allYesOnlyEntity
            );
        }

        if (term instanceof InvertedLootItemCondition inverted) {
            LootItemCondition inner = ((InvertedConditionAccessor) (Object) inverted).aliopt$getTerm();
            if (fastProbe.standardPreparersOnly
                    && !(inner instanceof LootTableIdCondition)
                    && !(inner instanceof AllOfCondition)
                    && !(inner instanceof AnyOfCondition)
                    && !(inner instanceof InvertedLootItemCondition)
                    && pageResolvers.get(inner.getClass()).isEmpty()) {
                Set<LootContextParamSet> compatible = new HashSet<>();
                boolean canYes = false;
                for (LootContextParamSet ps : allParamSets) {
                    ProbeClassification cls = fastProbe.classify(inner, ps);
                    if (cls.tableIdDependent) {
                        return DomainConstraint.UNRESTRICTED_CAN_YES;
                    }
                    Verdict inv = invertVerdict(cls.pureVerdict);
                    if (inv.match() != Match.NO) {
                        compatible.add(ps);
                        if (inv.match() == Match.YES) {
                            canYes = true;
                        }
                    }
                }
                if (compatible.isEmpty()) {
                    return DomainConstraint.IMPOSSIBLE;
                }
                return DomainConstraint.forParamSets(compatible, canYes);
            }
            return DomainConstraint.UNRESTRICTED_CAN_YES;
        }

        // 若有第三方自定义 IPageResolver，保守视为无限制且可能返回 YES
        if (pageResolvers.get(term.getClass()).isPresent()) {
            return DomainConstraint.UNRESTRICTED_CAN_YES;
        }

        if (term instanceof LootItemCondition cond) {
            if (!fastProbe.standardPreparersOnly) {
                return DomainConstraint.UNRESTRICTED_CAN_YES;
            }
            Set<LootContextParamSet> compatible = new HashSet<>();
            boolean canYes = false;
            for (LootContextParamSet ps : allParamSets) {
                ProbeClassification cls = fastProbe.classify(cond, ps);
                if (cls.tableIdDependent) {
                    compatible.add(ps);
                    canYes = true;
                } else if (cls.pureVerdict.match() != Match.NO) {
                    compatible.add(ps);
                    if (cls.pureVerdict.match() == Match.YES) {
                        canYes = true;
                    }
                }
            }
            if (compatible.isEmpty()) {
                return DomainConstraint.IMPOSSIBLE;
            }
            return DomainConstraint.forParamSets(compatible, canYes);
        }

        // 非 LootItemCondition 且无自定义解析器（例如未注册解析器的 GLM 实例自身）永远返回 UNKNOWN
        return DomainConstraint.UNRESTRICTED_NEVER_YES;
    }

    private static Set<EntityType<?>> extractEntityTypes(EntityTypePredicate predicate) {
        if ((Object) predicate instanceof EntityTypePredicateTypeAccessor typeAcc) {
            EntityType<?> type = typeAcc.aliopt$getType();
            return type != null ? Set.of(type) : Set.of();
        }
        if ((Object) predicate instanceof EntityTypePredicateTagAccessor tagAcc) {
            Set<EntityType<?>> types = new HashSet<>();
            for (Holder<EntityType<?>> holder : BuiltInRegistries.ENTITY_TYPE.getTagOrEmpty(tagAcc.aliopt$getTag())) {
                types.add(holder.value());
            }
            return types;
        }
        // 自定义 EntityTypePredicate 子类：回退扫描实体注册表，确保零漏判
        Set<EntityType<?>> types = new HashSet<>();
        for (EntityType<?> entityType : BuiltInRegistries.ENTITY_TYPE) {
            if (predicate.matches(entityType)) {
                types.add(entityType);
            }
        }
        return types;
    }

    private static Verdict invertVerdict(Verdict verdict) {
        return switch (verdict.match()) {
            case YES -> verdict.explained() ? Verdict.NO : Verdict.UNKNOWN;
            case NO -> Verdict.yes(false);
            case UNKNOWN -> Verdict.UNKNOWN;
        };
    }

    private static boolean hasUntestableParts(EntityPredicateAccessor predicate) {
        return predicate.aliopt$getDistanceToPlayer() != DistancePredicate.ANY
                || predicate.aliopt$getLocation() != LocationPredicate.ANY
                || predicate.aliopt$getSteppingOnLocation() != LocationPredicate.ANY
                || predicate.aliopt$getEffects() != MobEffectsPredicate.ANY
                || predicate.aliopt$getNbt() != NbtPredicate.ANY
                || predicate.aliopt$getFlags() != EntityFlagsPredicate.ANY
                || predicate.aliopt$getEquipment() != EntityEquipmentPredicate.ANY
                || predicate.aliopt$getVehicle() != EntityPredicate.ANY
                || predicate.aliopt$getPassenger() != EntityPredicate.ANY
                || predicate.aliopt$getTargetedEntity() != EntityPredicate.ANY
                || predicate.aliopt$getTeam() != null;
    }

    private static ParamState getParamState(LootContextParamSet paramSet, LootContextParam<?> param) {
        if (paramSet == LootContextParamSets.ALL_PARAMS) {
            return ParamState.GENERIC;
        }
        if (!paramSet.isAllowed(param)) {
            return ParamState.DISALLOWED;
        }
        return paramSet.getRequired().contains(param) ? ParamState.REQUIRED : ParamState.OPTIONAL;
    }

    private static <T> Set<T> intersect(@Nullable Set<T> current, Set<T> next) {
        if (current == null) {
            return new HashSet<>(next);
        }
        current.retainAll(next);
        return current;
    }

    public record GlmMeta(@Nullable Object modifierObj, List<LootItemCondition> conditions) {
    }

    public record IndexedModifier(int originalIndex, IPageLootModifier modifier) {
    }

    private record ProbeClassification(boolean tableIdDependent, @Nullable Verdict pureVerdict) {
        private static final ProbeClassification DEPENDENT = new ProbeClassification(true, null);
    }

    private record DomainConstraint(
            boolean impossible,
            @Nullable Set<ResourceLocation> allowedTables,
            @Nullable Set<Block> allowedBlocks,
            @Nullable Set<EntityType<?>> allowedEntities,
            @Nullable Set<LootContextParamSet> allowedParamSets,
            boolean canEverReturnYes,
            boolean yesOnlyOnBlockPages,
            boolean yesOnlyOnEntityPages
    ) {
        private static final DomainConstraint IMPOSSIBLE =
                new DomainConstraint(true, null, null, null, null, false, false, false);
        private static final DomainConstraint UNRESTRICTED_CAN_YES =
                new DomainConstraint(false, null, null, null, null, true, false, false);
        private static final DomainConstraint UNRESTRICTED_NEVER_YES =
                new DomainConstraint(false, null, null, null, null, false, false, false);

        private static DomainConstraint exactTable(ResourceLocation tableId) {
            return new DomainConstraint(false, Set.of(tableId), null, null, null, true, false, false);
        }

        private static DomainConstraint forBlock(Block block, Set<LootContextParamSet> compatible) {
            return new DomainConstraint(false, null, Set.of(block), null, compatible, true, true, false);
        }

        private static DomainConstraint forEntities(Set<EntityType<?>> entities, Set<LootContextParamSet> compatible) {
            return new DomainConstraint(false, null, null, entities, compatible, !entities.isEmpty(), false, true);
        }

        private static DomainConstraint forParamSets(Set<LootContextParamSet> compatible, boolean canYes) {
            return new DomainConstraint(false, null, null, null, compatible, canYes, false, false);
        }

        private static DomainConstraint forParamSets(Set<LootContextParamSet> compatible, boolean canYes, boolean yesOnlyEntity) {
            return new DomainConstraint(false, null, null, null, compatible, canYes, false, canYes && yesOnlyEntity);
        }
    }

    /**
     * GLM 倒排索引：按表 ID、方块、实体与 ParamSet 快速召回候选修改器并保持原始注册顺序。
     */
    public static final class GlmIndex {
        final Map<ResourceLocation, List<IndexedModifier>> byTableId = new HashMap<>();
        final Map<Block, List<IndexedModifier>> byBlock = new IdentityHashMap<>();
        final Map<EntityType<?>, List<IndexedModifier>> byEntityType = new IdentityHashMap<>();
        final Map<LootContextParamSet, List<IndexedModifier>> nonBlockByParamSet = new IdentityHashMap<>();
        final Map<LootContextParamSet, List<IndexedModifier>> nonEntityByParamSet = new IdentityHashMap<>();
        final Map<LootContextParamSet, List<IndexedModifier>> byParamSet = new IdentityHashMap<>();
        final List<IndexedModifier> unindexed = new ArrayList<>();

        private final int[] seenStamp;
        private int currentStamp = 0;
        private final ArrayList<IndexedModifier> scratch = new ArrayList<>(32);
        private static final Comparator<IndexedModifier> BY_INDEX = Comparator.comparingInt(IndexedModifier::originalIndex);

        private GlmIndex(int totalModifiers) {
            this.seenStamp = new int[totalModifiers];
        }

        /**
         * 召回可能匹配指定页面的全部候选修改器（严格按原注册顺序去重，复用内部缓冲零额外 HashSet 分配）。
         */
        public List<IndexedModifier> queryCandidates(LootPage page) {
            this.scratch.clear();
            int stamp = ++this.currentStamp;

            addList(this.byTableId.get(page.tableId()), stamp);

            List<Block> blocks = page.blocks();
            if (!blocks.isEmpty()) {
                for (int i = 0; i < blocks.size(); ++i) {
                    addList(this.byBlock.get(blocks.get(i)), stamp);
                }
            } else {
                addList(this.nonBlockByParamSet.get(page.paramSet()), stamp);
            }

            List<EntityType<?>> entityTypes = page.entityTypes();
            if (!entityTypes.isEmpty()) {
                for (int i = 0; i < entityTypes.size(); ++i) {
                    addList(this.byEntityType.get(entityTypes.get(i)), stamp);
                }
            } else {
                addList(this.nonEntityByParamSet.get(page.paramSet()), stamp);
            }

            addList(this.byParamSet.get(page.paramSet()), stamp);
            if (!this.unindexed.isEmpty()) {
                addList(this.unindexed, stamp);
            }

            if (this.scratch.size() > 1) {
                this.scratch.sort(BY_INDEX);
            }
            return this.scratch;
        }

        private void addList(@Nullable List<IndexedModifier> list, int stamp) {
            if (list == null || list.isEmpty()) {
                return;
            }
            for (int i = 0; i < list.size(); ++i) {
                IndexedModifier item = list.get(i);
                int idx = item.originalIndex;
                if (this.seenStamp[idx] != stamp) {
                    this.seenStamp[idx] = stamp;
                    this.scratch.add(item);
                }
            }
        }
    }

    /**
     * 单次战利品读取周期内复用的零分配快速条件探测器与 ParamSet 纯条件缓存。
     */
    public static final class FastPageProbe {
        final boolean standardPreparersOnly;
        private final LootDataResolver lootData;
        private final Map<LootContextParamSet, LootContext> reusableContexts = new IdentityHashMap<>();
        private final Map<LootItemCondition, Map<LootContextParamSet, ProbeClassification>> classificationCache = new IdentityHashMap<>();

        private FastPageProbe(LootDataResolver lootData, boolean standardPreparersOnly, Collection<LootContextParamSet> paramSets) {
            this.lootData = lootData;
            this.standardPreparersOnly = standardPreparersOnly;
            for (LootContextParamSet ps : paramSets) {
                getOrCreateContext(ps);
            }
        }

        private LootContext getOrCreateContext(LootContextParamSet paramSet) {
            return this.reusableContexts.computeIfAbsent(paramSet, ps ->
                    LootContextAccessor.aliopt$create(
                            new LootParams(null, new ParamSetMap(ps), Map.of(), 0.0f),
                            TrapRandom.INSTANCE,
                            this.lootData
                    )
            );
        }

        /**
         * 检测指定条件在指定 ParamSet 下是否为纯 ParamSet 条件，并缓存结果。
         */
        ProbeClassification classify(LootItemCondition condition, LootContextParamSet paramSet) {
            Map<LootContextParamSet, ProbeClassification> perParamSet =
                    this.classificationCache.computeIfAbsent(condition, k -> new IdentityHashMap<>());
            ProbeClassification cached = perParamSet.get(paramSet);
            if (cached != null) {
                return cached;
            }

            LootContext ctx = getOrCreateContext(paramSet);
            ProbeLootContextAccess tracker = (ProbeLootContextAccess) ctx;
            // Forge 原版 setQueriedLootTableId 仅首次生效，复用上下文时必须直接覆盖字段
            tracker.aliopt$forceSetQueriedLootTableId(PROBE_SENTINEL_TABLE);
            tracker.aliopt$beginTableIdTrack();
            Verdict verdict;
            try {
                verdict = condition.test(ctx) ? Verdict.yes(true) : Verdict.NO;
            } catch (Throwable ignored) {
                tracker.aliopt$clearVisited();
                verdict = Verdict.UNKNOWN;
            }
            boolean touchedTableId = tracker.aliopt$endTableIdTrack();
            ProbeClassification result = touchedTableId
                    ? ProbeClassification.DEPENDENT
                    : new ProbeClassification(false, verdict);
            perParamSet.put(paramSet, result);
            return result;
        }

        /**
         * 快速探测条件对指定页面的结果：纯条件直接 O(1) 命中缓存，表 ID 依赖条件复用 LootContext 零分配执行。
         */
        public Verdict probe(LootItemCondition condition, LootPage page) {
            LootContextParamSet ps = page.paramSet();
            ProbeClassification cls = classify(condition, ps);
            if (!cls.tableIdDependent) {
                return cls.pureVerdict;
            }
            LootContext ctx = getOrCreateContext(ps);
            ProbeLootContextAccess access = (ProbeLootContextAccess) ctx;
            access.aliopt$forceSetQueriedLootTableId(page.tableId());
            try {
                return condition.test(ctx) ? Verdict.yes(true) : Verdict.NO;
            } catch (Throwable ignored) {
                access.aliopt$clearVisited();
                return Verdict.UNKNOWN;
            }
        }
    }

    /**
     * 仅基于 LootContextParamSet 的只读探测参数表，与 ALI 原版 LootContextProbe.ParamMap 语义完全一致。
     */
    private static final class ParamSetMap extends AbstractMap<LootContextParam<?>, Object> {
        private final LootContextParamSet paramSet;

        private ParamSetMap(LootContextParamSet paramSet) {
            this.paramSet = paramSet;
        }

        @Override
        public boolean containsKey(Object key) {
            return switch (getParamState(this.paramSet, (LootContextParam<?>) key)) {
                case DISALLOWED -> false;
                case REQUIRED -> true;
                case OPTIONAL, GENERIC -> throw TRAP;
            };
        }

        @Override
        public Object get(Object key) {
            if (getParamState(this.paramSet, (LootContextParam<?>) key) == ParamState.DISALLOWED) {
                return null;
            }
            throw TRAP;
        }

        @Override
        @NotNull
        public Set<Map.Entry<LootContextParam<?>, Object>> entrySet() {
            throw TRAP;
        }
    }

    private static final class TrapRandom implements RandomSource {
        private static final TrapRandom INSTANCE = new TrapRandom();

        @Override
        @NotNull
        public RandomSource fork() {
            throw TRAP;
        }

        @Override
        @NotNull
        public PositionalRandomFactory forkPositional() {
            throw TRAP;
        }

        @Override
        public void setSeed(long seed) {
            throw TRAP;
        }

        @Override
        public int nextInt() {
            throw TRAP;
        }

        @Override
        public int nextInt(int bound) {
            throw TRAP;
        }

        @Override
        public long nextLong() {
            throw TRAP;
        }

        @Override
        public boolean nextBoolean() {
            throw TRAP;
        }

        @Override
        public float nextFloat() {
            throw TRAP;
        }

        @Override
        public double nextDouble() {
            throw TRAP;
        }

        @Override
        public double nextGaussian() {
            throw TRAP;
        }
    }

    private static final class Trap extends Error {
        private Trap() {
            super(null, null, false, false);
        }
    }
}
