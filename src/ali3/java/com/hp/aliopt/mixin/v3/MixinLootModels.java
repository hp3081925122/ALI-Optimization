package com.hp.aliopt.mixin.v3;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.CompositeEntryBaseAccessor;
import com.hp.aliopt.mixin.accessor.LootPoolAccessor;
import com.hp.aliopt.mixin.accessor.LootPoolEntryAccessor;
import com.hp.aliopt.mixin.accessor.LootPoolSingletonAccessor;
import com.hp.aliopt.mixin.accessor.LootTableAccessor;
import com.hp.aliopt.opt.Ali3LootApi;
import com.hp.aliopt.opt.ModelTooltips;
import com.hp.aliopt.opt.ParseOptHelper;
import com.mojang.datafixers.util.Either;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.api.NumberInterval;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.ali.api.IDataNode;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.api.LootCount;
import com.yanny.ali.api.LootModel;
import com.yanny.ali.api.Prob;
import com.yanny.ali.plugin.common.NodeUtils;
import com.yanny.ali.plugin.common.nodes.EmptyNode;
import com.yanny.ali.plugin.common.nodes.ItemNode;
import com.yanny.ali.plugin.common.nodes.LootPoolNode;
import com.yanny.ali.plugin.common.nodes.LootTableNode;
import com.yanny.ali.plugin.server.TooltipUtils;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.CompositeEntryBase;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/** 构造上游原生模型，复用原版的概率求解器、子表递归保护和修改器应用顺序。 */
@Mixin(value = NodeUtils.class, remap = false)
public abstract class MixinLootModels {
    @Unique private static final LootCount ALIOPT_ONE = LootCount.of(NumberExpr.constant(1));
    @Unique private static final NumberInterval ALIOPT_LIMIT_1 = NumberInterval.closed(0, 1);
    @Unique private static final NumberInterval ALIOPT_LIMIT_16 = NumberInterval.closed(0, 16);
    @Unique private static final NumberInterval ALIOPT_LIMIT_64 = NumberInterval.closed(0, 64);

    @Unique
    private static <T> List<T> aliopt$concat(List<T> first, List<T> second) {
        if (first.isEmpty()) {
            return second;
        }
        if (second.isEmpty()) {
            return first;
        }
        ArrayList<T> result = new ArrayList<>(first.size() + second.size());
        result.addAll(first);
        result.addAll(second);
        return result;
    }

