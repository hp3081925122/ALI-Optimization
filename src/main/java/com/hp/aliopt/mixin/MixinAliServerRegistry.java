package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.LootItemConditionalFunctionAccessor;
import com.hp.aliopt.opt.ManagedRegistryAccess;
import com.hp.aliopt.opt.ParseOptHelper;
import com.mojang.datafixers.util.Either;
import com.yanny.aci.api.NumberConverter;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.api.NumberFunctions;
import com.yanny.aci.manager.ManagedRegistry;
import com.yanny.aci.tooltip.TooltipBuilder;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.ali.api.IServerRegistry;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.api.NumberModifier;
import com.yanny.ali.manager.AliServerRegistry;
import com.yanny.ali.plugin.common.nodes.MissingNode;
import com.yanny.ali.plugin.glm.GlobalLootModifierUtils;
import com.yanny.ali.plugin.glm.ILootContextPreparer;
import com.yanny.ali.plugin.glm.IPageResolver;
import com.yanny.ali.plugin.glm.LootPage;
import com.yanny.ali.plugin.glm.Verdict;
import com.yanny.ali.plugin.server.MissingTooltipUtils;
import com.yanny.ali.plugin.server.TooltipUtils;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.consume_effects.ConsumeEffect;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.slot.SlotSource;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.providers.number.NumberProvider;
import org.apache.commons.lang3.function.TriFunction;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Array;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 优化 AliServerRegistry 热路径（S3 & M8）：
 * 1. 全量高频注册表查询（entry/function/condition/ingredient/component/consumeEffect/slotSource/value/number/pageResolver）
 *    改用无 Optional 直查 + 直接 try/catch，彻底消除数百万次 Optional 装箱与三层捕获型 Lambda 分配。
 * 2. unwrapFunction / unwrapCondition 及修改器应用对无包装器场景零列表分配。
 * 3. 维护 LootTable -> Identifier 反向索引，将 getLootTable(Either.right) 从 O(N) 降为 O(1)。
 */
@Mixin(value = AliServerRegistry.class, remap = false)
public abstract class MixinAliServerRegistry {
    @Unique
    private static final IServerRegistry.EntryFactory<LootPoolEntryContainer> ALIOPT_MISSING_ENTRY_FACTORY =
            (u, e, c, s, l, f, o) -> new MissingNode(MissingTooltipUtils.getMissingEntryTooltip(u, e).build());

    @Shadow
    @Final
    private static Logger LOGGER;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, IServerRegistry.EntryFactory<?>> entryFactories;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, NumberConverter<IServerUtils, LootPoolEntryContainer>> entryWeights;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, LootPoolEntryContainer, List<LootPoolEntryContainer>>> entryChildren;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, NumberConverter<IServerUtils, NumberProvider>> numberConverters;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, NumberConverter<IServerUtils, NumberProvider>> intNumberConverters;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, LootPoolEntryContainer, TooltipBuilder>> entryTooltips;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, LootItemFunction, TooltipBuilder>> functionTooltips;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, LootItemCondition, TooltipBuilder>> conditionTooltips;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, Ingredient, TooltipBuilder>> ingredientTooltips;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, Object, TooltipBuilder>> valueTooltips;

    @Shadow
    @Final
    private ManagedRegistry<DataComponentType<?>, BiFunction<IServerUtils, Object, TooltipBuilder>> dataComponentTypeTooltips;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, ConsumeEffect, TooltipBuilder>> consumeEffectTooltips;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, SlotSource, TooltipBuilder>> slotSourceTooltips;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, NumberModifier<LootItemCondition>> chanceModifiers;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, NumberModifier<LootItemFunction>> countModifiers;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, TriFunction<IServerUtils, LootItemFunction, ItemStack, ItemStack>> itemStackModifiers;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, LootItemFunction, List<LootItemFunction>>> functionUnwrappers;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, LootItemCondition, List<LootItemCondition>>> conditionUnwrappers;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, IPageResolver<Object>> pageResolvers;

