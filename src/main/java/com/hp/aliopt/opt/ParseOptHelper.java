package com.hp.aliopt.opt;

import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.yanny.aci.api.NumberExpr;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.plugin.server.TooltipUtils;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.ItemLike;
import org.jetbrains.annotations.Nullable;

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

    /** 服务端解析期缓存：RegistryOps<JsonElement> */
    private static volatile HolderLookup.Provider cachedOpsProvider;
    private static volatile RegistryOps<JsonElement> cachedJsonOps;

    /** 服务端解析期缓存：附魔注册表全量列表与最大附魔等级 NumberExpr.Var */
    private static volatile HolderLookup.Provider cachedEnchantProvider;
    private static volatile List<Holder.Reference<Enchantment>> cachedAllEnchantments;
    private static volatile NumberExpr cachedAnyEnchantLevel;

    /** 服务端解析期缓存：无自定义组件物品在 enchant_randomly(onlyCompatible=false) 下的唯一附魔匹配结果 */
    private static final Map<Item, Optional<Holder<Enchantment>>> ENCHANT_SINGLE_MATCH_CACHE =
            Collections.synchronizedMap(new IdentityHashMap<>(512));

    /** 服务端解析期缓存：注册表对象引用 -> ResourceKey 反向索引 */
    private static volatile HolderLookup.Provider cachedReverseProvider;
    private static final Map<ResourceKey<?>, IdentityHashMap<Object, ResourceKey<?>>> REVERSE_REGISTRY_CACHE =
            Collections.synchronizedMap(new HashMap<>());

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
        cachedIgnoredListRef = null;
        cachedIgnoredListSize = -1;
        cachedIgnoredSet = Collections.emptySet();
        cachedOpsProvider = null;
        cachedJsonOps = null;
        cachedEnchantProvider = null;
        cachedAllEnchantments = null;
        cachedAnyEnchantLevel = null;
        ENCHANT_SINGLE_MATCH_CACHE.clear();
        cachedReverseProvider = null;
        REVERSE_REGISTRY_CACHE.clear();
        LootApi.INSTANCE.clearParseCaches();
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
     * 判断 TagKey 是否包含任意非空物品，避免 getCountLimit 为标签分配完整 ItemStack 列表。
     */
    public static boolean hasAnyTagItem(TagKey<? extends ItemLike> tag) {
        Map<TagKey<?>, Item[]> cache = TAG_ITEM_CACHE.get();
        Item[] items = cache != null ? cache.get(tag) : null;
        if (items != null) {
            return items.length > 0;
        }
        if (cache != null) {
            items = resolveTagItemsUncached(tag);
            cache.put(tag, items);
            return items.length > 0;
        }
        return resolveTagHasAnyUncached(tag);
    }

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

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean resolveTagHasAnyUncached(TagKey<? extends ItemLike> tag) {
        Registry registry = BuiltInRegistries.REGISTRY.get(tag.registry().location());
        if (registry == null) {
            return false;
        }
        Optional<HolderSet.Named<?>> opt = registry.getTag(tag);
        if (opt.isEmpty()) {
            return false;
        }
        for (Holder<?> holder : opt.get()) {
            Object value = holder.value();
            if (value instanceof ItemLike itemLike && !itemLike.asItem().getDefaultInstance().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 将 TagKey 展开为共享不可变 ItemStack 列表（供写时复制 ItemNode 复用），无缓存作用域时返回独立列表。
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
     * 复用指定 HolderLookup.Provider 对应的 RegistryOps<JsonElement>，避免 MissingTooltipUtils 高频重复构造。
     */
    @SuppressWarnings("unchecked")
    public static <T> RegistryOps<T> getRegistryOps(DynamicOps<T> ops, HolderLookup.Provider provider) {
        if (ops == JsonOps.INSTANCE) {
            if (cachedOpsProvider == provider && cachedJsonOps != null) {
                return (RegistryOps<T>) cachedJsonOps;
            }
            RegistryOps<JsonElement> created = RegistryOps.create(JsonOps.INSTANCE, provider);
            cachedOpsProvider = provider;
            cachedJsonOps = created;
            return (RegistryOps<T>) created;
        }
        return RegistryOps.create(ops, provider);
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
     * 获取当前注册表视图下的全量附魔持有者列表（单次解析周期内仅收集一次）。
     */
    private static List<Holder.Reference<Enchantment>> getAllEnchantments(HolderLookup.Provider provider) {
        if (cachedEnchantProvider == provider && cachedAllEnchantments != null) {
            return cachedAllEnchantments;
        }
        Optional<HolderLookup.RegistryLookup<Enchantment>> lookup = provider.lookup(Registries.ENCHANTMENT);
        List<Holder.Reference<Enchantment>> all = lookup.map(l -> l.listElements().toList()).orElse(Collections.emptyList());
        if (cachedEnchantProvider != provider) {
            ENCHANT_SINGLE_MATCH_CACHE.clear();
            cachedAnyEnchantLevel = null;
            cachedEnchantProvider = provider;
        }
        cachedAllEnchantments = all;
        return all;
    }

    /**
     * 缓存任意附魔最高等级变量，避免每次附魔战利品函数遍历附魔注册表。
     */
    public static NumberExpr getAnyEnchantmentLevel(IServerUtils utils) {
        HolderLookup.Provider provider = utils.lookupProvider();
        if (cachedEnchantProvider == provider && cachedAnyEnchantLevel != null) {
            return cachedAnyEnchantLevel;
        }
        List<Holder.Reference<Enchantment>> all = getAllEnchantments(provider);
        int maxLevel = 1;
        for (int i = 0; i < all.size(); ++i) {
            int lv = all.get(i).value().getMaxLevel();
            if (lv > maxLevel) {
                maxLevel = lv;
            }
        }
        NumberExpr var = new NumberExpr.Var(TooltipUtils.ENCHANTMENT_LEVEL, List.of(), 1.0, (double) maxLevel);
        cachedAnyEnchantLevel = var;
        return var;
    }

    /**
     * 查找 enchant_randomly 在未指定 options 时是否恰好匹配唯一一个附魔：
     * - 当 compatible 为 true 时直接按注册表大小 O(1) 判定；
     * - 当 compatible 为 false 时匹配到第 2 个即刻短路停止，并对无自定义组件物品按 Item 缓存结果。
     */
    public static Optional<Holder<Enchantment>> findUniqueRandomEnchantment(
            IServerUtils utils,
            ItemStack itemStack,
            boolean compatible
    ) {
        List<Holder.Reference<Enchantment>> all = getAllEnchantments(utils.lookupProvider());
        if (compatible) {
            return all.size() == 1 ? Optional.of(all.get(0)) : Optional.empty();
        }
        boolean cacheable = itemStack.getComponentsPatch().isEmpty();
        if (cacheable) {
            Optional<Holder<Enchantment>> cached = ENCHANT_SINGLE_MATCH_CACHE.get(itemStack.getItem());
            if (cached != null) {
                return cached;
            }
        }
        Holder<Enchantment> unique = null;
        for (int i = 0; i < all.size(); ++i) {
            Holder.Reference<Enchantment> ref = all.get(i);
            if (ref.value().canEnchant(itemStack)) {
                if (unique != null) {
                    // 命中第 2 个可附魔项，必然不满足 size == 1，立即短路
                    unique = null;
                    break;
                }
                unique = ref;
            }
        }
        Optional<Holder<Enchantment>> result = Optional.ofNullable(unique);
        if (cacheable) {
            ENCHANT_SINGLE_MATCH_CACHE.put(itemStack.getItem(), result);
        }
        return result;
    }

    /**
     * 为 GenericTooltipUtils.getRegistryTooltip 提供 O(1) 反向查表，替代全注册表线性流扫描。
     */
    @Nullable
    public static <V, T extends Registry<V>> ResourceKey<?> findRegistryKey(HolderLookup.Provider provider, ResourceKey<T> registryKey, V value) {
        if (cachedReverseProvider != provider) {
            REVERSE_REGISTRY_CACHE.clear();
            cachedReverseProvider = provider;
        }
        IdentityHashMap<Object, ResourceKey<?>> map = REVERSE_REGISTRY_CACHE.get(registryKey);
        if (map == null) {
            Optional<HolderLookup.RegistryLookup<V>> opt = provider.lookup(registryKey);
            if (opt.isEmpty()) {
                return null;
            }
            IdentityHashMap<Object, ResourceKey<?>> built = new IdentityHashMap<>(256);
            opt.get().listElements().forEach(ref -> built.put(ref.value(), ref.key()));
            REVERSE_REGISTRY_CACHE.put(registryKey, built);
            map = built;
        }
        return map.get(value);
    }

    private record FieldCacheKey(Class<?> clazz, Class<?> baseClass) {
    }
}
