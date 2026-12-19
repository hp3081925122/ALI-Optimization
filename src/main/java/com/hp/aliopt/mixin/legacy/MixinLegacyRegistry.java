package com.hp.aliopt.mixin.legacy;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ManagedRegistryAccess;
import com.yanny.aci.api.NumberConverter;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.manager.ManagedRegistry;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.ali.api.IServerRegistry;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.api.NumberModifier;
import com.yanny.ali.manager.AliServerRegistry;
import com.yanny.ali.plugin.common.nodes.MissingNode;
import com.yanny.ali.plugin.server.MissingTooltipUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;

/** ALI 2.6 独有的条目工厂、权重、子项和几率修饰器。 */
@Mixin(value = AliServerRegistry.class, remap = false)
public abstract class MixinLegacyRegistry {
    @Shadow
    @Final
    private static Logger LOGGER;

    @Shadow
    @Final
    private Set<String> loggedOnce;

    @Shadow
    @Final
    private ManagedRegistry<Class<?>, BiFunction<IServerUtils, LootItemCondition, List<LootItemCondition>>> conditionUnwrappers;

    @Shadow
    public abstract List<LootItemCondition> unwrapCondition(IServerUtils utils, LootItemCondition condition);

    @Unique
    private void aliopt$legacyLogOnce(String text, Throwable e) {
        if (this.loggedOnce.add(text)) {
            LOGGER.warn("{}: {}", text, e.getMessage(), e);
        }
    }

    @Unique
    private static final IServerRegistry.EntryFactory<LootPoolEntryContainer> ALIOPT_MISSING_ENTRY_FACTORY =
            (u, e, c, s, l, f, o) -> new MissingNode(MissingTooltipUtils.getMissingEntryTooltip(u, e).build());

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
    private ManagedRegistry<Class<?>, NumberModifier<LootItemCondition>> chanceModifiers;

    @Unique
    private final IdentityHashMap<IServerRegistry.EntryFactory<?>, IServerRegistry.EntryFactory<?>> aliopt$wrappedEntryFactories =
            new IdentityHashMap<>(32);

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
                    aliopt$legacyLogOnce("Failed to build entry for " + ManagedRegistry.classKeyName(e.getClass()) + ", showing it as unsupported", err);
                    return ALIOPT_MISSING_ENTRY_FACTORY.create(u, e, c, s, l, f, o);
                }
            };
            this.aliopt$wrappedEntryFactories.put(raw, wrapped);
        }
        cir.setReturnValue(wrapped);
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
            List<LootPoolEntryContainer> children = getter.apply(utils, entry);
            cir.setReturnValue(children != null ? children : Collections.emptyList());
        } catch (Throwable e) {
            aliopt$legacyLogOnce("Failed to build entry children for " + ManagedRegistry.classKeyName(entry.getClass()) + ", showing it as unsupported", e);
            cir.setReturnValue(Collections.emptyList());
        }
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
            String id = String.valueOf(BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(c.getType()));
            LOGGER.warn("Failed to apply chance modifier {}: {}", id, e.getMessage(), e);
            return NumberExpr.opaque(id);
        }
    }

    @Unique
    private static String safeEntryTypeId(LootPoolEntryContainer entry) {
        try {
            String id = String.valueOf(BuiltInRegistries.LOOT_POOL_ENTRY_TYPE.getKey(entry.getType()));
            if (id != null) {
                return id;
            }
        } catch (Throwable ignored) {
        }
        return ManagedRegistry.classKeyName(entry.getClass());
    }

    @Inject(method = "clearData", at = @At("TAIL"))
    private void aliopt$clearFactories(CallbackInfo ci) {
        this.aliopt$wrappedEntryFactories.clear();
    }
}
