package com.hp.aliopt.opt;

import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.api.NumberInterval;
import com.yanny.aci.language.CoreLang;
import com.yanny.aci.tooltip.TooltipBuilder;
import com.yanny.aci.tooltip.TooltipContext;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.aci.tooltip.TooltipNodePalette;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.language.Lang;
import com.yanny.ali.plugin.server.LootCount;
import com.yanny.ali.plugin.server.TooltipUtils;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * 服务端单次战利品解析周期内的 Tooltip 段落与高频组头节点缓存（P1 / P5）：
 * 1. 按调色板实例自动绑定与失效，并随 ParseOptHelper.clearServerCaches() 统一清空，绝不常驻过期引用。
 * 2. 缓存单个 LootItemCondition / LootItemFunction 及其共享 List 对应的完整 TooltipNode 段落，
 *    使同池数十个物品条目与全局单例条件/函数（如 survives_explosion / killed_by_player）实现 O(1) 复用。
 * 3. 缓存高频固定节点（ALL / ALTERNATIVES / SEQUENCE / EMPTY / DYNAMIC / rolls=1 / count=1），消除百万级 TooltipBuilder 分配。
 */
public final class TooltipSectionOptHelper {
    public static final NumberExpr CONST_ZERO = NumberExpr.constant(0.0);
    public static final NumberExpr CONST_ONE = NumberExpr.constant(1.0);
    public static final LootCount COUNT_ONE = new LootCount(CONST_ONE, Collections.emptyList());
    public static final LootCount CHANCE_ONE = new LootCount(CONST_ONE, Collections.emptyList());
    public static final LootCount CHANCE_ZERO = new LootCount(CONST_ZERO, Collections.emptyList());
    public static final NumberInterval INTERVAL_0_64 = NumberInterval.closed(0.0, 64.0);
    public static final NumberInterval INTERVAL_0_16 = NumberInterval.closed(0.0, 16.0);
    public static final NumberInterval INTERVAL_0_1 = NumberInterval.closed(0.0, 1.0);

    private static final int MAX_NODE_CACHE = 32768;
    private static final int MAX_SECTION_CACHE = 16384;

    private static final ThreadLocal<PaletteState> STATE = new ThreadLocal<>();

    @NotNull
    public static LootCount withUsedConditions(NumberExpr value, List<TooltipNode> conditions) {
        if (value instanceof NumberExpr.Cond cond) {
            List<NumberExpr.Branch> origBranches = cond.branches();
            ArrayList<TooltipNode> used = new ArrayList<>(origBranches.size());
            ArrayList<NumberExpr.Branch> branches = new ArrayList<>(origBranches.size());
            for (int i = 0; i < origBranches.size(); ++i) {
                NumberExpr.Branch branch = origBranches.get(i);
                int index = -1;
                if (branch.condition() >= 0) {
                    index = used.size();
                    used.add(conditions.get(branch.condition()));
                }
                branches.add(new NumberExpr.Branch(index, NumberExprOptHelper.dropConditionsFast(branch.value())));
            }
            return new LootCount(NumberExpr.cond(branches, NumberExprOptHelper.dropConditionsFast(cond.otherwise())), used);
        }
        return new LootCount(NumberExprOptHelper.dropConditionsFast(value), Collections.emptyList());
    }

    private TooltipSectionOptHelper() {
    }

    /**
     * 清空当前线程解析缓存（由 ParseOptHelper.clearServerCaches 调用）。
     */
    public static void clear() {
        STATE.remove();
    }

    /**
     * 返回常见最大堆叠数对应的复用闭区间，避免 1.20.1 每次创建 NumberInterval。
     */
    @NotNull
    public static NumberInterval closedStackInterval(int maxStackSize) {
        if (maxStackSize == 64) {
            return INTERVAL_0_64;
        }
        if (maxStackSize == 1) {
            return INTERVAL_0_1;
        }
        if (maxStackSize == 16) {
            return INTERVAL_0_16;
        }
        return NumberInterval.closed(0.0, maxStackSize);
    }

    private static PaletteState state() {
        TooltipNodePalette palette = TooltipContext.getPalette();
        PaletteState st = STATE.get();
        if (st == null || st.palette != palette) {
            st = new PaletteState(palette);
            STATE.set(st);
        }
        return st;
    }