    @Inject(method = "getTableModel", at = @At("HEAD"), cancellable = true)
    private static void aliopt$table(IServerUtils utils, LootTable table, List<LootItemFunction> functions,
                                     List<LootItemCondition> conditions, CallbackInfoReturnable<LootModel.Table> cir) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        LootTableAccessor access = (LootTableAccessor) (Object) table;
        List<LootItemFunction> all = aliopt$concat(Arrays.asList(access.aliopt$getFunctions()), functions);
        List<LootPool> pools = utils.getLootPools(table);
        ArrayList<LootModel.Pool> entries = new ArrayList<>(pools.size());
        for (LootPool pool : pools) {
            entries.add(NodeUtils.getPoolModel(utils, pool, all, conditions));
        }
        cir.setReturnValue(new LootModel.Table(entries, children -> new LootTableNode(children, ModelTooltips.table())));
    }

    @Inject(method = "getPoolModel", at = @At("HEAD"), cancellable = true)
    private static void aliopt$pool(IServerUtils utils, LootPool pool, List<LootItemFunction> functions,
                                    List<LootItemCondition> conditions, CallbackInfoReturnable<LootModel.Pool> cir) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        LootPoolAccessor access = (LootPoolAccessor) (Object) pool;
        List<LootItemFunction> allFunctions = aliopt$concat(Arrays.asList(access.aliopt$getFunctions()), functions);
        List<LootItemCondition> own = Arrays.asList(access.aliopt$getConditions());
        List<LootItemCondition> allConditions = aliopt$concat(conditions, own);
        var entries = access.aliopt$getEntries();
        ArrayList<LootModel> models = new ArrayList<>(entries.length);
        for (LootPoolEntryContainer child : entries) {
            models.add(utils.expandEntry(utils, child, allFunctions, allConditions));
        }
        ArrayList<TooltipNode> rollConditions = new ArrayList<>(0);
        NumberExpr rollValue = TooltipUtils.rolls(utils, access.aliopt$getRolls(), access.aliopt$getBonusRolls(), rollConditions);
        LootCount rolls = rollConditions.isEmpty() && rollValue instanceof NumberExpr.Const c && c.value() == 1
                ? ALIOPT_ONE : new LootCount(rollValue, rollConditions);
        cir.setReturnValue(new LootModel.Pool(NodeUtils.getProbability(utils, own), rolls, models,
                children -> new LootPoolNode(children, ModelTooltips.pool(rolls))));
    }

    @Inject(method = "getProbability", at = @At("HEAD"), cancellable = true)
    private static void aliopt$probability(IServerUtils utils, List<LootItemCondition> conditions, CallbackInfoReturnable<Prob> cir) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        if (conditions.isEmpty()) {
            cir.setReturnValue(Prob.ALWAYS);
            return;
        }
        ArrayList<Prob> terms = new ArrayList<>(conditions.size());
        for (LootItemCondition condition : conditions) {
            terms.add(utils.getConditionProbability(utils, condition));
        }
        cir.setReturnValue(Prob.and(terms));
    }

    @Inject(method = "getCompositeModel", at = @At("HEAD"), cancellable = true)
    private static void aliopt$composite(IServerUtils utils, CompositeEntryBase entry, LootModel.Mode mode,
                                         List<LootItemFunction> functions, List<LootItemCondition> conditions,
                                         Function<List<IDataNode>, IDataNode> factory, CallbackInfoReturnable<LootModel> cir) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        List<LootItemCondition> all = NodeUtils.getAllConditions(entry, conditions);
        var entries = ((CompositeEntryBaseAccessor) (Object) entry).aliopt$getChildren();
        ArrayList<LootModel> children = new ArrayList<>(entries.length);
        for (LootPoolEntryContainer child : entries) {
            children.add(utils.expandEntry(utils, child, functions, all));
        }
        cir.setReturnValue(new LootModel.Composite(mode, NodeUtils.getProbability(utils, Arrays.asList(((LootPoolEntryAccessor) (Object) entry).aliopt$getConditions())), children, factory));
    }

    @Inject(method = "getCount(Lcom/yanny/ali/api/IServerUtils;Lcom/mojang/datafixers/util/Either;Lcom/yanny/aci/api/NumberExpr;Ljava/util/List;)Lcom/yanny/ali/api/LootCount;",
            at = @At("HEAD"), cancellable = true)
    private static void aliopt$count(IServerUtils utils, @Nullable Either<ItemStack, TagKey<? extends ItemLike>> item,
                                     NumberExpr base, List<LootItemFunction> functions, CallbackInfoReturnable<LootCount> cir) {
        if (AlioptConfig.enableParseAndEncodeOpt() && functions.isEmpty() && base instanceof NumberExpr.Const c) {
            cir.setReturnValue(c.value() == 1.0 ? ALIOPT_ONE : LootCount.of(base));
        }
    }

    @Inject(method = "getCountLimit(Lcom/mojang/datafixers/util/Either;)Lcom/yanny/aci/api/NumberInterval;",
            at = @At("HEAD"), cancellable = true)
    private static void aliopt$limit(Either<ItemStack, TagKey<? extends ItemLike>> item, CallbackInfoReturnable<NumberInterval> cir) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        ItemStack stack = item.left().orElse(null);
        int max = stack != null ? (stack.isEmpty() ? 0 : stack.getMaxStackSize())
                : ParseOptHelper.getTagMaxStackSize(item.right().orElseThrow());
        cir.setReturnValue(switch (max) {
            case 0 -> null;
            case 1 -> ALIOPT_LIMIT_1;
            case 16 -> ALIOPT_LIMIT_16;
            case 64 -> ALIOPT_LIMIT_64;
            default -> NumberInterval.closed(0, max);
        });
    }

    @Inject(method = "getItemModel(Lcom/yanny/ali/api/IServerUtils;Lnet/minecraft/world/level/storage/loot/entries/LootPoolSingletonContainer;ILjava/util/function/Function;Ljava/util/List;Ljava/util/List;)Lcom/yanny/ali/api/LootModel;",
            at = @At("HEAD"), cancellable = true)
    private static void aliopt$item(IServerUtils utils, LootPoolSingletonContainer entry, int multiplicity,
                                     Function<List<LootItemFunction>, Either<ItemStack, TagKey<? extends ItemLike>>> getter,
                                     List<LootItemFunction> functions, List<LootItemCondition> conditions,
                                     CallbackInfoReturnable<LootModel> cir) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        List<LootItemCondition> allConditions = NodeUtils.getAllConditions(entry, conditions);
        List<LootItemFunction> allFunctions = NodeUtils.getAllFunctions(entry, functions);
        Either<ItemStack, TagKey<? extends ItemLike>> item = getter.apply(allFunctions);
        LootCount count = NodeUtils.getCount(utils, item, allFunctions);
        boolean empty = item.left().isPresent() && item.left().get().isEmpty();
        int quality = ((LootPoolSingletonAccessor) (Object) entry).aliopt$getQuality();
        cir.setReturnValue(new LootModel.Leaf(NodeUtils.getProbability(utils, Arrays.asList(((LootPoolEntryAccessor) (Object) entry).aliopt$getConditions())), NodeUtils.getWeight(entry),
                multiplicity, item, empty ? null : count, (Ali3LootApi.DirectItemFactory) chance -> {
                    TooltipNode tooltip = ModelTooltips.item(utils, quality, chance, count, allFunctions, allConditions);
                    float probability = NodeUtils.toFloat(chance.chance().value());
                    return empty ? new EmptyNode(probability, tooltip)
                            : new ItemNode(probability, count.value(), item, tooltip, allFunctions, allConditions);
                }));
    }
}
