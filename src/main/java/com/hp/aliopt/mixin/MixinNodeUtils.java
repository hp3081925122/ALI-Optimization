package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.LootPoolEntryAccessor;
import com.hp.aliopt.mixin.accessor.LootPoolSingletonAccessor;
import com.hp.aliopt.opt.NumberExprOptHelper;
import com.hp.aliopt.opt.ParseOptHelper;
import com.mojang.datafixers.util.Either;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.api.NumberFunctions;
import com.yanny.aci.api.NumberInterval;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.configuration.AliConfig;
import com.yanny.ali.plugin.common.NodeUtils;
import com.yanny.ali.plugin.server.LootCount;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 优化 NodeUtils 服务端解析与客户端解码高频热路径：
 * 1. resolveItems 消除单物品 List.of + ArrayList 二次包装，并复用标签展开缓存。
 * 2. hasPredicates 以空表早退 + HashSet O(1) 查询替代 Stream.flatMap + List.contains 线性扫描。
 * 3. getAllConditions / getAllFunctions 消除每次条目的 Stream.concat(stream, Arrays.stream)。
 * 4. toFloat / getChance / getCount 为常见常量与空列表场景提供零分配快速通道。
 */
@Mixin(value = NodeUtils.class, remap = false)
public abstract class MixinNodeUtils {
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
                cir.setReturnValue(new LootCount(NumberExpr.constant(0.0), Collections.emptyList()));
            } else {
                cir.setReturnValue(new LootCount(NumberExpr.constant(rc.value() * (wc.value() / sw.value())), Collections.emptyList()));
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
            cir.setReturnValue(new LootCount(baseCount, Collections.emptyList()));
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
            cir.setReturnValue(stack.isEmpty() ? null : NumberInterval.closed(0.0, stack.getMaxStackSize()));
            return;
        }
        Optional<TagKey<? extends ItemLike>> right = item.right();
        if (right.isPresent()) {
            int maxStack = ParseOptHelper.getTagMaxStackSize(right.get());
            cir.setReturnValue(maxStack > 0 ? NumberInterval.closed(0.0, maxStack) : null);
        } else {
            cir.setReturnValue(null);
        }
    }
}