    @NotNull
    public static TooltipNode getGroupAllNode() {
        PaletteState st = state();
        TooltipNode node = st.groupAll;
        if (node == null) {
            node = TooltipUtils.getLootTableTooltip().build();
            st.groupAll = node;
        }
        return node;
    }

    @NotNull
    public static TooltipNode getGroupAlternativesNode() {
        PaletteState st = state();
        TooltipNode node = st.groupAlternatives;
        if (node == null) {
            node = TooltipUtils.getAlternativesTooltip().build();
            st.groupAlternatives = node;
        }
        return node;
    }

    @NotNull
    public static TooltipNode getGroupSequenceNode() {
        PaletteState st = state();
        TooltipNode node = st.groupSequence;
        if (node == null) {
            node = TooltipUtils.getSequentialTooltip().build();
            st.groupSequence = node;
        }
        return node;
    }

    @NotNull
    public static TooltipNode getLootPoolTooltipNode(NumberExpr rolls, List<TooltipNode> rollConditions) {
        if (rollConditions.isEmpty() && rolls instanceof NumberExpr.Const c && c.value() == 1.0) {
            PaletteState st = state();
            TooltipNode node = st.poolRollsOne;
            if (node == null) {
                node = TooltipUtils.getLootPoolTooltip(COUNT_ONE).build();
                st.poolRollsOne = node;
            }
            return node;
        }
        return TooltipUtils.getLootPoolTooltip(new LootCount(rolls, rollConditions)).build();
    }

    @NotNull
    public static TooltipNode getConditionsSectionNode(IServerUtils utils, List<LootItemCondition> conditions) {
        int size = conditions.size();
        if (size == 0) {
            return state().emptyNode;
        }
        PaletteState st = state();
        TooltipNode cached = st.condSectionCache.get(conditions);
        if (cached != null) {
            return cached;
        }
        TooltipNode content = buildConditionListNode(utils, st, conditions, size);
        TooltipNode section = wrapSection(st, content, true);
        if (st.condSectionCache.size() < MAX_SECTION_CACHE) {
            st.condSectionCache.put(conditions, section);
        }
        return section;
    }

    @NotNull
    public static TooltipNode getFunctionsSectionNode(IServerUtils utils, List<LootItemFunction> functions) {
        int size = functions.size();
        if (size == 0) {
            return state().emptyNode;
        }
        PaletteState st = state();
        TooltipNode cached = st.funcSectionCache.get(functions);
        if (cached != null) {
            return cached;
        }
        TooltipNode content = buildFunctionListNode(utils, st, functions, size);
        TooltipNode section = wrapSection(st, content, false);
        if (st.funcSectionCache.size() < MAX_SECTION_CACHE) {
            st.funcSectionCache.put(functions, section);
        }
        return section;
    }