    @Shadow
    @Final
    private List<Function<Ingredient, Object>> ingredientUnwrappers;

    @Shadow
    @Final
    private List<ILootContextPreparer> lootContextPreparers;

    @Shadow
    @Final
    private Set<String> loggedOnce;

    @Shadow
    @Final
    private Map<Identifier, LootTable> lootTableMap;

    @Shadow
    @Final
    private Map<Identifier, Integer> hitMap;

    @Shadow
    public abstract NumberExpr convertNumber(IServerUtils utils, NumberProvider numberProvider, List<TooltipNode> conditions);

    @Shadow
    public abstract List<LootItemFunction> unwrapFunction(IServerUtils utils, LootItemFunction function);

    @Shadow
    public abstract List<LootItemCondition> unwrapCondition(IServerUtils utils, LootItemCondition condition);

    @Unique
    private final IdentityHashMap<LootTable, Identifier> aliopt$reverseLootTableMap = new IdentityHashMap<>(4096);

    @Unique
    private final IdentityHashMap<IServerRegistry.EntryFactory<?>, IServerRegistry.EntryFactory<?>> aliopt$wrappedEntryFactories =
            new IdentityHashMap<>(32);

    @Unique
    private void aliopt$logOnce(String text, Throwable e) {
        if (this.loggedOnce.add(text)) {
            LOGGER.warn("{}: {}", text, e.getMessage(), e);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Inject(method = "getEntryFactory", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetEntryFactory(
            IServerUtils utils,
            LootPoolEntryContainer type,
            CallbackInfoReturnable<IServerRegistry.EntryFactory<?>> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        IServerRegistry.EntryFactory raw = ((ManagedRegistryAccess<Class<?>, IServerRegistry.EntryFactory<?>>) (Object) this.entryFactories)
                .aliopt$getRaw(type.getClass());
        if (raw == null) {
            cir.setReturnValue(ALIOPT_MISSING_ENTRY_FACTORY);
            return;
        }
        IServerRegistry.EntryFactory<?> wrapped = this.aliopt$wrappedEntryFactories.get(raw);
        if (wrapped == null) {
            wrapped = (u, e, c, s, l, f, o) -> {
                try {
                    return raw.create(u, e, c, s, l, f, o);
                } catch (Throwable err) {
                    aliopt$logOnce("Failed to build entry for " + ManagedRegistry.classKeyName(e.getClass()) + ", showing it as unsupported", err);
                    return ALIOPT_MISSING_ENTRY_FACTORY.create(u, e, c, s, l, f, o);
                }
            };
            this.aliopt$wrappedEntryFactories.put(raw, wrapped);
        }
        cir.setReturnValue(wrapped);
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "getEntryTooltip", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetEntryTooltip(
            IServerUtils utils,
            LootPoolEntryContainer entry,
            CallbackInfoReturnable<TooltipBuilder> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        Class<?> cls = entry.getClass();
        BiFunction<IServerUtils, LootPoolEntryContainer, TooltipBuilder> renderer =
                ((ManagedRegistryAccess<Class<?>, BiFunction<IServerUtils, LootPoolEntryContainer, TooltipBuilder>>) (Object) this.entryTooltips)
                        .aliopt$findRaw(cls);
        if (renderer != null) {
            try {
                cir.setReturnValue(renderer.apply(utils, entry));
            } catch (Throwable e) {
                aliopt$logOnce("Failed to build entry tooltip for " + ManagedRegistry.classKeyName(cls) + ", showing it as unsupported", e);
                cir.setReturnValue(MissingTooltipUtils.getMissingEntryTooltip(utils, entry));
            }
            return;
        }
        try {
            TooltipBuilder tooltip = MissingTooltipUtils.getMissingEntryTooltip(utils, entry);
            this.entryTooltips.reportAutoDetected(cls);
            cir.setReturnValue(tooltip);
        } catch (Throwable e) {
            this.entryTooltips.reportMissing(cls);
            throw e;
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "getFunctionTooltip", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetFunctionTooltip(
            IServerUtils utils,
            LootItemFunction function,
            CallbackInfoReturnable<TooltipBuilder> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        Class<?> cls = function.getClass();
        BiFunction<IServerUtils, LootItemFunction, TooltipBuilder> renderer =
                ((ManagedRegistryAccess<Class<?>, BiFunction<IServerUtils, LootItemFunction, TooltipBuilder>>) (Object) this.functionTooltips)
                        .aliopt$findRaw(cls);
        if (renderer != null) {
            try {
                cir.setReturnValue(renderer.apply(utils, function));
            } catch (Throwable e) {
                aliopt$logOnce("Failed to build function tooltip for " + ManagedRegistry.classKeyName(cls) + ", showing it as unsupported", e);
                cir.setReturnValue(MissingTooltipUtils.getMissingFunctionTooltip(utils, function));
            }
            return;
        }
        try {
            TooltipBuilder tooltip = MissingTooltipUtils.getMissingFunctionTooltip(utils, function);
            this.functionTooltips.reportAutoDetected(cls);
            cir.setReturnValue(tooltip);
        } catch (Throwable e) {
            this.functionTooltips.reportMissing(cls);
            throw e;
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "getConditionTooltip", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetConditionTooltip(
            IServerUtils utils,
            LootItemCondition condition,
            CallbackInfoReturnable<TooltipBuilder> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        Class<?> cls = condition.getClass();
        BiFunction<IServerUtils, LootItemCondition, TooltipBuilder> renderer =
                ((ManagedRegistryAccess<Class<?>, BiFunction<IServerUtils, LootItemCondition, TooltipBuilder>>) (Object) this.conditionTooltips)
                        .aliopt$findRaw(cls);
        if (renderer != null) {
            try {
                cir.setReturnValue(renderer.apply(utils, condition));
            } catch (Throwable e) {
                aliopt$logOnce("Failed to build condition tooltip for " + ManagedRegistry.classKeyName(cls) + ", showing it as unsupported", e);
                cir.setReturnValue(MissingTooltipUtils.getMissingConditionTooltip(utils, condition));
            }
            return;
        }
        try {
            TooltipBuilder tooltip = MissingTooltipUtils.getMissingConditionTooltip(utils, condition);
            this.conditionTooltips.reportAutoDetected(cls);
            cir.setReturnValue(tooltip);
        } catch (Throwable e) {
            this.conditionTooltips.reportMissing(cls);
            throw e;
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "getIngredientTooltip", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetIngredientTooltip(
            IServerUtils utils,
            Ingredient ingredient,
            CallbackInfoReturnable<TooltipBuilder> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        for (int i = 0; i < this.ingredientUnwrappers.size(); ++i) {
            Function<Ingredient, Object> unwrapper = this.ingredientUnwrappers.get(i);
            Object unwrapped;
            try {
                unwrapped = unwrapper.apply(ingredient);
            } catch (Throwable e) {
                aliopt$logOnce("Failed to run ingredient unwrapper " + ManagedRegistry.classKeyName(unwrapper.getClass()), e);
                unwrapped = null;
            }
            if (unwrapped == null) {
                continue;
            }
            Class<?> unwrappedClass = unwrapped.getClass();
            BiFunction<IServerUtils, Object, TooltipBuilder> renderer =
                    ((ManagedRegistryAccess<Class<?>, BiFunction<IServerUtils, Object, TooltipBuilder>>) (Object) this.valueTooltips)
                            .aliopt$getRaw(unwrappedClass);
            if (renderer == null) {
                cir.setReturnValue(MissingTooltipUtils.getMissingIngredientTooltip(utils, ingredient));
                return;
            }
            try {
                cir.setReturnValue(renderer.apply(utils, unwrapped));
            } catch (Throwable e) {
                aliopt$logOnce("Failed to build ingredient tooltip for " + ManagedRegistry.classKeyName(unwrappedClass) + ", showing it as unsupported", e);
                cir.setReturnValue(MissingTooltipUtils.getMissingIngredientTooltip(utils, ingredient));
            }
            return;
        }
        Class<?> cls = ingredient.getClass();
        BiFunction<IServerUtils, Ingredient, TooltipBuilder> renderer =
                ((ManagedRegistryAccess<Class<?>, BiFunction<IServerUtils, Ingredient, TooltipBuilder>>) (Object) this.ingredientTooltips)
                        .aliopt$findRaw(cls);
        if (renderer != null) {
            try {
                cir.setReturnValue(renderer.apply(utils, ingredient));
            } catch (Throwable e) {
                aliopt$logOnce("Failed to build ingredient tooltip for " + ManagedRegistry.classKeyName(cls) + ", showing it as unsupported", e);
                cir.setReturnValue(MissingTooltipUtils.getMissingIngredientTooltip(utils, ingredient));
            }
            return;
        }
        try {
            TooltipBuilder tooltip = MissingTooltipUtils.getMissingIngredientTooltip(utils, ingredient);
            this.ingredientTooltips.reportAutoDetected(cls);
            cir.setReturnValue(tooltip);
        } catch (Throwable e) {
            this.ingredientTooltips.reportMissing(cls);
            throw e;
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "getDataComponentTypeTooltip", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetDataComponentTypeTooltip(
            IServerUtils utils,
            DataComponentType<?> type,
            Object value,
            CallbackInfoReturnable<TooltipBuilder> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        BiFunction<IServerUtils, Object, TooltipBuilder> renderer =
                ((ManagedRegistryAccess<DataComponentType<?>, BiFunction<IServerUtils, Object, TooltipBuilder>>) (Object) this.dataComponentTypeTooltips)
                        .aliopt$getRaw(type);
        cir.setReturnValue(renderer != null
                ? renderer.apply(utils, value)
                : MissingTooltipUtils.getMissingDataComponentTypeTooltip(utils, type, value));
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "getConsumeEffectTooltip", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetConsumeEffectTooltip(
            IServerUtils utils,
            ConsumeEffect effect,
            CallbackInfoReturnable<TooltipBuilder> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        Class<?> cls = effect.getClass();
        BiFunction<IServerUtils, ConsumeEffect, TooltipBuilder> renderer =
                ((ManagedRegistryAccess<Class<?>, BiFunction<IServerUtils, ConsumeEffect, TooltipBuilder>>) (Object) this.consumeEffectTooltips)
                        .aliopt$getRaw(cls);
        if (renderer == null) {
            cir.setReturnValue(MissingTooltipUtils.getMissingConsumableEffectTooltip(utils, effect));
            return;
        }
        try {
            cir.setReturnValue(renderer.apply(utils, effect));
        } catch (Throwable e) {
            aliopt$logOnce("Failed to build consume effect tooltip for " + ManagedRegistry.classKeyName(cls) + ", showing it as unsupported", e);
            cir.setReturnValue(MissingTooltipUtils.getMissingConsumableEffectTooltip(utils, effect));
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "getSlotSourceTooltip", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetSlotSourceTooltip(
            IServerUtils utils,
            SlotSource slotSource,
            CallbackInfoReturnable<TooltipBuilder> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        Class<?> cls = slotSource.getClass();
        BiFunction<IServerUtils, SlotSource, TooltipBuilder> renderer =
                ((ManagedRegistryAccess<Class<?>, BiFunction<IServerUtils, SlotSource, TooltipBuilder>>) (Object) this.slotSourceTooltips)
                        .aliopt$getRaw(cls);
        if (renderer == null) {
            cir.setReturnValue(MissingTooltipUtils.getMissingSlotSourceTooltip(utils, slotSource));
            return;
        }
        try {
            cir.setReturnValue(renderer.apply(utils, slotSource));
        } catch (Throwable e) {
            aliopt$logOnce("Failed to build slot source tooltip for " + ManagedRegistry.classKeyName(cls) + ", showing it as unsupported", e);
            cir.setReturnValue(MissingTooltipUtils.getMissingSlotSourceTooltip(utils, slotSource));
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "convertNumber", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastConvertNumber(
            IServerUtils utils,
            NumberProvider numberProvider,
            List<TooltipNode> conditions,
            CallbackInfoReturnable<NumberExpr> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        NumberConverter<IServerUtils, NumberProvider> converter =
                ((ManagedRegistryAccess<Class<?>, NumberConverter<IServerUtils, NumberProvider>>) (Object) this.numberConverters)
                        .aliopt$getRaw(numberProvider.getClass());
        if (converter == null) {
            cir.setReturnValue(NumberExpr.opaque(safeNumberProviderTypeId(numberProvider)));
            return;
        }
        try {
            cir.setReturnValue(converter.convert(utils, numberProvider, conditions));
        } catch (Throwable e) {
            String id = safeNumberProviderTypeId(numberProvider);
            LOGGER.warn("Failed to convert number provider {}: {}", id, e.getMessage(), e);
            cir.setReturnValue(NumberExpr.opaque(id));
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "testPage", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastTestPage(
            IServerUtils utils,
            Object value,
            LootPage page,
            CallbackInfoReturnable<Verdict> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        IPageResolver<Object> resolver = ((ManagedRegistryAccess<Class<?>, IPageResolver<Object>>) (Object) this.pageResolvers)
                .aliopt$getRaw(value.getClass());
        HolderLookup.Provider lootData = utils.getServerLevel().getServer().reloadableRegistries().lookup();
        cir.setReturnValue(GlobalLootModifierUtils.testPage(utils, value, page, resolver, this.lootContextPreparers, lootData));
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "unwrapFunction", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastUnwrapFunction(
            IServerUtils utils,
            LootItemFunction function,
            CallbackInfoReturnable<List<LootItemFunction>> cir
    ) {
        if ((AlioptConfig.enableParseAndEncodeOpt() || AlioptConfig.enableRegistryHotPathOpt())
                && ((ManagedRegistryAccess<Class<?>, ?>) (Object) this.functionUnwrappers).aliopt$findRaw(function.getClass()) == null) {
            cir.setReturnValue(Collections.singletonList(function));
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "unwrapCondition", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastUnwrapCondition(
            IServerUtils utils,
            LootItemCondition condition,
            CallbackInfoReturnable<List<LootItemCondition>> cir
    ) {
        if ((AlioptConfig.enableParseAndEncodeOpt() || AlioptConfig.enableRegistryHotPathOpt())
                && ((ManagedRegistryAccess<Class<?>, ?>) (Object) this.conditionUnwrappers).aliopt$findRaw(condition.getClass()) == null) {
            cir.setReturnValue(Collections.singletonList(condition));
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "getEntryWeight", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetEntryWeight(
            IServerUtils utils,
            LootPoolEntryContainer entry,
            List<TooltipNode> conditions,
            CallbackInfoReturnable<NumberExpr> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        NumberConverter<IServerUtils, LootPoolEntryContainer> converter =
                ((ManagedRegistryAccess<Class<?>, NumberConverter<IServerUtils, LootPoolEntryContainer>>) (Object) this.entryWeights)
                        .aliopt$getRaw(entry.getClass());
        if (converter == null) {
            cir.setReturnValue(NumberExpr.constant(0.0));
            return;
        }
        try {
            cir.setReturnValue(converter.convert(utils, entry, conditions));
        } catch (Throwable e) {
            String id = safeEntryTypeId(entry);
            LOGGER.warn("Failed to convert number provider {}: {}", id, e.getMessage(), e);
            cir.setReturnValue(NumberExpr.opaque(id));
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "convertIntNumber", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastConvertIntNumber(
            IServerUtils utils,
            NumberProvider numberProvider,
            List<TooltipNode> conditions,
            CallbackInfoReturnable<NumberExpr> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        NumberConverter<IServerUtils, NumberProvider> converter =
                ((ManagedRegistryAccess<Class<?>, NumberConverter<IServerUtils, NumberProvider>>) (Object) this.intNumberConverters)
                        .aliopt$findRaw(numberProvider.getClass());
        if (converter == null) {
            cir.setReturnValue(NumberExpr.fn(NumberFunctions.ROUND, this.convertNumber(utils, numberProvider, conditions)));
            return;
        }
        try {
            cir.setReturnValue(converter.convert(utils, numberProvider, conditions));
        } catch (Throwable e) {
            String id = safeNumberProviderTypeId(numberProvider);
            LOGGER.warn("Failed to convert number provider {}: {}", id, e.getMessage(), e);
            cir.setReturnValue(NumberExpr.opaque(id));
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "getEntryChildren", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetEntryChildren(
            IServerUtils utils,
            LootPoolEntryContainer entry,
            CallbackInfoReturnable<List<LootPoolEntryContainer>> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        BiFunction<IServerUtils, LootPoolEntryContainer, List<LootPoolEntryContainer>> getter =
                ((ManagedRegistryAccess<Class<?>, BiFunction<IServerUtils, LootPoolEntryContainer, List<LootPoolEntryContainer>>>) (Object) this.entryChildren)
                        .aliopt$getRaw(entry.getClass());
        if (getter == null) {
            cir.setReturnValue(Collections.emptyList());
            return;
        }
        try {
            cir.setReturnValue(getter.apply(utils, entry));
        } catch (Throwable e) {
            aliopt$logOnce("Failed to build entry children for " + ManagedRegistry.classKeyName(entry.getClass()) + ", showing it as unsupported", e);
            cir.setReturnValue(Collections.emptyList());
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "getValueTooltip", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetValueTooltip(
            IServerUtils utils,
            @Nullable Object value,
            CallbackInfoReturnable<TooltipBuilder> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        if (value == null) {
            cir.setReturnValue(TooltipBuilder.empty());
            return;
        }
        Class<?> valueClass = value.getClass();
        if (valueClass.isArray()) {
            int len = Array.getLength(value);
            cir.setReturnValue(TooltipBuilder.branch(b -> {
                for (int i = 0; i < len; ++i) {
                    b.add(TooltipBuilder.asElement(utils.getValueTooltip(utils, Array.get(value, i)), len));
                }
            }));
            return;
        }
        BiFunction<IServerUtils, Object, TooltipBuilder> renderer =
                ((ManagedRegistryAccess<Class<?>, BiFunction<IServerUtils, Object, TooltipBuilder>>) (Object) this.valueTooltips)
                        .aliopt$getRaw(valueClass);
        if (renderer == null) {
            cir.setReturnValue(MissingTooltipUtils.getMissingValueTooltip(utils, value));
            return;
        }
        try {
            cir.setReturnValue(renderer.apply(utils, value));
        } catch (Throwable e) {
            aliopt$logOnce("Failed to build value tooltip for " + ManagedRegistry.classKeyName(valueClass) + ", showing it as unsupported", e);
            cir.setReturnValue(MissingTooltipUtils.getMissingValueTooltip(utils, value));
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "applyCountModifier", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastApplyCountModifier(
            IServerUtils utils,
            LootItemFunction function,
            NumberExpr count,
            List<TooltipNode> conditions,
            CallbackInfoReturnable<NumberExpr> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        ManagedRegistryAccess<Class<?>, NumberModifier<LootItemFunction>> modAccess =
                (ManagedRegistryAccess<Class<?>, NumberModifier<LootItemFunction>>) (Object) this.countModifiers;
        if (((ManagedRegistryAccess<Class<?>, ?>) (Object) this.functionUnwrappers).aliopt$findRaw(function.getClass()) == null) {
            NumberModifier<LootItemFunction> modifier = modAccess.aliopt$getRaw(function.getClass());
            if (modifier == null) {
                cir.setReturnValue(count);
                return;
            }
            cir.setReturnValue(aliopt$applySingleCount(utils, function, modifier, count, conditions));
            return;
        }
        NumberExpr result = count;
        List<LootItemFunction> unwrapped = this.unwrapFunction(utils, function);
        for (int i = 0; i < unwrapped.size(); ++i) {
            LootItemFunction f = unwrapped.get(i);
            NumberModifier<LootItemFunction> modifier = modAccess.aliopt$getRaw(f.getClass());
            if (modifier != null) {
                result = aliopt$applySingleCount(utils, f, modifier, result, conditions);
            }
        }
        cir.setReturnValue(result);
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "applyChanceModifier", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastApplyChanceModifier(
            IServerUtils utils,
            LootItemCondition condition,
            NumberExpr chance,
            List<TooltipNode> conditions,
            CallbackInfoReturnable<NumberExpr> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        ManagedRegistryAccess<Class<?>, NumberModifier<LootItemCondition>> modAccess =
                (ManagedRegistryAccess<Class<?>, NumberModifier<LootItemCondition>>) (Object) this.chanceModifiers;
        if (((ManagedRegistryAccess<Class<?>, ?>) (Object) this.conditionUnwrappers).aliopt$findRaw(condition.getClass()) == null) {
            NumberModifier<LootItemCondition> modifier = modAccess.aliopt$getRaw(condition.getClass());
            if (modifier == null) {
                cir.setReturnValue(chance);
                return;
            }
            cir.setReturnValue(aliopt$applySingleChance(utils, condition, modifier, chance, conditions));
            return;
        }
        NumberExpr result = chance;
        List<LootItemCondition> unwrapped = this.unwrapCondition(utils, condition);
        for (int i = 0; i < unwrapped.size(); ++i) {
            LootItemCondition c = unwrapped.get(i);
            NumberModifier<LootItemCondition> modifier = modAccess.aliopt$getRaw(c.getClass());
            if (modifier != null) {
                result = aliopt$applySingleChance(utils, c, modifier, result, conditions);
            }
        }
        cir.setReturnValue(result);
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "applyItemStackModifier", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastApplyItemStackModifier(
            IServerUtils utils,
            LootItemFunction function,
            ItemStack itemStack,
            CallbackInfoReturnable<ItemStack> cir
    ) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        ManagedRegistryAccess<Class<?>, TriFunction<IServerUtils, LootItemFunction, ItemStack, ItemStack>> modAccess =
                (ManagedRegistryAccess<Class<?>, TriFunction<IServerUtils, LootItemFunction, ItemStack, ItemStack>>) (Object) this.itemStackModifiers;
        if (((ManagedRegistryAccess<Class<?>, ?>) (Object) this.functionUnwrappers).aliopt$findRaw(function.getClass()) == null) {
            TriFunction<IServerUtils, LootItemFunction, ItemStack, ItemStack> modifier = modAccess.aliopt$getRaw(function.getClass());
            if (modifier == null) {
                cir.setReturnValue(itemStack);
                return;
            }
            try {
                cir.setReturnValue(modifier.apply(utils, function, itemStack));
            } catch (Throwable e) {
                LOGGER.warn("Failed to apply item stack modifier {}: {}", BuiltInRegistries.LOOT_FUNCTION_TYPE.getKey(function.codec()), e.getMessage(), e);
                cir.setReturnValue(itemStack);
            }
            return;
        }
        ItemStack result = itemStack;
        List<LootItemFunction> unwrapped = this.unwrapFunction(utils, function);
        for (int i = 0; i < unwrapped.size(); ++i) {
            LootItemFunction f = unwrapped.get(i);
            TriFunction<IServerUtils, LootItemFunction, ItemStack, ItemStack> modifier = modAccess.aliopt$getRaw(f.getClass());
            if (modifier != null) {
                try {
                    result = modifier.apply(utils, f, result);
                } catch (Throwable e) {
                    LOGGER.warn("Failed to apply item stack modifier {}: {}", BuiltInRegistries.LOOT_FUNCTION_TYPE.getKey(f.codec()), e.getMessage(), e);
                }
            }
        }
        cir.setReturnValue(result);
    }

    @Inject(method = "addLootTable", at = @At("TAIL"))
    private void aliopt$onAddLootTable(Identifier resourceLocation, LootTable lootTable, CallbackInfo ci) {
        if (lootTable != null) {
            this.aliopt$reverseLootTableMap.putIfAbsent(lootTable, resourceLocation);
        }
    }

    @Inject(method = "getLootTable", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastGetLootTable(Either<Identifier, LootTable> either, CallbackInfoReturnable<@Nullable LootTable> cir) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        Optional<Identifier> left = either.left();
        if (left.isPresent()) {
            Identifier rl = left.get();
            this.hitMap.merge(rl, 1, Integer::sum);
            cir.setReturnValue(this.lootTableMap.get(rl));
            return;
        }
        Optional<LootTable> right = either.right();
        if (right.isPresent()) {
            LootTable table = right.get();
            Identifier rl = this.aliopt$reverseLootTableMap.get(table);
            if (rl != null) {
                this.hitMap.merge(rl, 1, Integer::sum);
            }
            cir.setReturnValue(table);
            return;
        }
        cir.setReturnValue(null);
    }

    @Inject(method = "clearData", at = @At("TAIL"))
    private void aliopt$onClearData(CallbackInfo ci) {
        this.aliopt$reverseLootTableMap.clear();
        this.aliopt$wrappedEntryFactories.clear();
    }

    @Inject(method = "clearCaches", at = @At("TAIL"))
    private void aliopt$onClearCaches(CallbackInfo ci) {
        this.aliopt$reverseLootTableMap.clear();
        ParseOptHelper.clearServerCaches();
    }

    @Unique
    private static NumberExpr aliopt$applySingleCount(
            IServerUtils utils,
            LootItemFunction f,
            NumberModifier<LootItemFunction> modifier,
            NumberExpr current,
            List<TooltipNode> conditions
    ) {
        try {
            NumberExpr modified = modifier.apply(utils, f, current, conditions);
            if (f instanceof LootItemConditionalFunction conditional) {
                List<LootItemCondition> predicates = ((LootItemConditionalFunctionAccessor) (Object) conditional).aliopt$getPredicates();
                if (!predicates.isEmpty()) {
                    return TooltipUtils.conditional(utils, current, modified, predicates, conditions);
                }
            }
            return modified;
        } catch (Throwable e) {
            String id = String.valueOf(BuiltInRegistries.LOOT_FUNCTION_TYPE.getKey(f.codec()));
            LOGGER.warn("Failed to apply count modifier {}: {}", id, e.getMessage(), e);
            return NumberExpr.opaque(id);
        }
    }

    @Unique
    private static NumberExpr aliopt$applySingleChance(
            IServerUtils utils,
            LootItemCondition c,
            NumberModifier<LootItemCondition> modifier,
            NumberExpr current,
            List<TooltipNode> conditions
    ) {
        try {
            return modifier.apply(utils, c, current, conditions);
        } catch (Throwable e) {
            String id = String.valueOf(BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(c.codec()));
            LOGGER.warn("Failed to apply chance modifier {}: {}", id, e.getMessage(), e);
            return NumberExpr.opaque(id);
        }
    }

    @Unique
    private static String safeEntryTypeId(LootPoolEntryContainer entry) {
        try {
            String id = String.valueOf(BuiltInRegistries.LOOT_POOL_ENTRY_TYPE.getKey(entry.codec()));
            if (id != null) {
                return id;
            }
        } catch (Throwable ignored) {
        }
        return ManagedRegistry.classKeyName(entry.getClass());
    }

    @Unique
    private static String safeNumberProviderTypeId(NumberProvider provider) {
        try {
            Identifier key = BuiltInRegistries.LOOT_NUMBER_PROVIDER_TYPE.getKey(provider.codec());
            if (key != null) {
                return key.toString();
            }
        } catch (Throwable ignored) {
        }
        return ManagedRegistry.classKeyName(provider.getClass());
    }
}
