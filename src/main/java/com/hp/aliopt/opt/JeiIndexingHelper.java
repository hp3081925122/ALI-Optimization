package com.hp.aliopt.opt;

import com.hp.aliopt.Aliopt;
import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.mixin.accessor.CoreClientRegistryAccessor;
import com.yanny.ali.api.IDataNode;
import com.yanny.ali.api.IItemNode;
import com.yanny.ali.api.ListNode;
import com.yanny.ali.compatibility.common.IType;
import com.yanny.ali.manager.PluginManager;
import com.yanny.ali.plugin.Plugin;
import com.yanny.ali.plugin.common.nodes.AlternativesNode;
import com.yanny.ali.plugin.common.nodes.DynamicNode;
import com.yanny.ali.plugin.common.nodes.EmptyNode;
import com.yanny.ali.plugin.common.nodes.EntityLootTableNode;
import com.yanny.ali.plugin.common.nodes.GlobalLootModifierNode;
import com.yanny.ali.plugin.common.nodes.GroupNode;
import com.yanny.ali.plugin.common.nodes.ItemNode;
import com.yanny.ali.plugin.common.nodes.LootPoolNode;
import com.yanny.ali.plugin.common.nodes.LootTableNode;
import com.yanny.ali.plugin.common.nodes.MissingNode;
import com.yanny.ali.plugin.common.nodes.ModifiedNode;
import com.yanny.ali.plugin.common.nodes.ReferenceNode;
import com.yanny.ali.plugin.common.nodes.SequenceNode;
import com.yanny.ali.plugin.common.nodes.SlotNode;
import com.yanny.ali.plugin.common.trades.ItemsToItemsNode;
import com.yanny.ali.plugin.common.trades.TradeGroupNode;
import com.yanny.ali.plugin.common.trades.TradeLevelNode;
import com.yanny.ali.plugin.common.trades.TradeNode;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.builder.IRecipeSlotBuilder;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** 只优化配方索引的收集器，保留实际界面的布局、提示与点击行为。 */
public final class JeiIndexingHelper {
    private static final String SUPPLIER = "mezz.jei.library.gui.recipes.supplier.builder.IngredientSupplierBuilder";
    private static final Set<Class<?>> LISTS = Set.of(LootTableNode.class, EntityLootTableNode.class, LootPoolNode.class,
            GroupNode.class, SequenceNode.class, AlternativesNode.class, ModifiedNode.class, TradeNode.class,
            TradeGroupNode.class, TradeLevelNode.class);
    private static final Set<Class<?>> DECORATIONS = Set.of(EmptyNode.class, DynamicNode.class,
            GlobalLootModifierNode.class, MissingNode.class, SlotNode.class);
    private static volatile boolean initialized;
    private static Class<?> supplier;
    private static Field roles;
    private static boolean trace;
    private static int indexed;

    private JeiIndexingHelper() {
    }

