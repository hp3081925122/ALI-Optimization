package com.hp.aliopt.opt;

import com.hp.aliopt.Aliopt;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Field;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 客户端 JEI 索引期优化辅助工具：识别仅采集非 RENDER_ONLY 角色的 IngredientSupplierBuilder，并提供物品可见性缓存。
 */
public final class JeiIndexingHelper {
    private static final String INGREDIENT_SUPPLIER_BUILDER_CLASS =
            "mezz.jei.library.gui.recipes.supplier.builder.IngredientSupplierBuilder";

    private static volatile boolean reflectionInitialized;
    private static Class<?> ingredientSupplierBuilderClass;
    private static Field rolesField;

    private JeiIndexingHelper() {
    }

    /**
     * 判断当前传入 setRecipe 的 IRecipeLayoutBuilder 是否会忽略所有 RENDER_ONLY 槽位。
     * 在 JEI 19.x 的 JeiStarter 进存档索引期，RecipeManagerInternal 仅关心 INPUT/OUTPUT/CATALYST，
     * 传入的 IngredientSupplierBuilder 会直接丢弃 RENDER_ONLY 槽位。
     */
    public static boolean ignoresRenderOnly(IRecipeLayoutBuilder builder) {
        if (builder == null) {
            return false;
        }
        if (!reflectionInitialized) {
            initReflection(builder.getClass().getClassLoader());
        }
        Class<?> targetClass = ingredientSupplierBuilderClass;
        Field field = rolesField;
        if (targetClass == null || field == null || !targetClass.isInstance(builder)) {
            return false;
        }
        try {
            Object rawRoles = field.get(builder);
            if (rawRoles instanceof Set<?> roleSet) {
                return !roleSet.contains(RecipeIngredientRole.RENDER_ONLY);
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }

    /**
     * 包装物品可见性判定谓词：对无自定义组件补丁的普通物品按 Item 引用做单次解析期缓存。
     */
    public static Predicate<ItemStack> memoizeVisibility(Predicate<ItemStack> delegate) {
        IdentityHashMap<Item, Boolean> cache = new IdentityHashMap<>(2048);
        return stack -> {
            if (stack == null || stack.isEmpty()) {
                return true;
            }
            if (stack.getComponentsPatch().isEmpty()) {
                Item item = stack.getItem();
                Boolean cached = cache.get(item);
                if (cached != null) {
                    return cached;
                }
                boolean visible = delegate.test(stack);
                cache.put(item, visible);
                return visible;
            }
            return delegate.test(stack);
        };
    }

    private static synchronized void initReflection(ClassLoader loader) {
        if (reflectionInitialized) {
            return;
        }
        try {
            Class<?> clazz = Class.forName(INGREDIENT_SUPPLIER_BUILDER_CLASS, false, loader);
            Field field = clazz.getDeclaredField("roles");
            field.setAccessible(true);
            ingredientSupplierBuilderClass = clazz;
            rolesField = field;
        } catch (Throwable t) {
            Aliopt.LOGGER.debug("[aliopt] JEI IngredientSupplierBuilder reflection unavailable, falling back to vanilla setRecipe: {}", t.getMessage());
            ingredientSupplierBuilderClass = null;
            rolesField = null;
        } finally {
            reflectionInitialized = true;
        }
    }
}
