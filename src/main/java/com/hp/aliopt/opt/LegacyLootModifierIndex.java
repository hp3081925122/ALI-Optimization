package com.hp.aliopt.opt;

import com.hp.aliopt.Aliopt;
import com.hp.aliopt.config.AlioptConfig;
import com.yanny.ali.api.ILootModifier;
import com.yanny.ali.api.IOperation;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 旧版 ILootModifier 的通用后台匹配与 1.20.1 ALI 内置 LootJS 2.x 插件零依赖倒排索引：
 * 1. 不对 LootJS / KubeJS 产生任何编译期或运行期硬依赖，仅在检测到对应类名时通过缓存反射拆解。
 * 2. 完整覆盖 1.20.1 ALI 内置 LootJS 全部 4 类修改器：EntityLootModifier、BlockLootModifier、TableLootModifier、TypeLootModifier。
 * 3. 任何未识别的过滤器或反射失败均自动安全回退到原版 ILootModifier.predicate()，保证 100% 语义等价与原始注册顺序。
 * 4. EntityIndex 支持按需实体采样：仅当页面 EntityType 命中已索引修改器或存在不透明第三方实体修改器时才触发 Entity 创建。
 */
public final class LegacyLootModifierIndex {
    private static final String LOOTJS_BASE = "com.yanny.ali.lootjs.LootModifier";
    private static final String LOOTJS_BLOCK = "com.yanny.ali.lootjs.BlockLootModifier";
    private static final String LOOTJS_ENTITY = "com.yanny.ali.lootjs.EntityLootModifier";
    private static final String LOOTJS_TABLE = "com.yanny.ali.lootjs.TableLootModifier";
    private static final String LOOTJS_TYPE = "com.yanny.ali.lootjs.TypeLootModifier";

    private static final String LOOTJS_RL_BY_LOCATION = "com.almostreliable.lootjs.filters.ResourceLocationFilter$ByLocation";
    private static final String LOOTJS_RL_OR = "com.almostreliable.lootjs.filters.ResourceLocationFilter$Or";

    private static final String KJS_BLOCK_MATCH = "dev.latvian.mods.kubejs.block.state.BlockStatePredicate$BlockMatch";
    private static final String KJS_STATE_MATCH = "dev.latvian.mods.kubejs.block.state.BlockStatePredicate$StateMatch";
    private static final String KJS_TAG_MATCH = "dev.latvian.mods.kubejs.block.state.BlockStatePredicate$TagMatch";
    private static final String KJS_OR_MATCH = "dev.latvian.mods.kubejs.block.state.BlockStatePredicate$OrMatch";
    private static final String KJS_SIMPLE = "dev.latvian.mods.kubejs.block.state.BlockStatePredicate$Simple";

    private static final int TYPE_BLOCK = 0;
    private static final int TYPE_ENTITY = 1;
    private static final int TYPE_CHEST = 2;
    private static final int TYPE_FISHING = 3;
    private static final int TYPE_GIFT = 4;
    private static final int TYPE_PIGLIN_BARTER = 5;
    private static final int TYPE_BUCKET_COUNT = 6;
    private static final int TYPE_NEVER = 101;
    private static final int TYPE_UNKNOWN = -1;

    private static final ConcurrentHashMap<String, Optional<Field>> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Boolean> ALWAYS_TRUE_LOOTJS_PRED_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Boolean> LOOTJS_BASE_SUBCLASS_CACHE = new ConcurrentHashMap<>();

    private LegacyLootModifierIndex() {
    }

