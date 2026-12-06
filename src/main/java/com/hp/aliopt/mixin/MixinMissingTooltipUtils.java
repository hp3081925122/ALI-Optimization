package com.hp.aliopt.mixin;

import com.google.gson.JsonElement;
import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ParseOptHelper;
import com.yanny.aci.CommonLogUtils;
import com.yanny.aci.language.CoreLang;
import com.yanny.aci.tooltip.CoreTooltipUtils;
import com.yanny.aci.tooltip.TooltipBuilder;
import com.yanny.aci.tooltip.TooltipContext;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.configuration.AliConfig;
import com.yanny.ali.plugin.server.MissingTooltipUtils;
import com.yanny.ali.plugin.server.RegistriesTooltipUtils;
import com.yanny.ali.plugin.server.TooltipUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.storage.loot.entries.CompositeEntryBase;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 复用 1.20.1 MissingTooltipUtils 中每次调用都重新构造的三套 Deserializers Gson 序列化器单例，
 * 消除未注册模组条目/函数/条件自动探测时的重复 GsonBuilder 构建与适配器注册开销。
 */
@Mixin(value = MissingTooltipUtils.class, remap = false)
public abstract class MixinMissingTooltipUtils {
    @Inject(method = "getMissingEntryTooltip", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastMissingEntryTooltip(
            IServerUtils utils,
            LootPoolEntryContainer entry,
            CallbackInfoReturnable<TooltipBuilder> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        TooltipBuilder tooltip = RegistriesTooltipUtils.getEntryTypeTooltip(utils, entry.getType())
                .add(CoreTooltipUtils.getClassTooltip(entry.getClass()));
        try {
            JsonElement jsonElement = ParseOptHelper.getLootTableGson().toJsonTree(entry);
            tooltip.add(TooltipUtils.getJsonTooltip(utils, jsonElement));
        } catch (Throwable e) {
            if (((AliConfig) utils.getConfiguration()).logMoreStatistics) {
                CommonLogUtils.getLogger("ali").warn(
                        "Failed to get entry info from serialized data for {} in {}",
                        BuiltInRegistries.LOOT_POOL_ENTRY_TYPE.getKey(entry.getType()),
                        TooltipContext.get(),
                        e
                );
            }
            TooltipUtils.addObjectFields(utils, tooltip, entry, CompositeEntryBase.class);
        }
        cir.setReturnValue(tooltip.key(CoreLang.Utils.AUTO_DETECTED));
    }

    @Inject(method = "getMissingFunctionTooltip", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastMissingFunctionTooltip(
            IServerUtils utils,
            LootItemFunction function,
            CallbackInfoReturnable<TooltipBuilder> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        TooltipBuilder tooltip = RegistriesTooltipUtils.getFunctionTypeTooltip(utils, function.getType())
                .add(CoreTooltipUtils.getClassTooltip(function.getClass()));
        try {
            JsonElement jsonElement = ParseOptHelper.getFunctionGson().toJsonTree(function);
            tooltip.add(TooltipUtils.getJsonTooltip(utils, jsonElement));
        } catch (Throwable e) {
            if (((AliConfig) utils.getConfiguration()).logMoreStatistics) {
                CommonLogUtils.getLogger("ali").warn(
                        "Failed to get function info from serialized data for {} in {}",
                        BuiltInRegistries.LOOT_FUNCTION_TYPE.getKey(function.getType()),
                        TooltipContext.get(),
                        e
                );
            }
            TooltipUtils.addObjectFields(utils, tooltip, function, LootItemFunction.class);
        }
        cir.setReturnValue(tooltip.key(CoreLang.Utils.AUTO_DETECTED));
    }

    @Inject(method = "getMissingConditionTooltip", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastMissingConditionTooltip(
            IServerUtils utils,
            LootItemCondition condition,
            CallbackInfoReturnable<TooltipBuilder> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        TooltipBuilder tooltip = RegistriesTooltipUtils.getConditionTypeTooltip(utils, condition.getType())
                .add(CoreTooltipUtils.getClassTooltip(condition.getClass()));
        try {
            JsonElement jsonElement = ParseOptHelper.getConditionGson().toJsonTree(condition);
            tooltip.add(TooltipUtils.getJsonTooltip(utils, jsonElement));
        } catch (Throwable e) {
            if (((AliConfig) utils.getConfiguration()).logMoreStatistics) {
                CommonLogUtils.getLogger("ali").warn(
                        "Failed to get condition info from serialized data for {} in {}",
                        BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType()),
                        TooltipContext.get(),
                        e
                );
            }
            TooltipUtils.addObjectFields(utils, tooltip, condition, LootItemCondition.class);
        }
        cir.setReturnValue(tooltip.key(CoreLang.Utils.AUTO_DETECTED));
    }
}
