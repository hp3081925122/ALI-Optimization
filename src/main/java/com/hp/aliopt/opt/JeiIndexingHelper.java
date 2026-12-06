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
 * 客户端 JEI 索引期优化辅助工具：
 * 识别 JEI 配方索引期传入的 IngredientSupplierBuilder，跳过无用的 RENDER_ONLY 控件树布局与重复槽位构建。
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
     * 判断当前传入 setRecipe 的 IRecipeLayoutBuilder 是否处于 JEI 配方索引期且无需构建 RENDER_ONLY 控件树：
     * - JEI 15.x 索引期使用 IngredientSupplierBuilder（不含 roles 字段），渲染期使用 RecipeLayoutBuilder；
     *   ALI 已将全部输入输出物品注册为不可见 INPUT/OUTPUT，RENDER_ONLY 槽位不参与任何 R/U 配方查询。
     * - 若检测到高版本/移植版 JEI 存在 roles 字段，则额外校验其中不包含 RENDER_ONLY。
     */
    public static boolean ignoresRenderOnly(IRecipeLayoutBuilder builder) {
        if (builder == null) {
            return false;
        }
        if (!reflectionInitialized) {
            initReflection(builder.getClass().getClassLoader());
        }
        Class<?> targetClass = ingredientSupplierBuilderClass;
        if (targetClass == null || !targetClass.isInstance(builder)) {
            return false;
        }
        Field field = rolesField;
        if (field == null) {
            return true;
        }
        try {
            Object rawRoles = field.get(builder);
            if (rawRoles instanceof Set<?> roleSet) {
                return !roleSet.contains(RecipeIngredientRole.RENDER_ONLY);
            }
        } catch (Throwable ignored) {
            return false;
        }
        return true;
    }

    /**
     * 包装物品可见性判定谓词：对无 NBT 标签的普通物品按 Item 引用做单次解析期缓存。
     */
    public static Predicate<ItemStack> memoizeVisibility(Predicate<ItemStack> delegate) {
        IdentityHashMap<Item, Boolean> cache = new IdentityHashMap<>(2048);
        return stack -> {
            if (stack == null || stack.isEmpty()) {
                return true;
            }
            if (!stack.hasTag()) {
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
            ingredientSupplierBuilderClass = clazz;
            try {
                Field field = clazz.getDeclaredField("roles");
                field.setAccessible(true);
                rolesField = field;
            } catch (NoSuchFieldException ignored) {
                // JEI 15.x IngredientSupplierBuilder 无 roles 字段，直接以类型匹配判定索引期
                rolesField = null;
            }
        } catch (Throwable t) {
            Aliopt.LOGGER.debug("[aliopt] JEI IngredientSupplierBuilder reflection unavailable, falling back to vanilla setRecipe: {}", t.getMessage());
            ingredientSupplierBuilderClass = null;
            rolesField = null;
        } finally {
            reflectionInitialized = true;
        }
    }
}
