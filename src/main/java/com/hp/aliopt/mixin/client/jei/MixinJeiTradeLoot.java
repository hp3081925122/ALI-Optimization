package com.hp.aliopt.mixin.client.jei;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.JeiIndexingHelper;
import com.yanny.ali.compatibility.common.TradeLootType;
import com.yanny.ali.jei.compatibility.jei.JeiTradeLoot;
import com.yanny.ali.jei.compatibility.jei.RecipeHolder;
import com.yanny.ali.platform.Services;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Set;

/**
 * 优化 JEI 进存档索引期的 JeiTradeLoot.setRecipe：
 * 跳过无用的 TraderHeader 字体宽度测量与坐标排版，直接向索引构建器注册 inputs/outputs/spawnEgg/pois/accepts。
 */
@Mixin(value = JeiTradeLoot.class, remap = false)
public abstract class MixinJeiTradeLoot {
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
}
