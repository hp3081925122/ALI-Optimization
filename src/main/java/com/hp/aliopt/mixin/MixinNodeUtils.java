package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.CompositeEntryBaseAccessor;
import com.hp.aliopt.mixin.accessor.LootItemAccessor;
import com.hp.aliopt.mixin.accessor.LootPoolAccessor;
import com.hp.aliopt.mixin.accessor.LootPoolEntryAccessor;
import com.hp.aliopt.mixin.accessor.LootPoolSingletonAccessor;
import com.hp.aliopt.mixin.accessor.LootTableAccessor;
import com.hp.aliopt.mixin.accessor.TagEntryAccessor;
import com.hp.aliopt.opt.NumberExprOptHelper;
import com.hp.aliopt.opt.ParseOptHelper;
import com.hp.aliopt.opt.TooltipSectionOptHelper;
import com.mojang.datafixers.util.Either;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.api.NumberFunctions;
import com.yanny.aci.api.NumberInterval;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.ali.api.IDataNode;
import com.yanny.ali.api.IOperation;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.configuration.AliConfig;
import com.yanny.ali.plugin.common.NodeUtils;
import com.yanny.ali.plugin.common.nodes.AlternativesNode;
import com.yanny.ali.plugin.common.nodes.DynamicNode;
import com.yanny.ali.plugin.common.nodes.EmptyNode;
import com.yanny.ali.plugin.common.nodes.GroupNode;
import com.yanny.ali.plugin.common.nodes.ItemNode;
import com.yanny.ali.plugin.common.nodes.LootPoolNode;
import com.yanny.ali.plugin.common.nodes.LootTableNode;
import com.yanny.ali.plugin.common.nodes.SequenceNode;
import com.yanny.ali.plugin.server.LootCount;
import com.yanny.ali.plugin.server.TooltipUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.AlternativesEntry;
import net.minecraft.world.level.storage.loot.entries.DynamicLoot;
import net.minecraft.world.level.storage.loot.entries.EmptyLootItem;
import net.minecraft.world.level.storage.loot.entries.EntryGroup;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.entries.SequentialEntry;
import net.minecraft.world.level.storage.loot.entries.TagEntry;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * 优化 NodeUtils 服务端解析与客户端解码高频热路径：
 * 1. resolveItems 消除单物品 List.of + ArrayList 二次包装，并复用标签展开缓存。
 * 2. hasPredicates 以空表早退 + HashSet O(1) 查询替代 Stream.flatMap + List.contains 线性扫描。
 * 3. getAllConditions / getAllFunctions 消除每次条目的 Stream.concat(stream, Arrays.stream)。
 * 4. toFloat / getChance / getCount 为常见常量与空列表场景提供零分配快速通道。
 */
@Mixin(value = NodeUtils.class, remap = false)
public abstract class MixinNodeUtils {
    @Shadow
    private static NumberExpr replaceWeight(NumberExpr sumWeight, NumberExpr weight, NumberExpr replacement) {
        throw new AssertionError();
    }

