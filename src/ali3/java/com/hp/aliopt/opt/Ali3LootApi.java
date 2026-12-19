package com.hp.aliopt.opt;

import com.yanny.aci.CommonLogUtils;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.language.CoreLang;
import com.yanny.aci.tooltip.CoreTooltipUtils;
import com.yanny.aci.tooltip.TooltipBuilder;
import com.yanny.aci.tooltip.TooltipContext;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.ali.api.IDataNode;
import com.yanny.ali.api.ILootModifier;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.api.LootModel;
import com.yanny.ali.api.Modification;
import com.yanny.ali.api.Prob;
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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** ALI 3 的模型仅在当前轮次中共享。生成节点时仍由上游计算条件、权重、替换和删减。 */
public final class Ali3LootApi implements LootApi {
    /** 仅由实际生成物品节点的工厂实现，第三方工厂可能隐藏或替换物品。 */
    @FunctionalInterface
    public interface DirectItemFactory extends LootModel.LeafFactory {
    }

    @Override
    public List<?> operations(ILootModifier<?> modifier) {
        return modifier.getModifications();
    }

    @Override
    public List<?> operations(IPageLootModifier modifier, LootPage page, PageMatch match) {
        return modifier.getModifications(page, match);
    }

    @Override
    public boolean matches(Object operation, ItemStack stack) {
        return ((Modification) operation).target().test(stack);
    }

    @Override
    public boolean alwaysMatches(Object source, Object operation, boolean checkLootJs) {
        return operation instanceof Modification.Add;
    }

    @Override
    public boolean addsItems(Object operation) {
        return operation instanceof Modification.Add add && hasItems(add.content());
    }

