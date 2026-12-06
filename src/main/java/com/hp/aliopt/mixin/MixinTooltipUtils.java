package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.EnchantRandomlyFunctionAccessor;
import com.hp.aliopt.opt.ParseOptHelper;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.tooltip.TooltipBuilder;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.plugin.server.TooltipUtils;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.storage.loot.functions.EnchantRandomlyFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;

/**
 * 优化 TooltipUtils：缓存反射字段列表、最大附魔等级变量、不可变幸运变量单例，以及 enchant_randomly 附魔扫描短路与缓存。
 */
@Mixin(value = TooltipUtils.class, remap = false)
public abstract class MixinTooltipUtils {
    @Inject(method = "getItemStack", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastEmptyGetItemStack(
            IServerUtils utils,
            ItemStack itemStack,
            List<LootItemFunction> functions,
            CallbackInfoReturnable<ItemStack> cir
    ) {
        if (AlioptConfig.enableParseAndEncodeOpt() && functions.isEmpty()) {
            cir.setReturnValue(itemStack);
        }
    }

    @Inject(method = "luck", at = @At("HEAD"), cancellable = true)
    private static void aliopt$cachedLuck(CallbackInfoReturnable<NumberExpr.Var> cir) {
        if (AlioptConfig.enableParseAndEncodeOpt()) {
            cir.setReturnValue(ParseOptHelper.LUCK_VAR);
        }
    }

    @Inject(method = "anyEnchantmentLevel", at = @At("HEAD"), cancellable = true)
    private static void aliopt$cachedAnyEnchantmentLevel(IServerUtils utils, CallbackInfoReturnable<NumberExpr> cir) {
        if (AlioptConfig.enableParseAndEncodeOpt()) {
            cir.setReturnValue(ParseOptHelper.getAnyEnchantmentLevel(utils));
        }
    }

    @Inject(method = "applyEnchantRandomlyItemStackModifier", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastEnchantRandomlyModifier(
            IServerUtils utils,
            EnchantRandomlyFunction function,
            ItemStack itemStack,
            CallbackInfoReturnable<ItemStack> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        if (itemStack.isEnchantable() && !TooltipUtils.isConditional(function)) {
            boolean isBook = itemStack.is(Items.BOOK);
            EnchantRandomlyFunctionAccessor accessor = (EnchantRandomlyFunctionAccessor) (Object) function;
            boolean compatible = !isBook && accessor.aliopt$isOnlyCompatible();
            Optional<HolderSet<Enchantment>> options = accessor.aliopt$getOptions();

            Holder<Enchantment> uniqueHolder = null;
            if (options.isPresent()) {
                HolderSet<Enchantment> set = options.get();
                if (set.size() == 1) {
                    uniqueHolder = set.get(0);
                }
            } else {
                uniqueHolder = ParseOptHelper.findUniqueRandomEnchantment(utils, itemStack, compatible).orElse(null);
            }

            if (uniqueHolder != null) {
                Enchantment ench = uniqueHolder.value();
                if (ench.getMinLevel() == ench.getMaxLevel()) {
                    itemStack.enchant(uniqueHolder, ench.getMaxLevel());
                    cir.setReturnValue(itemStack);
                    return;
                }
            }
            if (isBook) {
                cir.setReturnValue(Items.ENCHANTED_BOOK.getDefaultInstance());
                return;
            }
            itemStack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        }
        cir.setReturnValue(itemStack);
    }

    @Inject(method = "addObjectFields", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastAddObjectFields(
            IServerUtils utils,
            TooltipBuilder tooltip,
            Object object,
            Class<?> baseClass,
            CallbackInfo ci
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        Class<?> clazz = object.getClass();
        if (clazz.isEnum()) {
            ci.cancel();
            return;
        }
        List<Field> fields = ParseOptHelper.getCachedInstanceFields(clazz, baseClass);
        for (int i = 0; i < fields.size(); ++i) {
            Field f = fields.get(i);
            try {
                Object obj = f.get(object);
                String key = f.getName();
                TooltipBuilder builder = utils.getValueTooltip(utils, obj);
                if (builder.hasKey()) {
                    tooltip.add(TooltipBuilder.array(b -> b.add(builder).rawKey(key)));
                } else {
                    tooltip.add(builder.rawKey(key));
                }
            } catch (IllegalAccessException e) {
                throw new RuntimeException(e);
            }
        }
        ci.cancel();
    }

    @Inject(method = "conditional", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastConditional(
            IServerUtils utils,
            NumberExpr original,
            NumberExpr modified,
            List<LootItemCondition> predicates,
            List<TooltipNode> conditions,
            CallbackInfoReturnable<NumberExpr> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        boolean allConstantChance = true;
        double probability = 1.0;
        for (int i = 0; i < predicates.size(); ++i) {
            List<LootItemCondition> unwrapped = utils.unwrapCondition(utils, predicates.get(i));
            for (int j = 0; j < unwrapped.size(); ++j) {
                LootItemCondition leaf = unwrapped.get(j);
                if (leaf instanceof LootItemRandomChanceCondition rand && rand.chance() instanceof ConstantValue cv) {
                    probability *= cv.value();
                } else {
                    allConstantChance = false;
                    break;
                }
            }
            if (!allConstantChance) {
                break;
            }
        }
        if (allConstantChance) {
            if (probability >= 1.0) {
                cir.setReturnValue(modified);
                return;
            }
            if (probability <= 0.0) {
                cir.setReturnValue(original);
                return;
            }
            cir.setReturnValue(NumberExpr.weighted(List.of(
                    new NumberExpr.WeightedEntry(probability, modified),
                    new NumberExpr.WeightedEntry(1.0 - probability, original)
            )));
            return;
        }
        TooltipNode condition = TooltipBuilder.array(b -> {
            for (int i = 0; i < predicates.size(); ++i) {
                b.add(utils.getConditionTooltip(utils, predicates.get(i)));
            }
        }).build();
        int index = -1;
        if (condition != TooltipNode.empty()) {
            index = conditions.size();
            conditions.add(condition);
        }
        cir.setReturnValue(NumberExpr.cond(List.of(new NumberExpr.Branch(index, modified)), original));
    }
}