    /**
     * 判断该操作是否为 1.20.1 ALI 内置 LootJS LootModifier 创建的恒真 AddOperation（itemStack -> true）。
     * 仅对无捕获字段且经探针验证的 LootModifier 合成 Lambda 生效，未知实现安全返回 false。
     */
    public static boolean isLootJsAlwaysTrueAddOperation(Object source, IOperation op) {
        if (!(op instanceof IOperation.AddOperation) || source == null) {
            return false;
        }
        if (!isLootJsBaseModifier(source.getClass())) {
            return false;
        }
        Predicate<ItemStack> pred = op.predicate();
        if (pred == null) {
            return false;
        }
        Class<?> predClass = pred.getClass();
        Boolean cached = ALWAYS_TRUE_LOOTJS_PRED_CACHE.get(predClass);
        if (cached != null) {
            return cached;
        }
        boolean verified = false;
        try {
            if (predClass.getName().startsWith(LOOTJS_BASE + "$$")
                    && predClass.getDeclaredFields().length == 0
                    && pred.test(ItemStack.EMPTY)
                    && pred.test(Items.STONE.getDefaultInstance())) {
                verified = true;
            }
        } catch (Throwable ignored) {
            verified = false;
        }
        ALWAYS_TRUE_LOOTJS_PRED_CACHE.put(predClass, verified);
        return verified;
    }

