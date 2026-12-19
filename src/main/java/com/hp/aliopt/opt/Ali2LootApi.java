package com.hp.aliopt.opt;

import com.hp.aliopt.mixin.accessor.LootPoolAccessor;
import com.hp.aliopt.mixin.accessor.LootTableAccessor;
import com.hp.aliopt.mixin.accessor.LootTableReferenceAccessor;
import com.yanny.aci.CommonLogUtils;
import com.yanny.aci.language.CoreLang;
import com.yanny.aci.tooltip.CoreTooltipUtils;
import com.yanny.aci.tooltip.TooltipBuilder;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.ali.Utils;
import com.yanny.ali.api.IDataNode;
import com.yanny.ali.api.ILootModifier;
import com.yanny.ali.api.IOperation;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.configuration.AliConfig;
import com.yanny.ali.manager.AliServerRegistry;
import com.yanny.ali.plugin.common.NodeUtils;
import com.yanny.ali.plugin.common.nodes.GlobalLootModifierNode;
import com.yanny.ali.plugin.common.nodes.LootTableNode;
import com.yanny.ali.plugin.glm.GlobalLootModifierUtils;
import com.yanny.ali.plugin.glm.IGlobalLootModifierWrapper;
import com.yanny.ali.plugin.glm.IPageLootModifier;
import com.yanny.ali.plugin.glm.LootPage;
import com.yanny.ali.plugin.glm.PageMatch;
import com.yanny.ali.plugin.server.TooltipUtils;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.LootTableReference;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** 仅由 ALI 2.6 加载，保留其节点修改顺序与旧式 LootJS 谓词索引。 */
final class Ali2LootApi implements LootApi {
    @Override
    public List<?> operations(ILootModifier<?> modifier) {
        return modifier.getOperations();
    }

    @Override
    public List<?> operations(IPageLootModifier modifier, LootPage page, PageMatch match) {
        return modifier.getOperations(page, match);
    }

    @Override
    public boolean matches(Object operation, ItemStack stack) {
        return ((IOperation) operation).predicate().test(stack);
    }

    @Override
    public boolean alwaysMatches(Object source, Object operation, boolean checkLootJs) {
        IOperation op = (IOperation) operation;
        return op.predicate() == GlmOptimizationEngine.ALWAYS_TRUE_PREDICATE
                || (checkLootJs && op instanceof IOperation.AddOperation
                && LegacyLootModifierIndex.isLootJsAlwaysTrueAddOperation(source, op.predicate()));
    }

    @Override
    public boolean addsItems(Object operation) {
        return operation instanceof IOperation.AddOperation add && FastLootServerPipeline.hasAnyItems(add.node());
    }

    @Override
    public void clearParseCaches() {
        TooltipSectionOptHelper.clear();
    }

    @Override
    public Tables tables(AliServerRegistry registry) {
        return new LegacyTables(registry);
    }

    private record LegacyTables(AliServerRegistry registry) implements Tables {
        @Override
        public Set<ResourceLocation> references(Map<ResourceLocation, LootTable> tables, Map<ResourceLocation, LootTable> fakeTables) {
            return collectReferencedLootTables(registry, tables, fakeTables);
        }

        @Override
        @SuppressWarnings("unchecked")
        public IDataNode parse(@Nullable LootTable table, List<?> operations, @Nullable LootTableNode cachedPlain) {
            List<IOperation> ops = (List<IOperation>) operations;
            if (table == null) {
                return registry.parseTable(ops);
            }
            if (cachedPlain == null) {
                return registry.parseTable(ops, table);
            }
            if (!ops.isEmpty()) {
                NodeUtils.processOperations(ops, cachedPlain);
            }
            return cachedPlain;
        }
    }

    private static Set<ResourceLocation> collectReferencedLootTables(
            AliServerRegistry serverRegistry,
            Map<ResourceLocation, LootTable> lootTables,
            Map<ResourceLocation, LootTable> fakeLootTables
    ) {
        HashSet<ResourceLocation> referenced = new HashSet<>(serverRegistry.getLootTableReferences());
        for (LootTable lootTable : lootTables.values()) {
            collectReferences(serverRegistry, lootTable, referenced);
        }
        for (LootTable lootTable : fakeLootTables.values()) {
            collectReferences(serverRegistry, lootTable, referenced);
        }
        return referenced;
    }

