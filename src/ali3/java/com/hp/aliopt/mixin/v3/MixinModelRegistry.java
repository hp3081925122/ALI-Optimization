package com.hp.aliopt.mixin.v3;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ManagedRegistryAccess;
import com.yanny.aci.manager.ManagedRegistry;
import com.yanny.ali.api.IServerRegistry;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.api.LootModel;
import com.yanny.ali.api.Prob;
import com.yanny.ali.manager.AliServerRegistry;
import com.yanny.ali.plugin.common.NodeUtils;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;

/** 不分配临时供应器，保留上游对缺失插件及失败处理器的隔离。 */
@Mixin(value = AliServerRegistry.class, remap = false)
public abstract class MixinModelRegistry {
    @Shadow @Final private static Logger LOGGER;
    @Shadow @Final private Set<String> loggedOnce;
    @Shadow @Final private ManagedRegistry<Class<?>, IServerRegistry.EntryExpander<?>> entryExpanders;
    @Shadow @Final private ManagedRegistry<Class<?>, BiFunction<IServerUtils, LootItemCondition, Prob>> conditionProbabilities;
    @Shadow public abstract List<LootItemCondition> unwrapCondition(IServerUtils utils, LootItemCondition condition);
    @Shadow public abstract <T extends LootItemCondition> Prob getConditionProbability(IServerUtils utils, T condition);

    @Unique
    private void aliopt$modelFailure(String kind, Object value, Throwable error) {
        String text = "Failed to build " + kind + " for " + ManagedRegistry.classKeyName(value.getClass()) + ", showing it as unsupported";
        if (this.loggedOnce.add(text)) {
            LOGGER.warn("{}: {}", text, error.getMessage(), error);
        }
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "expandEntry", at = @At("HEAD"), cancellable = true)
    private void aliopt$expand(IServerUtils utils, LootPoolEntryContainer entry, List<LootItemFunction> functions,
                               List<LootItemCondition> conditions, CallbackInfoReturnable<LootModel> cir) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        var entries = (ManagedRegistryAccess<Class<?>, IServerRegistry.EntryExpander<LootPoolEntryContainer>>) (Object) this.entryExpanders;
        var expander = entries.aliopt$getRaw(entry.getClass());
        if (expander != null) {
            try {
                LootModel result = expander.expand(utils, entry, functions, conditions);
                if (result != null) {
                    cir.setReturnValue(result);
                    return;
                }
            } catch (Throwable error) {
                aliopt$modelFailure("entry", entry, error);
            }
        }
        cir.setReturnValue(NodeUtils.getMissingModel(utils, entry, functions, conditions));
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "getConditionProbability", at = @At("HEAD"), cancellable = true)
    private void aliopt$probability(IServerUtils utils, LootItemCondition condition, CallbackInfoReturnable<Prob> cir) {
        if (!AlioptConfig.enableRegistryHotPathOpt()) {
            return;
        }
        List<LootItemCondition> parts = this.unwrapCondition(utils, condition);
        if (parts.size() != 1 || parts.get(0) != condition) {
            ArrayList<Prob> probabilities = new ArrayList<>(parts.size());
            for (LootItemCondition part : parts) {
                probabilities.add(this.getConditionProbability(utils, part));
            }
            cir.setReturnValue(Prob.and(probabilities));
            return;
        }
        var lookups = (ManagedRegistryAccess<Class<?>, BiFunction<IServerUtils, LootItemCondition, Prob>>) (Object) this.conditionProbabilities;
        var lookup = lookups.aliopt$getRaw(condition.getClass());
        if (lookup != null) {
            try {
                Prob result = lookup.apply(utils, condition);
                if (result != null) {
                    cir.setReturnValue(result);
                    return;
                }
            } catch (Throwable error) {
                aliopt$modelFailure("condition probability", condition, error);
            }
        }
        cir.setReturnValue(Prob.atom(utils.getConditionTooltip(utils, condition).build()));
    }
}