    private static boolean isLootJsBaseModifier(Class<?> cls) {
        Boolean cached = LOOTJS_BASE_SUBCLASS_CACHE.get(cls);
        if (cached != null) {
            return cached;
        }
        boolean match = false;
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            if (LOOTJS_BASE.equals(cur.getName())) {
                match = true;
                break;
            }
        }
        LOOTJS_BASE_SUBCLASS_CACHE.put(cls, match);
        return match;
    }

    @Nullable
    private static Field findDeclaredField(Class<?> cls, String name) {
        String key = cls.getName() + "#" + name;
        Optional<Field> cached = FIELD_CACHE.get(key);
        if (cached != null) {
            return cached.orElse(null);
        }
        Field found = null;
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                found = f;
                break;
            } catch (NoSuchFieldException ignored) {
                // 继续向上查找父类
            } catch (Throwable ignored) {
                break;
            }
        }
        FIELD_CACHE.put(key, Optional.ofNullable(found));
        return found;
    }

    @Nullable
    private static Object readField(Object obj, String fieldName) {
        Field f = findDeclaredField(obj.getClass(), fieldName);
        if (f == null) {
            return null;
        }
        try {
            return f.get(obj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int mapLootContextTypeName(String name) {
        return switch (name) {
            case "BLOCK" -> TYPE_BLOCK;
            case "ENTITY" -> TYPE_ENTITY;
            case "CHEST" -> TYPE_CHEST;
            case "FISHING" -> TYPE_FISHING;
            case "GIFT" -> TYPE_GIFT;
            case "PIGLIN_BARTER" -> TYPE_PIGLIN_BARTER;
            case "UNKNOWN", "ADVANCEMENT_ENTITY", "ADVANCEMENT_REWARD" -> TYPE_NEVER;
            default -> TYPE_UNKNOWN;
        };
    }

    private record SlotMod(int slot, ILootModifier<?> modifier) {
    }

    private static final Comparator<SlotMod> SLOT_ORDER = Comparator.comparingInt(SlotMod::slot);

    /**
     * 实体修改器索引（在主线程 collectEntityPages 期间使用，按需触发 Entity 采样）。
     */
    public static final class EntityIndex {
        private final IdentityHashMap<EntityType<?>, List<SlotMod>> byEntityType = new IdentityHashMap<>();
        private final ArrayList<SlotMod> opaqueMods = new ArrayList<>();
        private final int[] seenStamp;
        private final ArrayList<SlotMod> scratch = new ArrayList<>(8);
        private int stamp = 0;

        public final int totalCount;
        public final int indexedCount;
        public final int prunedCount;
        public final int fallbackCount;

        private EntityIndex(List<ILootModifier<?>> entityMods, boolean enableSoftIndex) {
            this.totalCount = entityMods.size();
            this.seenStamp = new int[this.totalCount];
            int indexed = 0;
            int pruned = 0;
            int fallback = 0;

            for (int slot = 0; slot < entityMods.size(); ++slot) {
                ILootModifier<?> m = entityMods.get(slot);
                SlotMod sm = new SlotMod(slot, m);
                if (enableSoftIndex && LOOTJS_ENTITY.equals(m.getClass().getName())) {
                    List<EntityType<?>> extracted = extractLootJsEntityTypes(m);
                    if (extracted != null) {
                        if (extracted.isEmpty()) {
                            ++pruned;
                        } else {
                            ++indexed;
                            for (int i = 0; i < extracted.size(); ++i) {
                                this.byEntityType.computeIfAbsent(extracted.get(i), k -> new ArrayList<>(2)).add(sm);
                            }
                        }
                        continue;
                    }
                }
                ++fallback;
                this.opaqueMods.add(sm);
            }

            this.indexedCount = indexed;
            this.prunedCount = pruned;
            this.fallbackCount = fallback;
        }

        public static EntityIndex build(List<ILootModifier<?>> entityMods) {
            return new EntityIndex(entityMods, AlioptConfig.enableLegacyModifierOpt());
        }

        @Nullable
        private static List<EntityType<?>> extractLootJsEntityTypes(ILootModifier<?> modifier) {
            Object rawSet = readField(modifier, "entityTypes");
            if (!(rawSet instanceof Set<?> set)) {
                return null;
            }
            try {
                ArrayList<EntityType<?>> types = new ArrayList<>(set.size());
                Set<EntityType<?>> dedup = Collections.newSetFromMap(new IdentityHashMap<>());
                for (Object elem : set) {
                    if (!(elem instanceof EntityType<?> et)) {
                        return null;
                    }
                    if (dedup.add(et)) {
                        types.add(et);
                    }
                }
                return types;
            } catch (Throwable ignored) {
                return null;
            }
        }

        /**
         * 匹配单个实体页面的 ILootModifier<Entity>（严格保持注册顺序与原版实体创建失败时不匹配的语义）。
         */
        public List<ILootModifier<?>> matchPage(
                List<EntityType<?>> pageTypes,
                Supplier<List<Entity>> samples,
                BiPredicate<ILootModifier<?>, Entity> rawTester
        ) {
            if (this.totalCount == 0) {
                return Collections.emptyList();
            }
            boolean hasOpaque = !this.opaqueMods.isEmpty();
            boolean anyTypeIndexed = false;
            if (!this.byEntityType.isEmpty()) {
                for (int i = 0; i < pageTypes.size(); ++i) {
                    if (this.byEntityType.containsKey(pageTypes.get(i))) {
                        anyTypeIndexed = true;
                        break;
                    }
                }
            }
            if (!hasOpaque && !anyTypeIndexed) {
                // 该实体页未命中任何已索引实体类型且不存在不透明第三方修改器，完全免除 Entity 采样
                return Collections.emptyList();
            }

            List<Entity> sampled = samples.get();
            if (sampled.isEmpty()) {
                return Collections.emptyList();
            }

            int curStamp = ++this.stamp;
            this.scratch.clear();
            if (anyTypeIndexed) {
                for (int i = 0; i < sampled.size(); ++i) {
                    List<SlotMod> bucket = this.byEntityType.get(sampled.get(i).getType());
                    if (bucket != null) {
                        for (int j = 0; j < bucket.size(); ++j) {
                            SlotMod sm = bucket.get(j);
                            if (this.seenStamp[sm.slot] != curStamp) {
                                this.seenStamp[sm.slot] = curStamp;
                                this.scratch.add(sm);
                            }
                        }
                    }
                }
            }
            if (hasOpaque) {
                for (int i = 0; i < this.opaqueMods.size(); ++i) {
                    SlotMod sm = this.opaqueMods.get(i);
                    if (this.seenStamp[sm.slot] == curStamp) {
                        continue;
                    }
                    for (int j = 0; j < sampled.size(); ++j) {
                        if (rawTester.test(sm.modifier, sampled.get(j))) {
                            this.seenStamp[sm.slot] = curStamp;
                            this.scratch.add(sm);
                            break;
                        }
                    }
                }
            }
            if (this.scratch.isEmpty()) {
                return Collections.emptyList();
            }
            if (this.scratch.size() > 1) {
                this.scratch.sort(SLOT_ORDER);
            }
            ArrayList<ILootModifier<?>> result = new ArrayList<>(this.scratch.size());
            for (int i = 0; i < this.scratch.size(); ++i) {
                result.add(this.scratch.get(i).modifier);
            }
            return result;
        }
    }

    /**
     * 方块修改器倒排索引（在后台线程构建与查询）。
     */
    public static final class BlockIndex {
        private final IdentityHashMap<Block, List<SlotMod>> byBlock = new IdentityHashMap<>();
        private final ArrayList<SlotMod> alwaysMatch = new ArrayList<>();
        private final ArrayList<SlotMod> fallbackMods = new ArrayList<>();
        private final int[] seenStamp;
        private final ArrayList<SlotMod> scratch = new ArrayList<>(8);
        private int stamp = 0;

        public final int totalCount;
        public final int indexedCount;
        public final int alwaysCount;
        public final int prunedCount;
        public final int fallbackCount;

        private BlockIndex(List<ILootModifier<?>> blockMods, boolean enableSoftIndex) {
            this.totalCount = blockMods.size();
            this.seenStamp = new int[this.totalCount];
            int indexed = 0;
            int always = 0;
            int pruned = 0;
            int fallback = 0;

            for (int slot = 0; slot < blockMods.size(); ++slot) {
                ILootModifier<?> m = blockMods.get(slot);
                SlotMod sm = new SlotMod(slot, m);
                if (enableSoftIndex && LOOTJS_BLOCK.equals(m.getClass().getName())) {
                    Object pred = readField(m, "predicate");
                    if (pred != null) {
                        Set<Block> blocks = Collections.newSetFromMap(new IdentityHashMap<>());
                        boolean[] allFlag = new boolean[1];
                        if (decomposeBlockPredicate(pred, blocks, allFlag, 0)) {
                            if (allFlag[0]) {
                                ++always;
                                this.alwaysMatch.add(sm);
                            } else if (blocks.isEmpty()) {
                                ++pruned;
                            } else {
                                ++indexed;
                                for (Block b : blocks) {
                                    this.byBlock.computeIfAbsent(b, k -> new ArrayList<>(2)).add(sm);
                                }
                            }
                            continue;
                        }
                    }
                }
                ++fallback;
                this.fallbackMods.add(sm);
            }

            this.indexedCount = indexed;
            this.alwaysCount = always;
            this.prunedCount = pruned;
            this.fallbackCount = fallback;
        }

        public static BlockIndex build(List<ILootModifier<?>> blockMods) {
            return new BlockIndex(blockMods, AlioptConfig.enableLegacyModifierOpt());
        }

        @SuppressWarnings("unchecked")
        private static boolean decomposeBlockPredicate(Object pred, Set<Block> outBlocks, boolean[] outAll, int depth) {
            if (pred == null || depth > 16) {
                return false;
            }
            String clsName = pred.getClass().getName();
            if (KJS_BLOCK_MATCH.equals(clsName)) {
                Object b = readField(pred, "block");
                if (b instanceof Block block) {
                    outBlocks.add(block);
                    return true;
                }
                return false;
            }
            if (KJS_STATE_MATCH.equals(clsName)) {
                Object s = readField(pred, "state");
                if (s instanceof BlockState state) {
                    outBlocks.add(state.getBlock());
                    return true;
                }
                return false;
            }
            if (KJS_TAG_MATCH.equals(clsName)) {
                Object t = readField(pred, "tag");
                if (t instanceof TagKey<?> tagKey && Registries.BLOCK.equals(tagKey.registry())) {
                    for (Holder<Block> holder : BuiltInRegistries.BLOCK.getTagOrEmpty((TagKey<Block>) tagKey)) {
                        outBlocks.add(holder.value());
                    }
                    return true;
                }
                return false;
            }
            if (KJS_OR_MATCH.equals(clsName)) {
                Object listObj = readField(pred, "list");
                if (!(listObj instanceof List<?> children)) {
                    return false;
                }
                for (int i = 0; i < children.size(); ++i) {
                    if (!decomposeBlockPredicate(children.get(i), outBlocks, outAll, depth + 1)) {
                        return false;
                    }
                }
                return true;
            }
            if (KJS_SIMPLE.equals(clsName) && pred instanceof Enum<?> e) {
                if ("ALL".equals(e.name())) {
                    outAll[0] = true;
                    return true;
                }
                if ("NONE".equals(e.name())) {
                    return true;
                }
            }
            return false;
        }

        public void appendMatches(
                List<Block> blocks,
                List<ILootModifier<?>> out,
                BiPredicate<ILootModifier<?>, Block> rawTester
        ) {
            if (this.totalCount == 0 || blocks.isEmpty()) {
                return;
            }
            int curStamp = ++this.stamp;
            this.scratch.clear();

            for (int i = 0; i < this.alwaysMatch.size(); ++i) {
                SlotMod sm = this.alwaysMatch.get(i);
                this.seenStamp[sm.slot] = curStamp;
                this.scratch.add(sm);
            }
            if (!this.byBlock.isEmpty()) {
                for (int i = 0; i < blocks.size(); ++i) {
                    List<SlotMod> bucket = this.byBlock.get(blocks.get(i));
                    if (bucket != null) {
                        for (int j = 0; j < bucket.size(); ++j) {
                            SlotMod sm = bucket.get(j);
                            if (this.seenStamp[sm.slot] != curStamp) {
                                this.seenStamp[sm.slot] = curStamp;
                                this.scratch.add(sm);
                            }
                        }
                    }
                }
            }
            for (int i = 0; i < this.fallbackMods.size(); ++i) {
                SlotMod sm = this.fallbackMods.get(i);
                if (this.seenStamp[sm.slot] == curStamp) {
                    continue;
                }
                for (int j = 0; j < blocks.size(); ++j) {
                    if (rawTester.test(sm.modifier, blocks.get(j))) {
                        this.seenStamp[sm.slot] = curStamp;
                        this.scratch.add(sm);
                        break;
                    }
                }
            }
            if (this.scratch.isEmpty()) {
                return;
            }
            if (this.scratch.size() > 1) {
                this.scratch.sort(SLOT_ORDER);
            }
            for (int i = 0; i < this.scratch.size(); ++i) {
                out.add(this.scratch.get(i).modifier);
            }
        }
    }

    private record FallbackTableMod(SlotMod slotMod, @Nullable Predicate<ResourceLocation>[] flatPredicates) {
    }

    /**
     * 战利品表 ID 修改器倒排索引（同时索引 1.20.1 LootJS TableLootModifier 与 TypeLootModifier）。
     */
    public static final class TableIndex {
        private final HashMap<ResourceLocation, List<SlotMod>> byExactTable = new HashMap<>();
        @SuppressWarnings("unchecked")
        private final List<SlotMod>[] byLootType = new List[TYPE_BUCKET_COUNT];
        private final ArrayList<FallbackTableMod> fallbackMods = new ArrayList<>();
        private final int[] seenStamp;
        private final ArrayList<SlotMod> scratch = new ArrayList<>(16);
        private int stamp = 0;

        public final int totalCount;
        public final int exactTableCount;
        public final int lootTypeCount;
        public final int prunedCount;
        public final int fallbackCount;

        private TableIndex(List<ILootModifier<?>> tableMods, boolean enableSoftIndex) {
            this.totalCount = tableMods.size();
            this.seenStamp = new int[this.totalCount];
            for (int i = 0; i < TYPE_BUCKET_COUNT; ++i) {
                this.byLootType[i] = new ArrayList<>();
            }

            int exactCnt = 0;
            int typeCnt = 0;
            int prunedCnt = 0;
            int fbCnt = 0;

            for (int slot = 0; slot < tableMods.size(); ++slot) {
                ILootModifier<?> m = tableMods.get(slot);
                SlotMod sm = new SlotMod(slot, m);
                if (enableSoftIndex) {
                    String clsName = m.getClass().getName();
                    if (LOOTJS_TABLE.equals(clsName)) {
                        Object rawFilters = readField(m, "tableFilters");
                        if (rawFilters instanceof Object[] filterArray) {
                            HashSet<ResourceLocation> exactTables = new HashSet<>();
                            ArrayList<Predicate<ResourceLocation>> extras = new ArrayList<>();
                            boolean decomposedOk = true;
                            for (int i = 0; i < filterArray.length; ++i) {
                                if (!decomposeResourceLocationFilter(filterArray[i], exactTables, extras, 0)) {
                                    decomposedOk = false;
                                    break;
                                }
                            }
                            if (decomposedOk) {
                                if (exactTables.isEmpty() && extras.isEmpty()) {
                                    ++prunedCnt;
                                } else {
                                    if (!exactTables.isEmpty()) {
                                        ++exactCnt;
                                        for (ResourceLocation rl : exactTables) {
                                            this.byExactTable.computeIfAbsent(rl, k -> new ArrayList<>(2)).add(sm);
                                        }
                                    }
                                    if (!extras.isEmpty()) {
                                        ++fbCnt;
                                        @SuppressWarnings("unchecked")
                                        Predicate<ResourceLocation>[] arr = extras.toArray(new Predicate[0]);
                                        this.fallbackMods.add(new FallbackTableMod(sm, arr));
                                    }
                                }
                                continue;
                            }
                        }
                    } else if (LOOTJS_TYPE.equals(clsName)) {
                        Object rawTypes = readField(m, "types");
                        if (rawTypes instanceof List<?> typeList) {
                            int mask = 0;
                            boolean knownAll = true;
                            for (int i = 0; i < typeList.size(); ++i) {
                                Object elem = typeList.get(i);
                                if (!(elem instanceof Enum<?> enumVal)) {
                                    knownAll = false;
                                    break;
                                }
                                int bucket = mapLootContextTypeName(enumVal.name());
                                if (bucket == TYPE_UNKNOWN) {
                                    knownAll = false;
                                    break;
                                }
                                if (bucket >= 0 && bucket < TYPE_BUCKET_COUNT) {
                                    mask |= (1 << bucket);
                                }
                            }
                            if (knownAll) {
                                if (mask == 0) {
                                    ++prunedCnt;
                                } else {
                                    ++typeCnt;
                                    for (int b = 0; b < TYPE_BUCKET_COUNT; ++b) {
                                        if ((mask & (1 << b)) != 0) {
                                            this.byLootType[b].add(sm);
                                        }
                                    }
                                }
                                continue;
                            }
                        }
                    }
                }
                ++fbCnt;
                this.fallbackMods.add(new FallbackTableMod(sm, null));
            }

            this.exactTableCount = exactCnt;
            this.lootTypeCount = typeCnt;
            this.prunedCount = prunedCnt;
            this.fallbackCount = fbCnt;
        }

        public static TableIndex build(List<ILootModifier<?>> tableMods) {
            return new TableIndex(tableMods, AlioptConfig.enableLegacyModifierOpt());
        }

        @SuppressWarnings("unchecked")
        private static boolean decomposeResourceLocationFilter(
                Object filterObj,
                Set<ResourceLocation> exactTables,
                List<Predicate<ResourceLocation>> extras,
                int depth
        ) {
            if (!(filterObj instanceof Predicate<?>)) {
                return false;
            }
            if (depth > 16) {
                extras.add((Predicate<ResourceLocation>) filterObj);
                return true;
            }
            String clsName = filterObj.getClass().getName();
            if (LOOTJS_RL_BY_LOCATION.equals(clsName)) {
                Object loc = readField(filterObj, "location");
                if (loc instanceof ResourceLocation rl) {
                    exactTables.add(rl);
                    return true;
                }
                return false;
            }
            if (LOOTJS_RL_OR.equals(clsName)) {
                Object filtersObj = readField(filterObj, "filters");
                if (!(filtersObj instanceof List<?> filters)) {
                    return false;
                }
                for (int i = 0; i < filters.size(); ++i) {
                    if (!decomposeResourceLocationFilter(filters.get(i), exactTables, extras, depth + 1)) {
                        return false;
                    }
                }
                return true;
            }
            extras.add((Predicate<ResourceLocation>) filterObj);
            return true;
        }

        private void collectBucket(@Nullable List<SlotMod> bucket, int curStamp) {
            if (bucket == null || bucket.isEmpty()) {
                return;
            }
            for (int i = 0; i < bucket.size(); ++i) {
                SlotMod sm = bucket.get(i);
                if (this.seenStamp[sm.slot] != curStamp) {
                    this.seenStamp[sm.slot] = curStamp;
                    this.scratch.add(sm);
                }
            }
        }

        public void appendMatches(
                ResourceLocation location,
                List<ILootModifier<?>> out,
                BiPredicate<ILootModifier<?>, ResourceLocation> rawTester
        ) {
            if (this.totalCount == 0) {
                return;
            }
            int curStamp = ++this.stamp;
            this.scratch.clear();

            if (!this.byExactTable.isEmpty()) {
                collectBucket(this.byExactTable.get(location), curStamp);
            }

            String path = location.getPath();
            if (path.startsWith("blocks/")) {
                collectBucket(this.byLootType[TYPE_BLOCK], curStamp);
            } else if (path.startsWith("entities/")) {
                collectBucket(this.byLootType[TYPE_ENTITY], curStamp);
            } else if (path.startsWith("chests/")) {
                collectBucket(this.byLootType[TYPE_CHEST], curStamp);
            } else if (path.startsWith("gameplay/fishing")) {
                collectBucket(this.byLootType[TYPE_FISHING], curStamp);
            }
            if (!this.byLootType[TYPE_GIFT].isEmpty() && path.endsWith("_gift")) {
                collectBucket(this.byLootType[TYPE_GIFT], curStamp);
            } else if (!this.byLootType[TYPE_PIGLIN_BARTER].isEmpty() && path.endsWith("_bartering")) {
                collectBucket(this.byLootType[TYPE_PIGLIN_BARTER], curStamp);
            }

            for (int i = 0; i < this.fallbackMods.size(); ++i) {
                FallbackTableMod fb = this.fallbackMods.get(i);
                SlotMod sm = fb.slotMod;
                if (this.seenStamp[sm.slot] == curStamp) {
                    continue;
                }
                boolean hit = false;
                Predicate<ResourceLocation>[] preds = fb.flatPredicates;
                if (preds != null) {
                    try {
                        for (int j = 0; j < preds.length; ++j) {
                            if (preds[j].test(location)) {
                                hit = true;
                                break;
                            }
                        }
                    } catch (Throwable e) {
                        hit = rawTester.test(sm.modifier, location);
                    }
                } else {
                    hit = rawTester.test(sm.modifier, location);
                }
                if (hit) {
                    this.seenStamp[sm.slot] = curStamp;
                    this.scratch.add(sm);
                }
            }

            if (this.scratch.isEmpty()) {
                return;
            }
            if (this.scratch.size() > 1) {
                this.scratch.sort(SLOT_ORDER);
            }
            for (int i = 0; i < this.scratch.size(); ++i) {
                out.add(this.scratch.get(i).modifier);
            }
        }
    }

    /**
     * 输出旧版修改器索引统计日志（英文输出，仅诊断模式调用）。
     */
    public static void logStats(
            EntityIndex entityIndex,
            BlockIndex blockIndex,
            TableIndex tableIndex,
            int unboundedCount,
            long buildMs,
            long matchMs
    ) {
        Aliopt.LOGGER.info(
                "[aliopt] Legacy ILootModifier index: build={}ms, match={}ms | block(total={}, idx={}, always={}, pruned={}, fb={}) | entity(total={}, idx={}, pruned={}, fb={}) | table(total={}, exact={}, type={}, pruned={}, fb={}) | unbounded={}",
                buildMs, matchMs,
                blockIndex.totalCount, blockIndex.indexedCount, blockIndex.alwaysCount, blockIndex.prunedCount, blockIndex.fallbackCount,
                entityIndex.totalCount, entityIndex.indexedCount, entityIndex.prunedCount, entityIndex.fallbackCount,
                tableIndex.totalCount, tableIndex.exactTableCount, tableIndex.lootTypeCount, tableIndex.prunedCount, tableIndex.fallbackCount,
                unboundedCount
        );
    }
}