    private static void collectReferences(AliServerRegistry serverRegistry, LootTable lootTable, Set<ResourceLocation> referenced) {
        List<LootPool> pools = ((LootTableAccessor) (Object) lootTable).aliopt$getPools();
        for (int i = 0; i < pools.size(); ++i) {
            collectReferences(serverRegistry, ((LootPoolAccessor) (Object) pools.get(i)).aliopt$getEntries(), referenced);
        }
    }

    private static void collectReferences(AliServerRegistry serverRegistry, LootPoolEntryContainer[] entries, Set<ResourceLocation> referenced) {
        for (int i = 0; i < entries.length; ++i) {
            collectReferencesSingle(serverRegistry, entries[i], referenced);
        }
    }

    private static void collectReferencesList(AliServerRegistry serverRegistry, List<LootPoolEntryContainer> entries, Set<ResourceLocation> referenced) {
        for (int i = 0; i < entries.size(); ++i) {
            collectReferencesSingle(serverRegistry, entries.get(i), referenced);
        }
    }

    private static void collectReferencesSingle(AliServerRegistry serverRegistry, LootPoolEntryContainer entry, Set<ResourceLocation> referenced) {
        if (entry instanceof LootTableReference reference) {
            referenced.add(((LootTableReferenceAccessor) (Object) reference).aliopt$getName());
        }
        List<LootPoolEntryContainer> children = serverRegistry.getEntryChildren(serverRegistry, entry);
        if (!children.isEmpty()) {
            collectReferencesList(serverRegistry, children, referenced);
        }
    }

    /** 自动探测 GLM 序列化结果缓存 */
    private static final Map<IGlobalLootModifierWrapper, Optional<List<IOperation>>> CACHED_SERIALIZED_OPS =
            Collections.synchronizedMap(new IdentityHashMap<>());

    /** 自动探测 GLM 反射字段节点缓存（序列化失败时按 modifier 实例仅反射一次） */
    private static final Map<IGlobalLootModifierWrapper, TooltipNode> CACHED_FALLBACK_FIELDS =
            Collections.synchronizedMap(new IdentityHashMap<>());

    /** 自动探测 GLM 反射回退操作列表缓存（按 modifier + unexplained 条件列表复用） */
    private static final Map<IGlobalLootModifierWrapper, Map<List<LootItemCondition>, List<IOperation>>> CACHED_FALLBACK_OPS =
            Collections.synchronizedMap(new IdentityHashMap<>());

    @Override
    public void clearModifiers() {
        CACHED_SERIALIZED_OPS.clear();
        CACHED_FALLBACK_FIELDS.clear();
        CACHED_FALLBACK_OPS.clear();
    }

    @Override
    public Optional<IPageLootModifier> autoDetected(IServerUtils utils, IGlobalLootModifierWrapper modifier) {
        if (!modifier.isLootModifier()) {
            return Optional.empty();
        }
        IPageLootModifier inner = GlobalLootModifierUtils.getLootModifier(
                utils,
                modifier.getLootModifier(),
                modifier.getConditions(),
                (page, conditions) -> resolveAutoDetectedOperations(utils, modifier, conditions)
        );
        return Optional.of(new CachedAutoDetectedModifier(inner));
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
        List<IOperation> built = List.of(new IOperation.AddOperation(GlmOptimizationEngine.ALWAYS_TRUE_PREDICATE, new GlobalLootModifierNode(tooltip.build())));
        byConds.put(List.copyOf(conditions), built);
        return built;
    }

    private static Optional<List<IOperation>> buildSerializedOperations(IServerUtils utils, IGlobalLootModifierWrapper modifier) {
        try {
            TooltipBuilder tooltip = utils.getValueTooltip(utils, modifier.getName())
                    .add(CoreTooltipUtils.getClassTooltip(modifier.getLootModifier().getClass()));
            tooltip.add(TooltipUtils.getJsonTooltip(utils, modifier.serialize()));
            return Optional.of(List.of(new IOperation.AddOperation(
                    GlmOptimizationEngine.ALWAYS_TRUE_PREDICATE,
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
}