    @Inject(
            method = "getItemNode(Lcom/yanny/ali/api/IServerUtils;Lnet/minecraft/world/level/storage/loot/entries/LootItem;Lcom/yanny/aci/api/NumberExpr;Lcom/yanny/aci/api/NumberExpr;Ljava/util/List;Ljava/util/List;Ljava/util/List;)Lcom/yanny/ali/api/IDataNode;",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void aliopt$fastGetLootItemNode(
            IServerUtils utils,
            LootItem entry,
            NumberExpr rawChance,
            NumberExpr sumWeight,
            List<TooltipNode> chanceConditions,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<IDataNode> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        List<LootItemCondition> allConditions = NodeUtils.getAllConditions(entry, conditions);
        List<LootItemFunction> allFunctions = NodeUtils.getAllFunctions(entry, functions);
        LootCount chance = NodeUtils.getChance(utils, entry, rawChance, sumWeight, chanceConditions);
        ItemStack defaultStack = ((LootItemAccessor) (Object) entry).aliopt$getItem().getDefaultInstance();
        ItemStack stack = allFunctions.isEmpty() ? defaultStack : TooltipUtils.getItemStack(utils, defaultStack, allFunctions);
        LootCount count = allFunctions.isEmpty() ? TooltipSectionOptHelper.COUNT_ONE : NodeUtils.getCount(utils, allFunctions);
        LootCount effectiveChance = allConditions.isEmpty() ? chance : NodeUtils.getChance(utils, allConditions, chance);
        NumberInterval countLimit = stack.isEmpty() ? null : TooltipSectionOptHelper.closedStackInterval(stack.getMaxStackSize());
        int quality = ((LootPoolSingletonAccessor) (Object) entry).aliopt$getQuality();
        TooltipNode tooltip = TooltipSectionOptHelper.buildItemTooltipNode(
                utils, quality, effectiveChance, count, countLimit, allFunctions, allConditions
        );
        float chanceFloat = NodeUtils.toFloat(chance.value());
        if (stack.isEmpty()) {
            cir.setReturnValue(new EmptyNode(chanceFloat, tooltip));
        } else {
            cir.setReturnValue(new ItemNode(chanceFloat, count.value(), stack, tooltip, allFunctions, allConditions));
        }
    }

    @Inject(
            method = "getTagNode(Lcom/yanny/ali/api/IServerUtils;Lnet/minecraft/world/level/storage/loot/entries/TagEntry;Lcom/yanny/aci/api/NumberExpr;Lcom/yanny/aci/api/NumberExpr;Ljava/util/List;Ljava/util/List;Ljava/util/List;)Lcom/yanny/ali/api/IDataNode;",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void aliopt$fastGetTagNode(
            IServerUtils utils,
            TagEntry entry,
            NumberExpr rawChance,
            NumberExpr sumWeight,
            List<TooltipNode> chanceConditions,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<IDataNode> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        List<LootItemCondition> allConditions = NodeUtils.getAllConditions(entry, conditions);
        List<LootItemFunction> allFunctions = NodeUtils.getAllFunctions(entry, functions);
        LootCount chance = NodeUtils.getChance(utils, entry, rawChance, sumWeight, chanceConditions);
        TagKey<Item> tag = ((TagEntryAccessor) (Object) entry).aliopt$getTag();
        LootCount count = allFunctions.isEmpty() ? TooltipSectionOptHelper.COUNT_ONE : NodeUtils.getCount(utils, allFunctions);
        LootCount effectiveChance = allConditions.isEmpty() ? chance : NodeUtils.getChance(utils, allConditions, chance);
        int maxStack = ParseOptHelper.getTagMaxStackSize(tag);
        NumberInterval countLimit = maxStack > 0 ? TooltipSectionOptHelper.closedStackInterval(maxStack) : null;
        int quality = ((LootPoolSingletonAccessor) (Object) entry).aliopt$getQuality();
        TooltipNode tooltip = TooltipSectionOptHelper.buildItemTooltipNode(
                utils, quality, effectiveChance, count, countLimit, allFunctions, allConditions
        );
        cir.setReturnValue(new ItemNode(NodeUtils.toFloat(chance.value()), count.value(), tag, tooltip, allFunctions, allConditions));
    }

    @Inject(
            method = "getItemNode(Lcom/yanny/ali/api/IServerUtils;Lnet/minecraft/world/level/storage/loot/entries/LootPoolSingletonContainer;Ljava/util/function/Function;Lcom/yanny/aci/api/NumberExpr;Lcom/yanny/aci/api/NumberExpr;Ljava/util/List;Ljava/util/List;Ljava/util/List;)Lcom/yanny/ali/api/IDataNode;",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void aliopt$fastGetGenericItemNode(
            IServerUtils utils,
            LootPoolSingletonContainer entry,
            Function<List<LootItemFunction>, Either<ItemStack, TagKey<? extends ItemLike>>> itemGetter,
            NumberExpr rawChance,
            NumberExpr sumWeight,
            List<TooltipNode> chanceConditions,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<IDataNode> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        List<LootItemCondition> allConditions = NodeUtils.getAllConditions(entry, conditions);
        List<LootItemFunction> allFunctions = NodeUtils.getAllFunctions(entry, functions);
        LootCount chance = NodeUtils.getChance(utils, entry, rawChance, sumWeight, chanceConditions);
        Either<ItemStack, TagKey<? extends ItemLike>> either = itemGetter.apply(allFunctions);
        LootCount count = allFunctions.isEmpty() ? TooltipSectionOptHelper.COUNT_ONE : NodeUtils.getCount(utils, allFunctions);
        LootCount effectiveChance = allConditions.isEmpty() ? chance : NodeUtils.getChance(utils, allConditions, chance);
        NumberInterval countLimit = NodeUtils.getCountLimit(either);
        int quality = ((LootPoolSingletonAccessor) (Object) entry).aliopt$getQuality();
        TooltipNode tooltip = TooltipSectionOptHelper.buildItemTooltipNode(
                utils, quality, effectiveChance, count, countLimit, allFunctions, allConditions
        );
        float chanceFloat = NodeUtils.toFloat(chance.value());
        Optional<ItemStack> left = either.left();
        if (left.isPresent() && left.get().isEmpty()) {
            cir.setReturnValue(new EmptyNode(chanceFloat, tooltip));
        } else {
            cir.setReturnValue(new ItemNode(chanceFloat, count.value(), either, tooltip, allFunctions, allConditions));
        }
    }

    @Inject(method = "getAlternativesNode", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetAlternativesNode(
            IServerUtils utils,
            AlternativesEntry entry,
            NumberExpr rawChance,
            NumberExpr sumWeight,
            List<TooltipNode> chanceConditions,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<AlternativesNode> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        List<LootItemCondition> allConditions = NodeUtils.getAllConditions(entry, conditions);
        NumberExpr weight = utils.getEntryWeight(utils, entry, new ArrayList<>(0));
        LootPoolEntryContainer[] rawChildren = ((CompositeEntryBaseAccessor) (Object) entry).aliopt$getChildren();
        int size = rawChildren.length;
        List<IDataNode> children;
        if (size == 0) {
            children = Collections.emptyList();
        } else {
            ArrayList<IDataNode> out = new ArrayList<>(size);
            for (int i = 0; i < size; ++i) {
                LootPoolEntryContainer c = rawChildren[i];
                ArrayList<TooltipNode> childConditions = chanceConditions.isEmpty() ? new ArrayList<>(0) : new ArrayList<>(chanceConditions);
                NumberExpr childSum = replaceWeight(sumWeight, weight, utils.getEntryWeight(utils, c, childConditions));
                List<TooltipNode> shared = childConditions.isEmpty() ? Collections.emptyList() : List.copyOf(childConditions);
                out.add(utils.getEntryFactory(utils, c).create(utils, c, rawChance, childSum, shared, functions, allConditions));
            }
            children = out;
        }
        cir.setReturnValue(new AlternativesNode(children, TooltipSectionOptHelper.getGroupAlternativesNode()));
    }

    @Inject(method = "getEmptyNode", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetEmptyNode(
            IServerUtils utils,
            EmptyLootItem entry,
            NumberExpr rawChance,
            NumberExpr sumWeight,
            List<TooltipNode> chanceConditions,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<EmptyNode> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        List<LootItemFunction> allFunctions = NodeUtils.getAllFunctions(entry, functions);
        List<LootItemCondition> allConditions = NodeUtils.getAllConditions(entry, conditions);
        LootCount chance = NodeUtils.getChance(utils, entry, rawChance, sumWeight, chanceConditions);
        LootCount effectiveChance = allConditions.isEmpty() ? chance : NodeUtils.getChance(utils, allConditions, chance);
        int quality = ((LootPoolSingletonAccessor) (Object) entry).aliopt$getQuality();
        TooltipNode tooltip = TooltipSectionOptHelper.buildEmptyOrDynamicTooltipNode(
                utils, false, quality, effectiveChance, allFunctions, allConditions
        );
        cir.setReturnValue(new EmptyNode(NodeUtils.toFloat(chance.value()), tooltip));
    }

    @Inject(method = "getDynamicNode", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetDynamicNode(
            IServerUtils utils,
            DynamicLoot entry,
            NumberExpr rawChance,
            NumberExpr sumWeight,
            List<TooltipNode> chanceConditions,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<DynamicNode> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        List<LootItemFunction> allFunctions = NodeUtils.getAllFunctions(entry, functions);
        List<LootItemCondition> allConditions = NodeUtils.getAllConditions(entry, conditions);
        LootCount chance = NodeUtils.getChance(utils, entry, rawChance, sumWeight, chanceConditions);
        int quality = ((LootPoolSingletonAccessor) (Object) entry).aliopt$getQuality();
        TooltipNode tooltip = TooltipSectionOptHelper.buildEmptyOrDynamicTooltipNode(
                utils, true, quality, chance, allFunctions, allConditions
        );
        cir.setReturnValue(new DynamicNode(NodeUtils.toFloat(chance.value()), tooltip));
    }

    @Inject(method = "getGroupNode", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetGroupNode(
            IServerUtils utils,
            EntryGroup entry,
            NumberExpr rawChance,
            NumberExpr sumWeight,
            List<TooltipNode> chanceConditions,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<GroupNode> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        List<LootItemCondition> allConditions = NodeUtils.getAllConditions(entry, conditions);
        List<IDataNode> children = NodeUtils.getChildren(
                utils, ((CompositeEntryBaseAccessor) (Object) entry).aliopt$getChildren(),
                rawChance, sumWeight, chanceConditions, functions, allConditions
        );
        cir.setReturnValue(new GroupNode(children, TooltipSectionOptHelper.getGroupAllNode()));
    }

    @Inject(method = "getSequenceNode", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetSequenceNode(
            IServerUtils utils,
            SequentialEntry entry,
            NumberExpr rawChance,
            NumberExpr sumWeight,
            List<TooltipNode> chanceConditions,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<SequenceNode> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        List<LootItemCondition> allConditions = NodeUtils.getAllConditions(entry, conditions);
        List<IDataNode> children = NodeUtils.getChildren(
                utils, ((CompositeEntryBaseAccessor) (Object) entry).aliopt$getChildren(),
                rawChance, sumWeight, chanceConditions, functions, allConditions
        );
        cir.setReturnValue(new SequenceNode(children, TooltipSectionOptHelper.getGroupSequenceNode()));
    }
    @Inject(method = "hasPredicates", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastHasPredicates(
            IServerUtils utils,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<Boolean> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        int size = conditions.size();
        if (size == 0) {
            cir.setReturnValue(false);
            return;
        }
        Set<ResourceLocation> ignored = ParseOptHelper.getIgnoredPredicateSet(
                ((AliConfig) utils.getConfiguration()).ignoredPredicateConditions
        );
        for (int i = 0; i < size; ++i) {
            List<LootItemCondition> unwrapped = utils.unwrapCondition(utils, conditions.get(i));
            for (int j = 0; j < unwrapped.size(); ++j) {
                ResourceLocation key = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(unwrapped.get(j).getType());
                if (!ignored.contains(key)) {
                    cir.setReturnValue(true);
                    return;
                }
            }
        }
        cir.setReturnValue(false);
    }

    @Inject(method = "resolveItems", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastResolveItems(
            Either<ItemStack, TagKey<? extends ItemLike>> item,
            CallbackInfoReturnable<List<ItemStack>> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        Optional<ItemStack> left = item.left();
        if (left.isPresent()) {
            ItemStack stack = left.get();
            if (stack.isEmpty()) {
                cir.setReturnValue(new ArrayList<>(0));
            } else {
                ArrayList<ItemStack> list = new ArrayList<>(1);
                list.add(stack);
                cir.setReturnValue(list);
            }
            return;
        }
        Optional<TagKey<? extends ItemLike>> right = item.right();
        if (right.isPresent()) {
            cir.setReturnValue(ParseOptHelper.resolveTagToStacks(right.get()));
        } else {
            cir.setReturnValue(new ArrayList<>(0));
        }
    }

    @Inject(method = "getAllConditions", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetAllConditions(
            LootPoolEntryContainer entry,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<List<LootItemCondition>> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        LootItemCondition[] own = ((LootPoolEntryAccessor) (Object) entry).aliopt$getConditions();
        if (conditions.isEmpty()) {
            cir.setReturnValue(own.length == 0 ? Collections.emptyList() : Arrays.asList(own));
            return;
        }
        if (own.length == 0) {
            cir.setReturnValue(conditions);
            return;
        }
        ArrayList<LootItemCondition> merged = new ArrayList<>(conditions.size() + own.length);
        merged.addAll(conditions);
        Collections.addAll(merged, own);
        cir.setReturnValue(merged);
    }

    @Inject(method = "getAllFunctions", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetAllFunctions(
            LootPoolSingletonContainer entry,
            List<LootItemFunction> functions,
            CallbackInfoReturnable<List<LootItemFunction>> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        LootItemFunction[] own = ((LootPoolSingletonAccessor) (Object) entry).aliopt$getFunctions();
        if (functions.isEmpty()) {
            cir.setReturnValue(own.length == 0 ? Collections.emptyList() : Arrays.asList(own));
            return;
        }
        if (own.length == 0) {
            cir.setReturnValue(functions);
            return;
        }
        ArrayList<LootItemFunction> merged = new ArrayList<>(functions.size() + own.length);
        merged.addAll(functions);
        Collections.addAll(merged, own);
        cir.setReturnValue(merged);
    }

    @Inject(method = "toFloat", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastToFloat(NumberExpr chance, CallbackInfoReturnable<Float> cir) {
        if (AlioptConfig.enableParseAndEncodeOpt() && chance instanceof NumberExpr.Const c) {
            cir.setReturnValue((float) c.value());
        }
    }

    @Inject(
            method = "getChance(Lcom/yanny/ali/api/IServerUtils;Lnet/minecraft/world/level/storage/loot/entries/LootPoolEntryContainer;Lcom/yanny/aci/api/NumberExpr;Lcom/yanny/aci/api/NumberExpr;Ljava/util/List;)Lcom/yanny/ali/plugin/server/LootCount;",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void aliopt$fastEntryChance(
            IServerUtils utils,
            LootPoolEntryContainer entry,
            NumberExpr rawChance,
            NumberExpr sumWeight,
            List<TooltipNode> chanceConditions,
            CallbackInfoReturnable<LootCount> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()
                || !chanceConditions.isEmpty()
                || !(sumWeight instanceof NumberExpr.Const sw)
                || !(rawChance instanceof NumberExpr.Const rc)) {
            return;
        }
        ArrayList<TooltipNode> weightConditions = new ArrayList<>(0);
        NumberExpr weight = utils.getEntryWeight(utils, entry, weightConditions);
        if (weight instanceof NumberExpr.Const wc && weightConditions.isEmpty()) {
            if (sw.value() == 0.0) {
                cir.setReturnValue(TooltipSectionOptHelper.CHANCE_ZERO);
            } else {
                double val = rc.value() * (wc.value() / sw.value());
                cir.setReturnValue(val == 1.0 ? TooltipSectionOptHelper.CHANCE_ONE : new LootCount(NumberExpr.constant(val), Collections.emptyList()));
            }
        }
    }

    @Inject(
            method = "getChance(Lcom/yanny/ali/api/IServerUtils;Ljava/util/List;Lcom/yanny/ali/plugin/server/LootCount;)Lcom/yanny/ali/plugin/server/LootCount;",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void aliopt$fastConditionChance(
            IServerUtils utils,
            List<LootItemCondition> conditions,
            LootCount rawChance,
            CallbackInfoReturnable<LootCount> cir
    ) {
        if (AlioptConfig.enableParseAndEncodeOpt() && conditions.isEmpty()) {
            cir.setReturnValue(rawChance);
        }
    }

    @Inject(
            method = "getCount(Lcom/yanny/ali/api/IServerUtils;Lcom/yanny/aci/api/NumberExpr;Ljava/util/List;)Lcom/yanny/ali/plugin/server/LootCount;",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void aliopt$fastCount(
            IServerUtils utils,
            NumberExpr baseCount,
            List<LootItemFunction> functions,
            CallbackInfoReturnable<LootCount> cir
    ) {
        if (AlioptConfig.enableParseAndEncodeOpt() && functions.isEmpty()) {
            if (baseCount instanceof NumberExpr.Const c && c.value() == 1.0) {
                cir.setReturnValue(TooltipSectionOptHelper.COUNT_ONE);
            } else {
                cir.setReturnValue(new LootCount(baseCount, Collections.emptyList()));
            }
        }
    }

    @Inject(method = "getTotalWeight", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetTotalWeight(
            IServerUtils utils,
            List<LootPoolEntryContainer> entries,
            List<TooltipNode> conditions,
            CallbackInfoReturnable<NumberExpr> cir
    ) {
        if (!AlioptConfig.enableNumberExprOpt()) {
            return;
        }
        int size = entries.size();
        if (size == 0) {
            cir.setReturnValue(NumberExpr.constant(0.0));
            return;
        }
        double constSum = 0.0;
        ArrayList<NumberExpr> terms = null;
        for (int i = 0; i < size; ++i) {
            NumberExpr w = utils.getEntryWeight(utils, entries.get(i), conditions);
            if (w instanceof NumberExpr.Const c) {
                constSum += c.value();
            } else {
                if (terms == null) {
                    terms = new ArrayList<>(size - i + 1);
                    if (constSum != 0.0) {
                        terms.add(NumberExpr.constant(constSum));
                        constSum = 0.0;
                    }
                }
                terms.add(w);
            }
        }
        if (terms == null) {
            cir.setReturnValue(NumberExpr.constant(constSum));
            return;
        }
        if (constSum != 0.0) {
            terms.add(NumberExpr.constant(constSum));
        }
        cir.setReturnValue(terms.size() == 1 ? terms.get(0) : NumberExpr.fn(NumberFunctions.ADD, terms));
    }

    @Inject(method = "firstCondition", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastFirstCondition(NumberExpr expr, CallbackInfoReturnable<Integer> cir) {
        if (AlioptConfig.enableNumberExprOpt()) {
            cir.setReturnValue(NumberExprOptHelper.firstCondition(expr));
        }
    }

    @Inject(method = "findWeight", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastFindWeight(NumberExpr sumWeight, NumberExpr weight, CallbackInfoReturnable<@Nullable NumberExpr> cir) {
        if (AlioptConfig.enableNumberExprOpt()) {
            cir.setReturnValue(NumberExprOptHelper.findWeight(sumWeight, weight));
        }
    }

    @Inject(method = "liftCondition", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastLiftCondition(NumberExpr expr, CallbackInfoReturnable<NumberExpr> cir) {
        if (AlioptConfig.enableNumberExprOpt()) {
            cir.setReturnValue(NumberExprOptHelper.liftCondition(expr));
        }
    }

    @Inject(method = "withUsedConditions", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastWithUsedConditions(NumberExpr value, List<TooltipNode> conditions, CallbackInfoReturnable<LootCount> cir) {
        if (AlioptConfig.enableNumberExprOpt()) {
            cir.setReturnValue(NumberExprOptHelper.withUsedConditions(value, conditions));
        }
    }

    @Inject(
            method = "getCountLimit(Lcom/mojang/datafixers/util/Either;)Lcom/yanny/aci/api/NumberInterval;",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void aliopt$fastGetCountLimit(
            Either<ItemStack, TagKey<? extends ItemLike>> item,
            CallbackInfoReturnable<@Nullable NumberInterval> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        Optional<ItemStack> left = item.left();
        if (left.isPresent()) {
            ItemStack stack = left.get();
            cir.setReturnValue(stack.isEmpty() ? null : TooltipSectionOptHelper.closedStackInterval(stack.getMaxStackSize()));
            return;
        }
        Optional<TagKey<? extends ItemLike>> right = item.right();
        if (right.isPresent()) {
            int maxStack = ParseOptHelper.getTagMaxStackSize(right.get());
            cir.setReturnValue(maxStack > 0 ? TooltipSectionOptHelper.closedStackInterval(maxStack) : null);
        } else {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "getLootPoolNode", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetLootPoolNode(
            IServerUtils utils,
            LootPool entry,
            NumberExpr rawChance,
            List<TooltipNode> chanceConditions,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<LootPoolNode> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        LootPoolAccessor acc = (LootPoolAccessor) (Object) entry;
        LootItemFunction[] ownFuncs = acc.aliopt$getFunctions();
        List<LootItemFunction> allFunctions;
        if (functions.isEmpty()) {
            allFunctions = ownFuncs.length == 0 ? Collections.emptyList() : Arrays.asList(ownFuncs);
        } else if (ownFuncs.length == 0) {
            allFunctions = functions;
        } else {
            ArrayList<LootItemFunction> merged = new ArrayList<>(functions.size() + ownFuncs.length);
            merged.addAll(functions);
            Collections.addAll(merged, ownFuncs);
            allFunctions = merged;
        }

        LootItemCondition[] ownConds = acc.aliopt$getConditions();
        List<LootItemCondition> allConditions;
        if (conditions.isEmpty()) {
            allConditions = ownConds.length == 0 ? Collections.emptyList() : Arrays.asList(ownConds);
        } else if (ownConds.length == 0) {
            allConditions = conditions;
        } else {
            ArrayList<LootItemCondition> merged = new ArrayList<>(conditions.size() + ownConds.length);
            merged.addAll(conditions);
            Collections.addAll(merged, ownConds);
            allConditions = merged;
        }

        LootPoolEntryContainer[] entries = acc.aliopt$getEntries();
        ArrayList<TooltipNode> poolConditions = chanceConditions.isEmpty() ? new ArrayList<>(0) : new ArrayList<>(chanceConditions);
        NumberExpr sumWeight = NodeUtils.getTotalWeight(utils, Arrays.asList(entries), poolConditions);
        ArrayList<TooltipNode> rollConditions = new ArrayList<>(0);
        NumberExpr rolls = TooltipUtils.rolls(utils, acc.aliopt$getRolls(), acc.aliopt$getBonusRolls(), rollConditions);
        TooltipNode tooltip = TooltipSectionOptHelper.getLootPoolTooltipNode(rolls, rollConditions);
        List<IDataNode> children = NodeUtils.getChildren(utils, entries, rawChance, sumWeight, poolConditions, allFunctions, allConditions);
        cir.setReturnValue(new LootPoolNode(children, tooltip));
    }

    @Inject(
            method = "getLootTableNode(Ljava/util/List;)Lcom/yanny/ali/plugin/common/nodes/LootTableNode;",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void aliopt$fastGetOpsLootTableNode(
            List<IOperation> operations,
            CallbackInfoReturnable<LootTableNode> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        LootTableNode node = new LootTableNode(new ArrayList<>(0), TooltipSectionOptHelper.getGroupAllNode());
        if (!operations.isEmpty()) {
            NodeUtils.processOperations(operations, node);
        }
        cir.setReturnValue(node);
    }

    @Inject(
            method = "getLootTableNode(Ljava/util/List;Lcom/yanny/ali/api/IServerUtils;Lnet/minecraft/world/level/storage/loot/LootTable;Lcom/yanny/aci/api/NumberExpr;Ljava/util/List;Ljava/util/List;Ljava/util/List;)Lcom/yanny/ali/plugin/common/nodes/LootTableNode;",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void aliopt$fastGetLootTableNode(
            List<IOperation> operations,
            IServerUtils utils,
            LootTable entry,
            NumberExpr rawChance,
            List<TooltipNode> chanceConditions,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<LootTableNode> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        LootTableAccessor acc = (LootTableAccessor) (Object) entry;
        LootItemFunction[] ownFuncs = acc.aliopt$getFunctions();
        List<LootItemFunction> allFunctions;
        if (functions.isEmpty()) {
            allFunctions = ownFuncs.length == 0 ? Collections.emptyList() : Arrays.asList(ownFuncs);
        } else if (ownFuncs.length == 0) {
            allFunctions = functions;
        } else {
            ArrayList<LootItemFunction> merged = new ArrayList<>(functions.size() + ownFuncs.length);
            merged.addAll(functions);
            Collections.addAll(merged, ownFuncs);
            allFunctions = merged;
        }
        TooltipNode tooltip = TooltipSectionOptHelper.getGroupAllNode();
        List<LootPool> pools = utils.getLootPools(entry);
        int poolCount = pools.size();
        List<IDataNode> children;
        if (poolCount == 0) {
            children = Collections.emptyList();
        } else if (poolCount == 1) {
            children = Collections.singletonList(NodeUtils.getLootPoolNode(utils, pools.get(0), rawChance, chanceConditions, allFunctions, conditions));
        } else {
            ArrayList<IDataNode> list = new ArrayList<>(poolCount);
            for (int i = 0; i < poolCount; ++i) {
                list.add(NodeUtils.getLootPoolNode(utils, pools.get(i), rawChance, chanceConditions, allFunctions, conditions));
            }
            children = list;
        }
        LootTableNode node = new LootTableNode(children, tooltip);
        if (!operations.isEmpty()) {
            NodeUtils.processOperations(operations, node);
        }
        cir.setReturnValue(node);
    }

    @Inject(method = "getChildren", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetChildren(
            IServerUtils utils,
            LootPoolEntryContainer[] children,
            NumberExpr chance,
            NumberExpr sumWeight,
            List<TooltipNode> chanceConditions,
            List<LootItemFunction> functions,
            List<LootItemCondition> conditions,
            CallbackInfoReturnable<List<IDataNode>> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        int size = children.length;
        if (size == 0) {
            cir.setReturnValue(Collections.emptyList());
            return;
        }
        List<TooltipNode> shared = chanceConditions.isEmpty() ? Collections.emptyList() : List.copyOf(chanceConditions);
        if (size == 1) {
            LootPoolEntryContainer c = children[0];
            cir.setReturnValue(Collections.singletonList(
                    utils.getEntryFactory(utils, c).create(utils, c, chance, sumWeight, shared, functions, conditions)
            ));
            return;
        }
        ArrayList<IDataNode> out = new ArrayList<>(size);
        for (int i = 0; i < size; ++i) {
            LootPoolEntryContainer c = children[i];
            out.add(utils.getEntryFactory(utils, c).create(utils, c, chance, sumWeight, shared, functions, conditions));
        }
        cir.setReturnValue(out);
    }
}
