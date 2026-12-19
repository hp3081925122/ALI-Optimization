package com.hp.aliopt.opt;

import com.google.gson.Gson;
import com.yanny.aci.api.NumberExpr;
import com.yanny.ali.plugin.server.TooltipUtils;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.storage.loot.Deserializers;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 战利品节点解析、编码与客户端解码热路径的轻量缓存辅助：
 * 所有与注册表/数据包相关的缓存均严格随解析周期清理，不常驻过期引用。
 */
public final class ParseOptHelper {
    /** 复用的不可变幸运变量常量，避免每次 NodeUtils.toFloat / luckBased 反复创建 */
    public static final NumberExpr.Var LUCK_VAR = new NumberExpr.Var(TooltipUtils.LUCK, List.of(), -1.0, 4.0);

    /** 进程级反射字段列表缓存（JVM 类结构不可变） */
    private static final ConcurrentHashMap<FieldCacheKey, List<Field>> REFLECT_FIELDS_CACHE = new ConcurrentHashMap<>(256);

    /** 线程局部的标签物品展开缓存，仅在服务端解析或客户端解码作用域内生效 */
    private static final ThreadLocal<Map<TagKey<?>, Item[]>> TAG_ITEM_CACHE = new ThreadLocal<>();

    /** 服务端解析期缓存：ignoredPredicateConditions 列表对应的 HashSet */
    private static volatile List<ResourceLocation> cachedIgnoredListRef;
    private static volatile int cachedIgnoredListSize = -1;
    private static volatile Set<ResourceLocation> cachedIgnoredSet = Collections.emptySet();

    /** 服务端解析期缓存：全部可发现附魔列表 */
    private static volatile List<Enchantment> cachedDiscoverableEnchantments;
    private static volatile int cachedEnchantmentRegistrySize = -1;

    /** 服务端解析期缓存：无 NBT 物品在 enchant_randomly 未指定列表时的唯一附魔匹配结果 */
    private static final Map<Item, Optional<Enchantment>> ENCHANT_SINGLE_MATCH_CACHE =
            Collections.synchronizedMap(new IdentityHashMap<>(512));

    /** 1.20.1 MissingTooltipUtils 复用的无状态 Gson 序列化器单例 */
    private static volatile Gson cachedLootTableGson;
    private static volatile Gson cachedFunctionGson;
    private static volatile Gson cachedConditionGson;

    private ParseOptHelper() {
    }

    /**
     * 开启当前线程的标签展开缓存作用域。
     */
    public static void beginTagCache() {
        TAG_ITEM_CACHE.set(new HashMap<>(128));
    }

    /**
     * 关闭并释放当前线程的标签展开缓存作用域。
     */
    public static void endTagCache() {
        TAG_ITEM_CACHE.remove();
    }

    /**
     * 清理全部服务端单次构建期缓存（随 AliServerRegistry.clearCaches 调用）。
     */
    public static void clearServerCaches() {
        TAG_ITEM_CACHE.remove();
        LootApi.INSTANCE.clearParseCaches();
        cachedIgnoredListRef = null;
        cachedIgnoredListSize = -1;
        cachedIgnoredSet = Collections.emptySet();
        cachedDiscoverableEnchantments = null;
        cachedEnchantmentRegistrySize = -1;
        ENCHANT_SINGLE_MATCH_CACHE.clear();
    }

    /**
     * 获取 ignoredPredicateConditions 的 O(1) 哈希集合视图。
     */
    public static Set<ResourceLocation> getIgnoredPredicateSet(List<ResourceLocation> list) {
        if (list.isEmpty()) {
            return Collections.emptySet();
        }
        int size = list.size();
        if (list == cachedIgnoredListRef && size == cachedIgnoredListSize) {
            return cachedIgnoredSet;
        }
        HashSet<ResourceLocation> set = new HashSet<>(size * 2);
        set.addAll(list);
        cachedIgnoredSet = set;
        cachedIgnoredListRef = list;
        cachedIgnoredListSize = size;
        return set;
    }