    @NotNull
    public static TooltipNode buildItemTooltipNode(
            IServerUtils utils,
            int quality,
            LootCount chance,
            LootCount count,
            @Nullable NumberInterval countLimit,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions
    ) {
        PaletteState st = state();
        boolean hasQuality = quality != 0;
        boolean hasChance = !(chance.value() instanceof NumberExpr.Const c && c.value() > 0.9999999);
        TooltipNode countNode = getCountNode(st, count, countLimit);
        TooltipNode condNode = conditions.isEmpty() ? null : getConditionsSectionNode(utils, conditions);
        TooltipNode funcNode = functions.isEmpty() ? null : getFunctionsSectionNode(utils, functions);

        boolean hasCond = condNode != null && condNode != st.emptyNode && !condNode.isEmpty(true);
        boolean hasFunc = funcNode != null && funcNode != st.emptyNode && !funcNode.isEmpty(true);
        boolean hasCount = countNode != st.emptyNode && !countNode.isEmpty(true);

        if (!hasQuality && !hasChance && !hasCond && !hasFunc) {
            if (!hasCount) {
                return st.emptyNode;
            }
            if (countNode == st.countOneNonNeg && st.itemTooltipCountOneOnly != null) {
                return st.itemTooltipCountOneOnly;
            }
            if (countNode == st.countOneStack64 && st.itemTooltipCountOne64Only != null) {
                return st.itemTooltipCountOne64Only;
            }
            if (countNode == st.countOneStack1 && st.itemTooltipCountOne1Only != null) {
                return st.itemTooltipCountOne1Only;
            }
            if (countNode == st.countOneStack16 && st.itemTooltipCountOne16Only != null) {
                return st.itemTooltipCountOne16Only;
            }
            TooltipNode built = TooltipNode.getOrCreate(
                    st.palette, null, null, null, null, null, TooltipNode.FLAG_ARRAY, Collections.singletonList(countNode)
            );
            if (countNode == st.countOneNonNeg) {
                st.itemTooltipCountOneOnly = built;
            } else if (countNode == st.countOneStack64) {
                st.itemTooltipCountOne64Only = built;
            } else if (countNode == st.countOneStack1) {
                st.itemTooltipCountOne1Only = built;
            } else if (countNode == st.countOneStack16) {
                st.itemTooltipCountOne16Only = built;
            }
            return built;
        }

        ArrayList<TooltipNode> children = new ArrayList<>(5);
        if (hasQuality) {
            TooltipNode q = TooltipUtils.getQualityTooltip(quality).build();
            if (q != st.emptyNode && !q.isEmpty(true)) {
                children.add(q);
            }
        }
        if (hasChance) {
            TooltipNode ch = TooltipUtils.getChanceTooltip(chance).build();
            if (ch != st.emptyNode && !ch.isEmpty(true)) {
                children.add(ch);
            }
        }
        if (hasCount) {
            children.add(countNode);
        }
        if (hasCond) {
            children.add(condNode);
        }
        if (hasFunc) {
            children.add(funcNode);
        }
        if (children.isEmpty()) {
            return st.emptyNode;
        }
        return TooltipNode.getOrCreate(st.palette, null, null, null, null, null, TooltipNode.FLAG_ARRAY, children);
    }

    @NotNull
    public static TooltipNode buildEmptyOrDynamicTooltipNode(
            IServerUtils utils,
            boolean isDynamic,
            int quality,
            LootCount chance,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions
    ) {
        PaletteState st = state();
        TooltipNode header = isDynamic ? getGroupDynamicNode(st) : getGroupEmptyNode(st);
        boolean hasQuality = quality != 0;
        boolean hasChance = !(chance.value() instanceof NumberExpr.Const c && c.value() > 0.9999999);
        TooltipNode condNode = conditions.isEmpty() ? null : getConditionsSectionNode(utils, conditions);
        TooltipNode funcNode = functions.isEmpty() ? null : getFunctionsSectionNode(utils, functions);

        boolean hasCond = condNode != null && condNode != st.emptyNode && !condNode.isEmpty(true);
        boolean hasFunc = funcNode != null && funcNode != st.emptyNode && !funcNode.isEmpty(true);
        if (!hasQuality && !hasChance && !hasCond && !hasFunc) {
            return TooltipNode.getOrCreate(
                    st.palette, null, null, null, null, null, TooltipNode.FLAG_ARRAY, Collections.singletonList(header)
            );
        }

        ArrayList<TooltipNode> children = new ArrayList<>(5);
        children.add(header);
        if (hasQuality) {
            TooltipNode q = TooltipUtils.getQualityTooltip(quality).build();
            if (q != st.emptyNode && !q.isEmpty(true)) {
                children.add(q);
            }
        }
        if (hasChance) {
            TooltipNode ch = TooltipUtils.getChanceTooltip(chance).build();
            if (ch != st.emptyNode && !ch.isEmpty(true)) {
                children.add(ch);
            }
        }
        if (hasCond) {
            children.add(condNode);
        }
        if (hasFunc) {
            children.add(funcNode);
        }
        return TooltipNode.getOrCreate(st.palette, null, null, null, null, null, TooltipNode.FLAG_ARRAY, children);
    }

    @NotNull
    private static TooltipNode getGroupEmptyNode(PaletteState st) {
        TooltipNode node = st.groupEmpty;
        if (node == null) {
            node = TooltipBuilder.keyOnly(Lang.Group.EMPTY).build();
            st.groupEmpty = node;
        }
        return node;
    }

    @NotNull
    private static TooltipNode getGroupDynamicNode(PaletteState st) {
        TooltipNode node = st.groupDynamic;
        if (node == null) {
            node = TooltipBuilder.keyOnly(Lang.Group.DYNAMIC).build();
            st.groupDynamic = node;
        }
        return node;
    }

