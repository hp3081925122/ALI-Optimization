package com.hp.aliopt.mixin.client.jei;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.JeiIndexingHelper;
import com.yanny.ali.compatibility.common.TradeLootType;
import com.yanny.ali.jei.compatibility.jei.JeiTradeLoot;
import com.yanny.ali.jei.compatibility.jei.RecipeHolder;
import com.yanny.ali.platform.Services;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawablesView;
import mezz.jei.api.gui.widgets.IRecipeExtrasBuilder;
import mezz.jei.api.gui.widgets.IRecipeWidget;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.block.Block;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import oshi.util.tuples.Pair;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 优化 JEI 商人交易配方类（索引期跳过标题测量 + C6 槽位哈希直查）。
 */
@Mixin(value = JeiTradeLoot.class, remap = false)
public abstract class MixinJeiTradeLoot {
    @Unique
    private static final ThreadLocal<@Nullable Map<String, IRecipeSlotDrawable>> ALIOPT_TRADE_SLOTS = new ThreadLocal<>();
    @Inject(
            method = "setRecipe(Lmezz/jei/api/gui/builder/IRecipeLayoutBuilder;Lcom/yanny/ali/jei/compatibility/jei/RecipeHolder;Lmezz/jei/api/recipe/IFocusGroup;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void aliopt$fastIndexTradeSetRecipe(IRecipeLayoutBuilder builder, RecipeHolder<TradeLootType> recipe, IFocusGroup focuses, CallbackInfo ci) {
        if (!AlioptConfig.enableJeiIndexingOpt() || !JeiIndexingHelper.ignoresRenderOnly(builder)) {
            return;
        }
        TradeLootType trade = recipe.type();
        List<ItemStack> inputs = trade.inputs();
        if (!inputs.isEmpty()) {
            builder.addInvisibleIngredients(RecipeIngredientRole.INPUT).addItemStacks(inputs);
        }
        List<ItemStack> outputs = trade.outputs();
        if (!outputs.isEmpty()) {
            builder.addInvisibleIngredients(RecipeIngredientRole.OUTPUT).addItemStacks(outputs);
        }
        SpawnEggItem spawnEgg = Services.getPlatform().getSpawnEggItem(trade.entityType());
        if (spawnEgg != null) {
            builder.addSlot(RecipeIngredientRole.CATALYST).addItemLike(spawnEgg);
        }
        Set<Block> pois = trade.pois();
        for (Block poi : pois) {
            builder.addInputSlot().addItemLike(poi);
        }
        Set<Item> accepts = trade.accepts();
        for (Item item : accepts) {
            builder.addInputSlot().addItemLike(item);
        }
        ci.cancel();
    }

    @Inject(method = "getWidgets", at = @At("HEAD"))
    private void aliopt$buildTradeSlotIndex(
            IRecipeExtrasBuilder builder,
            TradeLootType recipe,
            CallbackInfoReturnable<Pair<List<IRecipeWidget>, List<IRecipeSlotDrawable>>> cir
    ) {
        if (!AlioptConfig.enableViewerCompatOpt()) {
            ALIOPT_TRADE_SLOTS.remove();
            return;
        }
        List<IRecipeSlotDrawable> slots = builder.getRecipeSlots().getSlots();
        HashMap<String, IRecipeSlotDrawable> map = new HashMap<>(Math.max(16, slots.size() * 2));
        for (int i = 0; i < slots.size(); ++i) {
            IRecipeSlotDrawable slot = slots.get(i);
            Optional<String> name = slot.getSlotName();
            if (name.isPresent()) {
                map.putIfAbsent(name.get(), slot);
            }
        }
        ALIOPT_TRADE_SLOTS.set(map);
    }

    @Inject(method = "getWidgets", at = @At("RETURN"))
    private void aliopt$clearTradeSlotIndex(
            IRecipeExtrasBuilder builder,
            TradeLootType recipe,
            CallbackInfoReturnable<Pair<List<IRecipeWidget>, List<IRecipeSlotDrawable>>> cir
    ) {
        ALIOPT_TRADE_SLOTS.remove();
    }

    @Redirect(
            method = "addSlotWidget",
            at = @At(value = "INVOKE", target = "Lmezz/jei/api/gui/ingredient/IRecipeSlotDrawablesView;findSlotByName(Ljava/lang/String;)Ljava/util/Optional;")
    )
    private static Optional<IRecipeSlotDrawable> aliopt$fastFindTradeSlot(IRecipeSlotDrawablesView view, String name) {
        Map<String, IRecipeSlotDrawable> map = ALIOPT_TRADE_SLOTS.get();
        if (map != null) {
            return Optional.ofNullable(map.get(name));
        }
        return view.findSlotByName(name);
    }
}