    /**
     * 计算 TagKey 中所有非空物品的最大堆叠上限，避免 1.20.1 getCountLimit 每次展开完整 ItemStack 列表。
     */
    public static int getTagMaxStackSize(TagKey<? extends ItemLike> tag) {
        Map<TagKey<?>, Item[]> cache = TAG_ITEM_CACHE.get();
        Item[] items = cache != null ? cache.get(tag) : null;
        if (items == null) {
            items = resolveTagItemsUncached(tag);
            if (cache != null) {
                cache.put(tag, items);
            }
        }
        int max = 0;
        for (int i = 0; i < items.length; ++i) {
            ItemStack stack = items[i].getDefaultInstance();
            if (!stack.isEmpty()) {
                int s = stack.getMaxStackSize();
                if (s > max) {
                    max = s;
                }
            }
        }
        return max;
    }

    /**
     * 将 TagKey 展开为共享不可变 ItemStack 列表（供写时复制 ItemNode 复用）。
     */
    public static List<ItemStack> resolveTagToSharedStacks(TagKey<? extends ItemLike> tag) {
        Map<TagKey<?>, Item[]> cache = TAG_ITEM_CACHE.get();
        Item[] items = cache != null ? cache.get(tag) : null;
        if (items == null) {
            items = resolveTagItemsUncached(tag);
            if (cache != null) {
                cache.put(tag, items);
            }
        }
        if (items.length == 0) {
            return Collections.emptyList();
        }
        ItemStack[] arr = new ItemStack[items.length];
        int count = 0;
        for (int i = 0; i < items.length; ++i) {
            ItemStack stack = items[i].getDefaultInstance();
            if (!stack.isEmpty()) {
                arr[count++] = stack;
            }
        }
        if (count == 0) {
            return Collections.emptyList();
        }
        if (count == 1) {
            return Collections.singletonList(arr[0]);
        }
        if (count != arr.length) {
            ItemStack[] trimmed = new ItemStack[count];
            System.arraycopy(arr, 0, trimmed, 0, count);
            return List.of(trimmed);
        }
        return List.of(arr);
    }