    @NotNull
    private static TooltipNode getCountNode(PaletteState st, LootCount count, @Nullable NumberInterval limit) {
        if (count.conditions().isEmpty()
                && count.value() instanceof NumberExpr.Const c
                && c.value() == 1.0
                && limit != null
                && limit.lo() == 0.0
                && limit.loClosed()) {
            double hi = limit.hi();
            if (Double.isInfinite(hi) && !limit.hiClosed()) {
                TooltipNode cached = st.countOneNonNeg;
                if (cached == null) {
                    cached = TooltipUtils.getCountTooltip(count, limit).build();
                    st.countOneNonNeg = cached;
                }
                return cached;
            }
            if (hi == 64.0 && limit.hiClosed()) {
                TooltipNode cached = st.countOneStack64;
                if (cached == null) {
                    cached = TooltipUtils.getCountTooltip(count, limit).build();
                    st.countOneStack64 = cached;
                }
                return cached;
            }
            if (hi == 1.0 && limit.hiClosed()) {
                TooltipNode cached = st.countOneStack1;
                if (cached == null) {
                    cached = TooltipUtils.getCountTooltip(count, limit).build();
                    st.countOneStack1 = cached;
                }
                return cached;
            }
            if (hi == 16.0 && limit.hiClosed()) {
                TooltipNode cached = st.countOneStack16;
                if (cached == null) {
                    cached = TooltipUtils.getCountTooltip(count, limit).build();
                    st.countOneStack16 = cached;
                }
                return cached;
            }
        }
        return TooltipUtils.getCountTooltip(count, limit).build();
    }

    @NotNull
    private static TooltipNode buildConditionListNode(
            IServerUtils utils,
            PaletteState st,
            List<LootItemCondition> conditions,
            int size
    ) {
        if (size == 1) {
            TooltipNode single = getSingleConditionNode(utils, st, conditions.get(0));
            if (single == st.emptyNode || single.isEmpty(true)) {
                return st.emptyNode;
            }
            return TooltipNode.getOrCreate(st.palette, null, null, null, null, null, (short) 0, Collections.singletonList(single));
        }
        ArrayList<TooltipNode> children = new ArrayList<>(size);
        for (int i = 0; i < size; ++i) {
            TooltipNode elem = asElementNode(getSingleConditionNode(utils, st, conditions.get(i)), size);
            if (elem != st.emptyNode && !elem.isEmpty(true)) {
                children.add(elem);
            }
        }
        if (children.isEmpty()) {
            return st.emptyNode;
        }
        return TooltipNode.getOrCreate(st.palette, null, null, null, null, null, (short) 0, children);
    }

    @NotNull
    private static TooltipNode buildFunctionListNode(
            IServerUtils utils,
            PaletteState st,
            List<LootItemFunction> functions,
            int size
    ) {
        if (size == 1) {
            TooltipNode single = getSingleFunctionNode(utils, st, functions.get(0));
            if (single == st.emptyNode || single.isEmpty(true)) {
                return st.emptyNode;
            }
            return TooltipNode.getOrCreate(st.palette, null, null, null, null, null, (short) 0, Collections.singletonList(single));
        }
        ArrayList<TooltipNode> children = new ArrayList<>(size);
        for (int i = 0; i < size; ++i) {
            TooltipNode elem = asElementNode(getSingleFunctionNode(utils, st, functions.get(i)), size);
            if (elem != st.emptyNode && !elem.isEmpty(true)) {
                children.add(elem);
            }
        }
        if (children.isEmpty()) {
            return st.emptyNode;
        }
        return TooltipNode.getOrCreate(st.palette, null, null, null, null, null, (short) 0, children);
    }

    @NotNull
    private static TooltipNode getSingleConditionNode(IServerUtils utils, PaletteState st, @Nullable LootItemCondition condition) {
        if (condition == null) {
            return st.emptyNode;
        }
        TooltipNode cached = st.condNodeCache.get(condition);
        if (cached != null) {
            return cached;
        }
        TooltipNode built = utils.getValueTooltip(utils, condition).build();
        if (st.condNodeCache.size() < MAX_NODE_CACHE) {
            st.condNodeCache.put(condition, built);
        }
        return built;
    }

