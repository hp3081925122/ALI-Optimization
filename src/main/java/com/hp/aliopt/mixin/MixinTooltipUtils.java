package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.EnchantRandomlyFunctionAccessor;
import com.hp.aliopt.mixin.accessor.LootItemConditionalFunctionAccessor;
import com.hp.aliopt.opt.ParseOptHelper;
import com.yanny.aci.api.NumberExpr;
import com.yanny.aci.tooltip.TooltipBuilder;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.plugin.server.TooltipUtils;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.storage.loot.functions.EnchantRandomlyFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Field;
import java.util.List;

/**
 * 优化 1.20.1 TooltipUtils：缓存反射字段列表、不可变幸运变量单例，以及 enchant_randomly 附魔扫描 2 项短路与按物品缓存。
 */
@Mixin(value = TooltipUtils.class, remap = false)
public abstract class MixinTooltipUtils {
    @Inject(method = "luck", at = @At("HEAD"), cancellable = true)
    private static void aliopt$cachedLuck(CallbackInfoReturnable<NumberExpr.Var> cir) {
        if (AlioptConfig.enableParseAndEncodeOpt()) {
            cir.setReturnValue(ParseOptHelper.LUCK_VAR);
        }
    }

    @Inject(method = "applyEnchantRandomlyItemStackModifier", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastEnchantRandomlyModifier(
            IServerUtils ignoredUtils,
            EnchantRandomlyFunction function,
            ItemStack itemStack,
            CallbackInfoReturnable<ItemStack> cir
    ) {
        if (!AlioptConfig.enableParseAndEncodeOpt()) {
            return;
        }
        if (itemStack.isEnchantable()
                && ((LootItemConditionalFunctionAccessor) (Object) function).aliopt$getPredicates().length == 0) {
            boolean isBook = itemStack.is(Items.BOOK);
            List<Enchantment> configured = ((EnchantRandomlyFunctionAccessor) (Object) function).aliopt$getEnchantments();

            Enchantment unique = null;
            if (!configured.isEmpty()) {
                if (configured.size() == 1) {
                    unique = configured.get(0);
                }
            } else {
                unique = ParseOptHelper.findUniqueRandomEnchantment(itemStack, isBook).orElse(null);
            }

            if (unique != null && unique.getMinLevel() == unique.getMaxLevel()) {
                itemStack.enchant(unique, unique.getMaxLevel());
                cir.setReturnValue(itemStack);
                return;
            }
            if (isBook) {
                cir.setReturnValue(Items.ENCHANTED_BOOK.getDefaultInstance());
                return;
            }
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
}