    private static boolean hasItems(LootModel.Table table) {
        for (LootModel.Pool pool : table.pools()) {
            for (LootModel entry : pool.entries()) {
                if (hasItems(entry)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasItems(LootModel entry) {
        if (entry instanceof LootModel.Leaf leaf) {
            return leaf.item() != null && !NodeUtils.resolveItems(leaf.item()).isEmpty();
        }
        if (entry instanceof LootModel.SubTable nested) {
            return hasItems(nested.table());
        }
        if (entry instanceof LootModel.Composite group) {
            for (LootModel child : group.children()) {
                if (hasItems(child)) {
                    return true;
                }
            }
        }
        if (entry instanceof LootModel.Modified change) {
            return hasItems(change.original()) || hasItems(change.effect());
        }
        return false;
    }

    @Override
    public Tables tables(AliServerRegistry registry) {
        return new ModelTables(registry);
    }

    private static final class ModelTables implements Tables {
        private final AliServerRegistry registry;
        private final Map<LootTable, LootModel.Table> models = new IdentityHashMap<>();

        private ModelTables(AliServerRegistry registry) {
            this.registry = registry;
        }

        private LootModel.Table model(LootTable table) {
            LootModel.Table result = this.models.get(table);
            if (result == null) {
                result = NodeUtils.getTableModel(this.registry, table, List.of(), List.of());
                this.models.put(table, result);
            }
            return result;
        }

        @Override
        public Set<ResourceLocation> references(Map<ResourceLocation, LootTable> tables, Map<ResourceLocation, LootTable> fakeTables) {
            Set<ResourceLocation> result = new HashSet<>(this.registry.getLootTableReferences());
            index(tables, result);
            index(fakeTables, result);
            return result;
        }

        private void index(Map<ResourceLocation, LootTable> tables, Set<ResourceLocation> result) {
            for (Map.Entry<ResourceLocation, LootTable> entry : tables.entrySet()) {
                TooltipContext.set(entry.getKey());
                try {
                    collectReferences(model(entry.getValue()), result);
                } finally {
                    TooltipContext.clear();
                }
            }
        }

        private static void collectReferences(LootModel.Table table, Set<ResourceLocation> result) {
            for (LootModel.Pool pool : table.pools()) {
                for (LootModel entry : pool.entries()) {
                    collectReferences(entry, result);
                }
            }
        }

        private static void collectReferences(LootModel entry, Set<ResourceLocation> result) {
            if (entry instanceof LootModel.SubTable nested) {
                if (nested.id() != null) {
                    result.add(nested.id());
                }
                collectReferences(nested.table(), result);
            } else if (entry instanceof LootModel.Composite group) {
                for (LootModel child : group.children()) {
                    collectReferences(child, result);
                }
            } else if (entry instanceof LootModel.Modified change) {
                collectReferences(change.original(), result);
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public IDataNode parse(@Nullable LootTable table, List<?> operations, @Nullable LootTableNode cachedPlain) {
            List<Modification> modifications = (List<Modification>) operations;
            if (table == null) {
                return this.registry.parseTable(modifications);
            }
            if (modifications.isEmpty() && cachedPlain != null) {
                return cachedPlain;
            }
            return this.registry.parseTable(model(table), modifications);
        }

        @Override
        public boolean collectItems(LootTable table, List<ItemStack> out) {
            return collectSimple(model(table), out);
        }

        private static boolean collectSimple(LootModel.Table table, List<ItemStack> out) {
            for (LootModel.Pool pool : table.pools()) {
                for (LootModel child : pool.entries()) {
                    if (!collectSimple(child, out)) {
                        return false;
                    }
                }
            }
            return true;
        }

        private static boolean collectSimple(LootModel model, List<ItemStack> out) {
            if (model instanceof LootModel.Leaf leaf && leaf.factory() instanceof DirectItemFactory
                    && leaf.item() != null && leaf.count() != null) {
                out.addAll(NodeUtils.resolveItems(leaf.item()));
                return true;
            }
            // 自定义组合与子表工厂可以丢弃子节点，交给完整解析并复用普通节点。
            return false;
        }
    }

    // 已序列化字段可以共享，未解释的条件属于具体页面，不能沿用另一页面的提示。
    private final Map<IGlobalLootModifierWrapper, TooltipNode> fields = new IdentityHashMap<>();
    private final Map<IGlobalLootModifierWrapper, Map<List<LootItemCondition>, List<Modification>>> operations = new IdentityHashMap<>();

    @Override
    public Optional<IPageLootModifier> autoDetected(IServerUtils utils, IGlobalLootModifierWrapper modifier) {
        if (!modifier.isLootModifier()) {
            return Optional.empty();
        }
        IPageLootModifier inner = GlobalLootModifierUtils.getLootModifier(utils, modifier.getLootModifier(),
                modifier.getConditions(), (page, conditions) -> cachedChanges(utils, modifier, conditions));
        return Optional.of(new AutoDetected(inner));
    }

    private List<Modification> cachedChanges(IServerUtils utils, IGlobalLootModifierWrapper modifier, List<LootItemCondition> conditions) {
        Map<List<LootItemCondition>, List<Modification>> known = this.operations.computeIfAbsent(modifier, k -> new HashMap<>(4));
        List<Modification> existing = known.get(conditions);
        if (existing != null) {
            return existing;
        }
        TooltipNode details = this.fields.computeIfAbsent(modifier, m -> describe(utils, m));
        TooltipNode text = TooltipBuilder.array(b -> {
            b.add(details);
            b.add(utils.getValueTooltip(utils, conditions));
        }).build();
        GlobalLootModifierNode node = new GlobalLootModifierNode(text);
        LootModel.Leaf leaf = new LootModel.Leaf(Prob.ALWAYS, NumberExpr.constant(1.0), 1, null, null, chance -> node);
        LootModel.Pool pool = new LootModel.Pool(Prob.ALWAYS, List.of(leaf), children -> children.get(0));
        List<Modification> built = List.of(new Modification.Add(Prob.ALWAYS, new LootModel.Table(List.of(pool), pools -> pools.get(0))));
        known.put(List.copyOf(conditions), built);
        return built;
    }

    private static TooltipNode describe(IServerUtils utils, IGlobalLootModifierWrapper modifier) {
        TooltipBuilder details = utils.getValueTooltip(utils, modifier.getName())
                .add(CoreTooltipUtils.getClassTooltip(modifier.getLootModifier().getClass()));
        try {
            details.add(TooltipUtils.getJsonTooltip(utils, modifier.serialize()));
        } catch (Throwable error) {
            if (((AliConfig) utils.getConfiguration()).logMoreStatistics) {
                CommonLogUtils.getLogger("ali").warn("Failed to serialize loot modifier {}", modifier.getName(), error);
            }
            TooltipUtils.addObjectFields(utils, details, modifier.getLootModifier(), modifier.getLootModifierClass());
        }
        return details.build(CoreLang.Utils.AUTO_DETECTED);
    }

    private record AutoDetected(IPageLootModifier delegate) implements IPageLootModifier {
        @Override
        public PageMatch test(LootPage page) {
            return delegate.test(page);
        }

        @Override
        public List<Modification> getModifications(LootPage page, PageMatch match) {
            return delegate.getModifications(page, match);
        }

        @Override
        public boolean isAutoDetected() {
            return true;
        }
    }

    @Override
    public void clearModifiers() {
        this.fields.clear();
        this.operations.clear();
    }

    @Override
    public void clearParseCaches() {
        ModelTooltips.clear();
    }
}
