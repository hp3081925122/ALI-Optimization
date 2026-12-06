package com.hp.aliopt.mixin.client.jei;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.JeiIndexingHelper;
import com.yanny.ali.compatibility.common.IType;
import com.yanny.ali.jei.compatibility.jei.JeiBaseLoot;
import com.yanny.ali.jei.compatibility.jei.RecipeHolder;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawablesView;
import mezz.jei.api.gui.widgets.IRecipeExtrasBuilder;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.RandomAccess;

/**
 * 优化 JEI 战利品配方基类（既有索引期优化 + C6 真实界面打开优化）：
 * 1. 进存档索引期跳过 RENDER_ONLY 控件树布局并合并不可见输入/输出槽位。
 * 2. 真实打开界面时：将 LinkedList 槽位列表转为随机访问 ArrayList（消除 O(N^2) slotParams.get(i)）。
 * 3. setRecipe 构建的 Layout 暂存并交接给紧随其后的 createRecipeExtras 复用，消除双次控件树构建。
 * 4. createRecipeExtras 预建槽位名哈希表替代循环内线性 findSlotByName（消除第二处 O(N^2)）。
 * 5. 真实界面打开路径也合并不可见 INPUT / OUTPUT 槽位注册，避免大表逐物品创建数百个槽位构建器。
 */
@Mixin(value = JeiBaseLoot.class, remap = false)
public abstract class MixinJeiBaseLoot<T extends IType, V> {
    @Unique
    private boolean aliopt$inSetRecipe;

    @Unique
    @Nullable
    private IRecipeLayoutBuilder aliopt$currentBuilder;

    @Unique
    private final IdentityHashMap<RecipeHolder<T>, Object> aliopt$pendingLayouts = new IdentityHashMap<>(8);

    @Unique
    @Nullable
    private Map<String, IRecipeSlotDrawable> aliopt$slotByName;

    @Inject(
            method = "setRecipe(Lmezz/jei/api/gui/builder/IRecipeLayoutBuilder;Lcom/yanny/ali/jei/compatibility/jei/RecipeHolder;Lmezz/jei/api/recipe/IFocusGroup;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void aliopt$fastSetRecipeHead(IRecipeLayoutBuilder builder, RecipeHolder<T> recipe, IFocusGroup focuses, CallbackInfo ci) {
        if (AlioptConfig.enableJeiIndexingOpt() && JeiIndexingHelper.ignoresRenderOnly(builder)) {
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
            return;
        }
        if (AlioptConfig.enableViewerCompatOpt()) {
            this.aliopt$inSetRecipe = true;
            this.aliopt$currentBuilder = builder;
        }
    }

    @Inject(
            method = "setRecipe(Lmezz/jei/api/gui/builder/IRecipeLayoutBuilder;Lcom/yanny/ali/jei/compatibility/jei/RecipeHolder;Lmezz/jei/api/recipe/IFocusGroup;)V",
            at = @At("RETURN")
    )
    private void aliopt$onSetRecipeEnd(IRecipeLayoutBuilder builder, RecipeHolder<T> recipe, IFocusGroup focuses, CallbackInfo ci) {
        this.aliopt$inSetRecipe = false;
        this.aliopt$currentBuilder = null;
    }

    @Redirect(
            method = "setRecipe(Lmezz/jei/api/gui/builder/IRecipeLayoutBuilder;Lcom/yanny/ali/jei/compatibility/jei/RecipeHolder;Lmezz/jei/api/recipe/IFocusGroup;)V",
            at = @At(value = "INVOKE", target = "Lcom/yanny/ali/compatibility/common/IType;inputs()Ljava/util/List;")
    )
    private List<ItemStack> aliopt$batchGuiInputs(IType type) {
        IRecipeLayoutBuilder builder = this.aliopt$currentBuilder;
        List<ItemStack> inputs = type.inputs();
        if (AlioptConfig.enableViewerCompatOpt() && builder != null) {
            if (!inputs.isEmpty()) {
                builder.addInvisibleIngredients(RecipeIngredientRole.INPUT).addItemStacks(inputs);
            }
            return Collections.emptyList();
        }
        return inputs;
    }