    /**
     * 将 TagKey 展开为可变 ItemStack 列表，并在作用域内复用去重后的 Item 数组。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static List<ItemStack> resolveTagToStacks(TagKey<? extends ItemLike> tag) {
        Map<TagKey<?>, Item[]> cache = TAG_ITEM_CACHE.get();
        Item[] items = cache != null ? cache.get(tag) : null;
        if (items == null) {
            items = resolveTagItemsUncached(tag);
            if (cache != null) {
                cache.put(tag, items);
            }
        }
        if (items.length == 0) {
            return new ArrayList<>(0);
        }
        ArrayList<ItemStack> result = new ArrayList<>(items.length);
        for (int i = 0; i < items.length; ++i) {
            ItemStack stack = items[i].getDefaultInstance();
            if (!stack.isEmpty()) {
                result.add(stack);
            }
        }
        return result;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Item[] resolveTagItemsUncached(TagKey<? extends ItemLike> tag) {
        Registry registry = BuiltInRegistries.REGISTRY.get(tag.registry().location());
        if (registry == null) {
            return new Item[0];
        }
        Optional<HolderSet.Named<?>> opt = registry.getTag(tag);
        if (opt.isEmpty()) {
            return new Item[0];
        }
        HolderSet.Named<?> holders = opt.get();
        LinkedHashSet<Item> unique = new LinkedHashSet<>(holders.size());
        for (Holder<?> holder : holders) {
            Object value = holder.value();
            if (value instanceof ItemLike itemLike) {
                Item item = itemLike.asItem();
                if (!item.getDefaultInstance().isEmpty()) {
                    unique.add(item);
                }
            }
        }
        return unique.toArray(new Item[0]);
    }

    /**
     * 缓存反射字段列表并预先执行 setAccessible，加速 TooltipUtils.addObjectFields。
     */
    public static List<Field> getCachedInstanceFields(Class<?> clazz, Class<?> baseClass) {
        FieldCacheKey key = new FieldCacheKey(clazz, baseClass);
        List<Field> cached = REFLECT_FIELDS_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        ArrayList<Field> fields = new ArrayList<>();
        for (Class<?> cur = clazz; cur != null && cur != baseClass && cur != Object.class; cur = cur.getSuperclass()) {
            Field[] declared = cur.getDeclaredFields();
            for (int i = 0; i < declared.length; ++i) {
                Field f = declared[i];
                if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    fields.add(f);
                } catch (Throwable ignored) {
                    // 跳过不可访问的受限字段，保持原有容错行为
                }
            }
        }
        List<Field> result = fields.isEmpty() ? Collections.emptyList() : List.copyOf(fields);
        REFLECT_FIELDS_CACHE.put(key, result);
        return result;
    }

    /**
     * 获取当前附魔注册表中全部 isDiscoverable() 为真的附魔列表（单次解析周期内仅收集一次）。
     */
    private static List<Enchantment> getDiscoverableEnchantments() {
        int size = BuiltInRegistries.ENCHANTMENT.size();
        List<Enchantment> cached = cachedDiscoverableEnchantments;
        if (cached != null && cachedEnchantmentRegistrySize == size) {
            return cached;
        }
        ArrayList<Enchantment> list = new ArrayList<>(size);
        for (Enchantment enchantment : BuiltInRegistries.ENCHANTMENT) {
            if (enchantment.isDiscoverable()) {
                list.add(enchantment);
            }
        }
        if (cachedEnchantmentRegistrySize != size) {
            ENCHANT_SINGLE_MATCH_CACHE.clear();
        }
        List<Enchantment> immutable = List.copyOf(list);
        cachedDiscoverableEnchantments = immutable;
        cachedEnchantmentRegistrySize = size;
        return immutable;
    }

    /**
     * 查找 enchant_randomly 在未指定列表时是否恰好匹配唯一一个可发现附魔：
     * - 当 isBook 为 true 时按可发现附魔总数 O(1) 判定；
     * - 当 isBook 为 false 时匹配到第 2 个即刻短路停止，并对无 NBT 物品按 Item 缓存结果。
     */
    public static Optional<Enchantment> findUniqueRandomEnchantment(ItemStack itemStack, boolean isBook) {
        List<Enchantment> discoverable = getDiscoverableEnchantments();
        if (isBook) {
            return discoverable.size() == 1 ? Optional.of(discoverable.get(0)) : Optional.empty();
        }
        boolean cacheable = !itemStack.hasTag();
        if (cacheable) {
            Optional<Enchantment> cached = ENCHANT_SINGLE_MATCH_CACHE.get(itemStack.getItem());
            if (cached != null) {
                return cached;
            }
        }
        Enchantment unique = null;
        for (int i = 0; i < discoverable.size(); ++i) {
            Enchantment enchantment = discoverable.get(i);
            if (enchantment.canEnchant(itemStack)) {
                if (unique != null) {
                    // 命中第 2 个可附魔项，必然不满足 size == 1，立即短路
                    unique = null;
                    break;
                }
                unique = enchantment;
            }
        }
        Optional<Enchantment> result = Optional.ofNullable(unique);
        if (cacheable) {
            ENCHANT_SINGLE_MATCH_CACHE.put(itemStack.getItem(), result);
        }
        return result;
    }

    /**
     * 复用 1.20.1 战利品条目 Gson 序列化器，避免 MissingTooltipUtils 每次调用重新构建 GsonBuilder。
     */
    public static Gson getLootTableGson() {
        Gson cached = cachedLootTableGson;
        if (cached == null) {
            cached = Deserializers.createLootTableSerializer().create();
            cachedLootTableGson = cached;
        }
        return cached;
    }

    /**
     * 复用 1.20.1 战利品函数 Gson 序列化器。
     */
    public static Gson getFunctionGson() {
        Gson cached = cachedFunctionGson;
        if (cached == null) {
            cached = Deserializers.createFunctionSerializer().create();
            cachedFunctionGson = cached;
        }
        return cached;
    }

    /**
     * 复用 1.20.1 战利品条件 Gson 序列化器。
     */
    public static Gson getConditionGson() {
        Gson cached = cachedConditionGson;
        if (cached == null) {
            cached = Deserializers.createConditionSerializer().create();
            cachedConditionGson = cached;
        }
        return cached;
    }

    private record FieldCacheKey(Class<?> clazz, Class<?> baseClass) {
    }
}
