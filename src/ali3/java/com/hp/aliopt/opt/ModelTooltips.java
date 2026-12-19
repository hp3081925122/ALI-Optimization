package com.hp.aliopt.opt;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.tooltip.TooltipBuilder;
import com.yanny.aci.tooltip.TooltipContext;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.aci.tooltip.TooltipNodePalette;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.api.LootChance;
import com.yanny.ali.api.LootCount;
import com.yanny.ali.language.Lang;
import com.yanny.ali.plugin.server.GenericTooltipUtils;
import com.yanny.ali.plugin.server.TooltipUtils;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

import java.util.IdentityHashMap;
import java.util.List;

/** 模型展开和节点构造可能处于不同线程。只在本线程、本次调色板内复用已经构建的提示节点。 */
public final class ModelTooltips {
    private static final ThreadLocal<ModelTooltips> CURRENT = new ThreadLocal<>();
    private static final int MAX_SECTIONS = 16384;
    private final TooltipNodePalette palette;
    private final IdentityHashMap<Object, TooltipNode> functions = new IdentityHashMap<>();
    private final IdentityHashMap<Object, TooltipNode> conditions = new IdentityHashMap<>();
    private TooltipNode table;
    private TooltipNode rollOne;
    private TooltipNode countOne;
    private TooltipNode single;

    private ModelTooltips(TooltipNodePalette palette) {
        this.palette = palette;
    }

    public static void clear() {
        CURRENT.remove();
    }

    private static ModelTooltips current() {
        TooltipNodePalette palette = TooltipContext.getPalette();
        ModelTooltips state = CURRENT.get();
        if (state == null || state.palette != palette) {
            state = new ModelTooltips(palette);
            CURRENT.set(state);
        }
        return state;
    }

    public static TooltipNode table() {
        if (!AlioptConfig.enableTooltipBuilderOpt()) {
            return TooltipUtils.getLootTableTooltip().build();
        }
        ModelTooltips state = current();
        if (state.table == null) {
            state.table = TooltipUtils.getLootTableTooltip().build();
        }
        return state.table;
    }

    private static boolean plainOne(LootCount count) {
        return count.value() instanceof NumberExpr.Const c && c.value() == 1.0
                && count.conditions().isEmpty() && !count.tabulated();
    }

    public static TooltipNode pool(LootCount rolls) {
        if (!AlioptConfig.enableTooltipBuilderOpt() || !plainOne(rolls)) {
            return TooltipUtils.getLootPoolTooltip(rolls).build();
        }
        ModelTooltips state = current();
        if (state.rollOne == null) {
            state.rollOne = TooltipUtils.getLootPoolTooltip(rolls).build();
        }
        return state.rollOne;
    }

    private TooltipNode count(LootCount count) {
        if (!plainOne(count)) {
            return TooltipUtils.getCountTooltip(count).build();
        }
        if (this.countOne == null) {
            this.countOne = TooltipUtils.getCountTooltip(count).build();
        }
        return this.countOne;
    }

    private static TooltipBuilder percent(LootCount count, Lang.Description key) {
        TooltipBuilder builder = TooltipBuilder.percent(count.value());
        for (TooltipNode child : count.conditions()) {
            builder.add(child);
        }
        return (count.tabulated() ? builder.tabulated() : builder).key(key);
    }

    private void addSections(TooltipBuilder builder, IServerUtils utils, List<LootItemFunction> funcs, List<LootItemCondition> conds) {
        if (!conds.isEmpty()) {
            Object key = conds.size() == 1 ? conds.get(0) : conds;
            TooltipNode section = this.conditions.get(key);
            if (section == null) {
                section = GenericTooltipUtils.getConditionsSectionTooltip(utils, conds).build();
                if (this.conditions.size() < MAX_SECTIONS) {
                    this.conditions.put(key, section);
                }
            }
            builder.add(section);
        }
        if (!funcs.isEmpty()) {
            Object key = funcs.size() == 1 ? funcs.get(0) : funcs;
            TooltipNode section = this.functions.get(key);
            if (section == null) {
                section = GenericTooltipUtils.getFunctionsSectionTooltip(utils, funcs).build();
                if (this.functions.size() < MAX_SECTIONS) {
                    this.functions.put(key, section);
                }
            }
            builder.add(section);
        }
    }

    public static TooltipNode item(IServerUtils utils, int quality, LootChance chance, LootCount count,
                                   List<LootItemFunction> funcs, List<LootItemCondition> conds) {
        if (!AlioptConfig.enableTooltipBuilderOpt()) {
            return TooltipUtils.getTooltip(utils, quality, chance, count, funcs, conds).build();
        }
        ModelTooltips state = current();
        boolean simple = quality == 0 && chance.each() == null && chance.average() == null && chance.perRoll() == null
                && plainOne(chance.chance()) && plainOne(count) && funcs.isEmpty() && conds.isEmpty();
        if (simple && state.single != null) {
            return state.single;
        }
        TooltipNode result = TooltipBuilder.array(builder -> {
            if (quality != 0) {
                builder.add(TooltipUtils.getQualityTooltip(quality));
            }
            if (chance.each() != null) {
                builder.add(percent(chance.chance(), Lang.Description.CHANCE));
                builder.add(percent(chance.each(), Lang.Description.CHANCE_PER_ITEM));
            } else {
                builder.add(TooltipUtils.getChanceTooltip(chance.chance()));
            }
            if (chance.perRoll() != null) {
                builder.add(TooltipUtils.getPerRollTooltip(chance));
            }
            builder.add(state.count(count));
            if (chance.average() != null) {
                builder.add(TooltipUtils.getAverageTooltip(chance));
            }
            state.addSections(builder, utils, funcs, conds);
        }).build();
        if (simple) {
            state.single = result;
        }
        return result;
    }
}