    @Redirect(
            method = "setRecipe(Lmezz/jei/api/gui/builder/IRecipeLayoutBuilder;Lcom/yanny/ali/jei/compatibility/jei/RecipeHolder;Lmezz/jei/api/recipe/IFocusGroup;)V",
            at = @At(value = "INVOKE", target = "Lcom/yanny/ali/compatibility/common/IType;outputs()Ljava/util/List;")
    )
    private List<ItemStack> aliopt$batchGuiOutputs(IType type) {
        IRecipeLayoutBuilder builder = this.aliopt$currentBuilder;
        List<ItemStack> outputs = type.outputs();
        if (AlioptConfig.enableViewerCompatOpt() && builder != null) {
            if (!outputs.isEmpty()) {
                builder.addInvisibleIngredients(RecipeIngredientRole.OUTPUT).addItemStacks(outputs);
            }
            return Collections.emptyList();
        }
        return outputs;
    }

    @ModifyArg(
            method = "layout",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/yanny/ali/jei/compatibility/jei/JeiBaseLoot$Layout;<init>(Lcom/yanny/ali/jei/compatibility/jei/JeiWidgetWrapper;Ljava/util/List;)V"
            ),
            index = 1
    )
    private List<JeiBaseLoot.Holder> aliopt$ensureRandomAccessSlots(List<JeiBaseLoot.Holder> slots) {
        if (AlioptConfig.enableViewerCompatOpt() && !(slots instanceof RandomAccess)) {
            return new ArrayList<>(slots);
        }
        return slots;
    }

    @Inject(method = "layout", at = @At("HEAD"), cancellable = true)
    private void aliopt$reusePendingLayout(RecipeHolder<T> recipe, CallbackInfoReturnable<Object> cir) {
        if (AlioptConfig.enableViewerCompatOpt() && !this.aliopt$inSetRecipe && !this.aliopt$pendingLayouts.isEmpty()) {
            Object cached = this.aliopt$pendingLayouts.remove(recipe);
            if (cached != null) {
                cir.setReturnValue(cached);
            }
        }
    }

    @Inject(method = "layout", at = @At("RETURN"))
    private void aliopt$capturePendingLayout(RecipeHolder<T> recipe, CallbackInfoReturnable<Object> cir) {
        if (AlioptConfig.enableViewerCompatOpt() && this.aliopt$inSetRecipe && cir.getReturnValue() != null) {
            if (this.aliopt$pendingLayouts.size() >= 16) {
                this.aliopt$pendingLayouts.clear();
            }
            this.aliopt$pendingLayouts.put(recipe, cir.getReturnValue());
        }
    }

    @Inject(
            method = "createRecipeExtras(Lmezz/jei/api/gui/widgets/IRecipeExtrasBuilder;Lcom/yanny/ali/jei/compatibility/jei/RecipeHolder;Lmezz/jei/api/recipe/IFocusGroup;)V",
            at = @At("HEAD")
    )
    private void aliopt$buildSlotIndex(IRecipeExtrasBuilder builder, RecipeHolder<T> recipe, IFocusGroup focuses, CallbackInfo ci) {
        if (!AlioptConfig.enableViewerCompatOpt()) {
            this.aliopt$slotByName = null;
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
        this.aliopt$slotByName = map;
    }

    @Inject(
            method = "createRecipeExtras(Lmezz/jei/api/gui/widgets/IRecipeExtrasBuilder;Lcom/yanny/ali/jei/compatibility/jei/RecipeHolder;Lmezz/jei/api/recipe/IFocusGroup;)V",
            at = @At("RETURN")
    )
    private void aliopt$clearSlotIndex(IRecipeExtrasBuilder builder, RecipeHolder<T> recipe, IFocusGroup focuses, CallbackInfo ci) {
        this.aliopt$slotByName = null;
    }

    @Redirect(
            method = "createRecipeExtras(Lmezz/jei/api/gui/widgets/IRecipeExtrasBuilder;Lcom/yanny/ali/jei/compatibility/jei/RecipeHolder;Lmezz/jei/api/recipe/IFocusGroup;)V",
            at = @At(value = "INVOKE", target = "Lmezz/jei/api/gui/ingredient/IRecipeSlotDrawablesView;findSlotByName(Ljava/lang/String;)Ljava/util/Optional;")
    )
    private Optional<IRecipeSlotDrawable> aliopt$fastFindSlotByName(IRecipeSlotDrawablesView view, String name) {
        Map<String, IRecipeSlotDrawable> map = this.aliopt$slotByName;
        if (map != null) {
            return Optional.ofNullable(map.get(name));
        }
        return view.findSlotByName(name);
    }
}
