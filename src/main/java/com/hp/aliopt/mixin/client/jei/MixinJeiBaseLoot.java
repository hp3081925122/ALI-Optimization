package com.hp.aliopt.mixin.client.jei;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.JeiIndexingHelper;
import com.yanny.ali.compatibility.common.IType;
import com.yanny.ali.jei.compatibility.jei.JeiBaseLoot;
import com.yanny.ali.jei.compatibility.jei.RecipeHolder;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * 优化 JEI 进存档索引期的 JeiBaseLoot.setRecipe：
 * 当 JEI 传入仅采集 INPUT/OUTPUT/CATALYST 的 IngredientSupplierBuilder 时，跳过耗时的完整控件树 layout() 与
 * 全部会被丢弃的 RENDER_ONLY 槽位构建，并批量注册不可见输入/输出原料。打开真实 JEI 配方界面时仍完全执行原版布局逻辑。
 */
@Mixin(value = JeiBaseLoot.class, remap = false)
public abstract class MixinJeiBaseLoot<T extends IType, V> {
    @Inject(
            method = "setRecipe(Lmezz/jei/api/gui/builder/IRecipeLayoutBuilder;Lcom/yanny/ali/jei/compatibility/jei/RecipeHolder;Lmezz/jei/api/recipe/IFocusGroup;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void aliopt$fastIndexSetRecipe(IRecipeLayoutBuilder builder, RecipeHolder<T> recipe, IFocusGroup focuses, CallbackInfo ci) {
        if (!AlioptConfig.enableJeiIndexingOpt() || !JeiIndexingHelper.ignoresRenderOnly(builder)) {
            return;
        }
        T type = recipe.type();
        List<ItemStack> inputs = type.inputs();
        if (!inputs.isEmpty()) {
            builder.addInvisibleIngredients(RecipeIngredientRole.INPUT).addItemStacks(inputs);
        }
        List<ItemStack> outputs = type.outputs();
        if (!outputs.isEmpty()) {
            builder.addInvisibleIngredients(RecipeIngredientRole.OUTPUT).addItemStacks(outputs);
        }
        ci.cancel();
    }
}