    @NotNull
    private static TooltipNode getSingleFunctionNode(IServerUtils utils, PaletteState st, @Nullable LootItemFunction function) {
        if (function == null) {
            return st.emptyNode;
        }
        TooltipNode cached = st.funcNodeCache.get(function);
        if (cached != null) {
            return cached;
        }
        TooltipNode built = utils.getValueTooltip(utils, function).build();
        if (st.funcNodeCache.size() < MAX_NODE_CACHE) {
            st.funcNodeCache.put(function, built);
        }
        return built;
    }

    @NotNull
    private static TooltipNode asElementNode(TooltipNode node, int size) {
        if (size > 1 && !node.hasKey() && node.lineSpan() > 1) {
            return TooltipBuilder.branch(b -> b.add(node)).build(CoreLang.Utils.ENTRY);
        }
        return node;
    }

    @NotNull
    private static TooltipNode wrapSection(PaletteState st, TooltipNode content, boolean isCondition) {
        if (content == st.emptyNode || content.isBlank(true)) {
            return st.emptyNode;
        }
        boolean advancedOnly = content.isBlank(false);
        TooltipNode delimiter = getDelimiterNode(st, isCondition, advancedOnly);
        return TooltipNode.getOrCreate(st.palette, null, null, null, null, null, TooltipNode.FLAG_ARRAY, List.of(delimiter, content));
    }

    @NotNull
    private static TooltipNode getDelimiterNode(PaletteState st, boolean isCondition, boolean advancedOnly) {
        if (isCondition) {
            if (advancedOnly) {
                TooltipNode n = st.delimCondAdv;
                if (n == null) {
                    n = TooltipBuilder.keyOnly(Lang.Utils.DELIMITER_CONDITIONS).isAdvancedTooltip().build();
                    st.delimCondAdv = n;
                }
                return n;
            }
            TooltipNode n = st.delimCondNormal;
            if (n == null) {
                n = TooltipBuilder.keyOnly(Lang.Utils.DELIMITER_CONDITIONS).build();
                st.delimCondNormal = n;
            }
            return n;
        }
        if (advancedOnly) {
            TooltipNode n = st.delimFuncAdv;
            if (n == null) {
                n = TooltipBuilder.keyOnly(Lang.Utils.DELIMITER_FUNCTIONS).isAdvancedTooltip().build();
                st.delimFuncAdv = n;
            }
            return n;
        }
        TooltipNode n = st.delimFuncNormal;
        if (n == null) {
            n = TooltipBuilder.keyOnly(Lang.Utils.DELIMITER_FUNCTIONS).build();
            st.delimFuncNormal = n;
        }
        return n;
    }

    private static final class PaletteState {
        final TooltipNodePalette palette;
        final TooltipNode emptyNode;
        final IdentityHashMap<LootItemCondition, TooltipNode> condNodeCache = new IdentityHashMap<>(2048);
        final IdentityHashMap<LootItemFunction, TooltipNode> funcNodeCache = new IdentityHashMap<>(2048);
        final IdentityHashMap<List<LootItemCondition>, TooltipNode> condSectionCache = new IdentityHashMap<>(2048);
        final IdentityHashMap<List<LootItemFunction>, TooltipNode> funcSectionCache = new IdentityHashMap<>(2048);
        @Nullable TooltipNode groupAll;
        @Nullable TooltipNode groupAlternatives;
        @Nullable TooltipNode groupSequence;
        @Nullable TooltipNode groupEmpty;
        @Nullable TooltipNode groupDynamic;
        @Nullable TooltipNode poolRollsOne;
        @Nullable TooltipNode countOneNonNeg;
        @Nullable TooltipNode countOneStack64;
        @Nullable TooltipNode countOneStack16;
        @Nullable TooltipNode countOneStack1;
        @Nullable TooltipNode itemTooltipCountOneOnly;
        @Nullable TooltipNode itemTooltipCountOne64Only;
        @Nullable TooltipNode itemTooltipCountOne16Only;
        @Nullable TooltipNode itemTooltipCountOne1Only;
        @Nullable TooltipNode delimCondNormal;
        @Nullable TooltipNode delimCondAdv;
        @Nullable TooltipNode delimFuncNormal;
        @Nullable TooltipNode delimFuncAdv;

        PaletteState(TooltipNodePalette palette) {
            this.palette = palette;
            this.emptyNode = TooltipNode.getOrCreate(palette, null, null, null, null, null, TooltipNode.FLAG_EMPTY, Collections.emptyList());
        }
    }
}