    @SuppressWarnings("unchecked")
    public static boolean tryIndex(IRecipeLayoutBuilder builder, IType type) {
        if (builder == null) {
            return false;
        }
        Class<?> actual = builder.getClass();
        if (!initialized && SUPPLIER.equals(actual.getName())) {
            initialize(actual);
        }
        if (actual != supplier) {
            return false;
        }
        boolean render = true;
        if (roles != null) {
            try {
                if (!(roles.get(builder) instanceof Set<?> selected)) {
                    return false;
                }
                render = selected.contains(RecipeIngredientRole.RENDER_ONLY);
            } catch (IllegalAccessException ignored) {
                return false;
            }
        }
        // 先收集再写入，遇到第三方控件时可以完整回退，不会重复写入已遍历的槽位。
        ArrayList<IItemNode> items = null;
        if (render) {
            var registry = PluginManager.getInstance().clientRegistry;
            if (registry == null) {
                return false;
            }
            var widgets = (ManagedRegistryAccess<Identifier, ?>) (Object)
                    ((CoreClientRegistryAccessor) (Object) registry).aliopt$getWidgetMap();
            items = new ArrayList<>();
            if (!collect(type.entry(), widgets, items)) {
                return false;
            }
        }
        List<ItemStack> inputs = type.inputs();
        if (!inputs.isEmpty()) {
            builder.addInvisibleIngredients(RecipeIngredientRole.INPUT).addItemStacks(inputs);
        }
        List<ItemStack> outputs = type.outputs();
        if (!outputs.isEmpty()) {
            builder.addInvisibleIngredients(RecipeIngredientRole.OUTPUT).addItemStacks(outputs);
        }
        if (items != null && !items.isEmpty()) {
            IRecipeSlotBuilder slot = builder.addSlot(RecipeIngredientRole.RENDER_ONLY);
            for (IItemNode option : items) {
                addOption(slot, option);
            }
        }
        if (trace && (++indexed == 1 || (indexed & 511) == 0)) {
            Aliopt.LOGGER.info("[aliopt] Indexed {} JEI recipes without GUI layout (render ingredients={})", indexed, render);
        }
        return true;
    }

    private static boolean collect(IDataNode node, ManagedRegistryAccess<Identifier, ?> widgets, List<IItemNode> items) {
        Object factory = widgets.aliopt$findRaw(node.getId());
        if (factory == null || factory.getClass().getNestHost() != Plugin.class) {
            return false;
        }
        Class<?> kind = node.getClass();
        if (kind == ItemNode.class) {
            items.add((IItemNode) node);
            return true;
        }
        if (kind == ItemsToItemsNode.class) {
            ItemsToItemsNode trade = (ItemsToItemsNode) node;
            for (int i = 0; i < 3; ++i) {
                for (IDataNode option : trade.getSlotOptions(i)) {
                    if (!(option instanceof IItemNode item)) {
                        return false;
                    }
                    items.add(item);
                }
            }
            return true;
        }
        if (kind == ReferenceNode.class) {
            List<IDataNode> children = ((ReferenceNode) node).nodes();
            return children.isEmpty() || collect(children.get(0), widgets, items);
        }
        if (LISTS.contains(kind)) {
            for (IDataNode child : ((ListNode) node).nodes()) {
                if (!collect(child, widgets, items)) {
                    return false;
                }
            }
            return true;
        }
        return DECORATIONS.contains(kind);
    }

    @SuppressWarnings("unchecked")
    private static void addOption(IRecipeSlotBuilder slot, IItemNode option) {
        var entry = option.getItem();
        ItemStack stack = entry.left().orElse(null);
        if (stack != null) {
            slot.add(stack);
            return;
        }
        var tag = entry.right().orElseThrow();
        if (!tag.isFor(Registries.ITEM)) {
            slot.addItemStacks(option.getItems());
            return;
        }
        TagKey<Item> itemTag = (TagKey<Item>) (TagKey<?>) tag;
        slot.add(Ingredient.of(BuiltInRegistries.ITEM.get(itemTag)
                .map(set -> set.stream().map(Holder::value)).orElseGet(Stream::empty)));
    }

    private static synchronized void initialize(Class<?> actual) {
        if (initialized) {
            return;
        }
        try {
            // 旧接口按角色过滤，新接口将所有角色分别汇总到映射中。
            try {
                Field selected = actual.getDeclaredField("roles");
                selected.setAccessible(true);
                roles = selected;
            } catch (NoSuchFieldException noFilter) {
                if (!Map.class.isAssignableFrom(actual.getDeclaredField("ingredientSlotBuilders").getType())) {
                    return;
                }
            }
            supplier = actual;
            trace = AlioptConfig.enableDiagnosticTimingLog();
        } catch (ReflectiveOperationException | RuntimeException e) {
            Aliopt.LOGGER.debug("[aliopt] Using the standard JEI layout for an unknown ingredient collector", e);
        } finally {
            initialized = true;
        }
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
}
