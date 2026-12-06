package com.hp.aliopt.opt;

import com.hp.aliopt.Aliopt;
import com.hp.aliopt.config.AlioptConfig;
import com.yanny.ali.api.ILootModifier;
import com.yanny.ali.api.IOperation;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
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
import java.lang.reflect.Method;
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
 * 旧版 ILootModifier 的通用后台匹配与 ALI 内置 LootJS 插件零依赖倒排索引：
 * 1. 不对 LootJS / KubeJS 产生任何编译期或运行期硬依赖，仅在检测到对应类名时通过缓存反射拆解。
 * 2. 任何未识别的过滤器或反射失败均自动安全回退到原版 ILootModifier.predicate()，保证 100% 语义等价与原始注册顺序。
 * 3. EntityIndex 支持按需实体采样：仅当页面 EntityType 命中已索引修改器或存在不透明第三方实体修改器时才触发 Entity 创建。
 */
public final class LegacyLootModifierIndex {
    private static final String LOOTJS_ABSTRACT = "com.yanny.ali.lootjs.AbstractLootModifier";
    private static final String LOOTJS_BLOCK = "com.yanny.ali.lootjs.BlockLootModifier";
    private static final String LOOTJS_ENTITY = "com.yanny.ali.lootjs.EntityLootModifier";
    private static final String LOOTJS_TABLE = "com.yanny.ali.lootjs.TableLootModifier";
    private static final String LOOTJS_UTILS = "com.yanny.ali.lootjs.Utils";
    private static final String LOOTJS_LOOT_TYPE = "com.almostreliable.lootjs.core.LootType";

    private static final String LOOTJS_ID_BY_LOCATION = "com.almostreliable.lootjs.core.filters.IdFilter$ByLocation";
    private static final String LOOTJS_ID_BY_MOD = "com.almostreliable.lootjs.core.filters.IdFilter$ByMod";
    private static final String LOOTJS_ID_OR = "com.almostreliable.lootjs.core.filters.IdFilter$Or";

    private static final String KJS_BLOCK_MATCH = "dev.latvian.mods.kubejs.block.state.BlockStatePredicate$BlockMatch";
    private static final String KJS_STATE_MATCH = "dev.latvian.mods.kubejs.block.state.BlockStatePredicate$StateMatch";
    private static final String KJS_TAG_MATCH = "dev.latvian.mods.kubejs.block.state.BlockStatePredicate$TagMatch";
    private static final String KJS_OR_MATCH = "dev.latvian.mods.kubejs.block.state.BlockStatePredicate$OrMatch";
    private static final String KJS_SIMPLE = "dev.latvian.mods.kubejs.block.state.BlockStatePredicate$Simple";

    private static final int TYPE_BLOCK = 0;
    private static final int TYPE_CHEST = 1;
    private static final int TYPE_FISHING = 2;
    private static final int TYPE_ENTITY = 3;
    private static final int TYPE_EQUIPMENT = 4;
    private static final int TYPE_ARCHAEOLOGY = 5;
    private static final int TYPE_GIFT = 6;
    private static final int TYPE_PIGLIN_BARTER = 7;
    private static final int TYPE_SHEARING = 8;
    private static final int TYPE_BUCKET_COUNT = 9;
    private static final int TYPE_ALWAYS = 100;
    private static final int TYPE_NEVER = 101;
    private static final int TYPE_UNKNOWN = -1;

    private static final ConcurrentHashMap<String, Optional<Field>> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Boolean> ALWAYS_TRUE_LOOTJS_PRED_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Boolean> LOOTJS_ABSTRACT_SUBCLASS_CACHE = new ConcurrentHashMap<>();

    private static volatile @Nullable Map<Class<?>, Integer> lootTypeLambdaBuckets;
    private static volatile boolean lootTypeLambdaResolved = false;

    private LegacyLootModifierIndex() {
    }

    /**
     * 判断该操作是否为 ALI 内置 LootJS AbstractLootModifier 创建的恒真 AddOperation（s -> true）。
     * 仅对无捕获字段且经探针验证的 AbstractLootModifier 合成 Lambda 生效，未知实现安全返回 false。
     */
    public static boolean isLootJsAlwaysTrueAddOperation(Object source, IOperation op) {
        if (!(op instanceof IOperation.AddOperation) || source == null) {
            return false;
        }
        if (!isLootJsAbstractModifier(source.getClass())) {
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
            if (predClass.getName().startsWith(LOOTJS_ABSTRACT + "$$")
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

    private static boolean isLootJsAbstractModifier(Class<?> cls) {
        Boolean cached = LOOTJS_ABSTRACT_SUBCLASS_CACHE.get(cls);
        if (cached != null) {
            return cached;
        }
        boolean match = false;
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            if (LOOTJS_ABSTRACT.equals(cur.getName())) {
                match = true;
                break;
            }
        }
        LOOTJS_ABSTRACT_SUBCLASS_CACHE.put(cls, match);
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

    /**
     * 解析并校验 com.yanny.ali.lootjs.Utils.typePredicate(LootType) 返回的无状态 Lambda 类映射。
     * 每一项均经过探针样本反向校验，若未来版本行为变更则自动放弃映射并安全回退。
     */
    private static Map<Class<?>, Integer> getLootTypeLambdaBuckets() {
        if (lootTypeLambdaResolved) {
            Map<Class<?>, Integer> cached = lootTypeLambdaBuckets;
            return cached != null ? cached : Collections.emptyMap();
        }
        synchronized (LegacyLootModifierIndex.class) {
            if (lootTypeLambdaResolved) {
                Map<Class<?>, Integer> cached = lootTypeLambdaBuckets;
                return cached != null ? cached : Collections.emptyMap();
            }
            HashMap<Class<?>, Integer> map = new HashMap<>();
            HashSet<Class<?>> ambiguous = new HashSet<>();
            try {
                Class<?> lootTypeClass = Class.forName(LOOTJS_LOOT_TYPE);
                Class<?> utilsClass = Class.forName(LOOTJS_UTILS);
                Method typePredicate = utilsClass.getMethod("typePredicate", lootTypeClass);
                Object[] constants = lootTypeClass.getEnumConstants();
                if (constants != null) {
                    for (Object constant : constants) {
                        if (!(constant instanceof Enum<?> enumVal)) {
                            continue;
                        }
                        int bucket = mapLootTypeName(enumVal.name());
                        Object predObj = typePredicate.invoke(null, constant);
                        if (!(predObj instanceof Predicate<?> rawPred)) {
                            continue;
                        }
                        Class<?> predClass = rawPred.getClass();
                        if (predClass.getDeclaredFields().length != 0) {
                            continue;
                        }
                        @SuppressWarnings("unchecked")
                        Predicate<ResourceLocation> pred = (Predicate<ResourceLocation>) rawPred;
                        if (bucket == TYPE_UNKNOWN || !verifyTypePredicate(bucket, pred)) {
                            ambiguous.add(predClass);
                            map.remove(predClass);
                            continue;
                        }
                        if (ambiguous.contains(predClass)) {
                            continue;
                        }
                        Integer prev = map.get(predClass);
                        if (prev != null && prev != bucket) {
                            ambiguous.add(predClass);
                            map.remove(predClass);
                        } else {
                            map.put(predClass, bucket);
                        }
                    }
                }
            } catch (Throwable ignored) {
                // 未安装 LootJS 或类结构变化时返回空表，自动走回退路径
                map.clear();
            }
            lootTypeLambdaBuckets = map.isEmpty() ? Collections.emptyMap() : map;
            lootTypeLambdaResolved = true;
            return lootTypeLambdaBuckets;
        }
    }

    private static int mapLootTypeName(String name) {
        return switch (name) {
            case "BLOCK", "BLOCK_USE" -> TYPE_BLOCK;
            case "CHEST" -> TYPE_CHEST;
            case "FISHING" -> TYPE_FISHING;
            case "ENTITY" -> TYPE_ENTITY;
            case "EQUIPMENT" -> TYPE_EQUIPMENT;
            case "ARCHAEOLOGY" -> TYPE_ARCHAEOLOGY;
            case "GIFT" -> TYPE_GIFT;
            case "PIGLIN_BARTER" -> TYPE_PIGLIN_BARTER;
            case "SHEARING" -> TYPE_SHEARING;
            case "GENERIC" -> TYPE_ALWAYS;
            case "UNKNOWN", "VAULT", "ADVANCEMENT_REWARD", "ADVANCEMENT_ENTITY", "ADVANCEMENT_LOCATION", "COMMAND", "SELECTOR" -> TYPE_NEVER;
            default -> TYPE_UNKNOWN;
        };
    }

    private static boolean verifyTypePredicate(int bucket, Predicate<ResourceLocation> pred) {
        ResourceLocation probeBlock = ResourceLocation.fromNamespaceAndPath("minecraft", "blocks/stone");
        ResourceLocation probeChest = ResourceLocation.fromNamespaceAndPath("minecraft", "chests/simple_dungeon");
        ResourceLocation probeEntity = ResourceLocation.fromNamespaceAndPath("minecraft", "entities/zombie");
        ResourceLocation probeFish = ResourceLocation.fromNamespaceAndPath("minecraft", "gameplay/fishing/fish");
        ResourceLocation probeEquip = ResourceLocation.fromNamespaceAndPath("minecraft", "equipment/trial_chamber");
        ResourceLocation probeArch = ResourceLocation.fromNamespaceAndPath("minecraft", "archaeology/desert_well");
        ResourceLocation probeGift = ResourceLocation.fromNamespaceAndPath("minecraft", "gameplay/hero_of_the_village/armorer_gift");
        ResourceLocation probeBarter = ResourceLocation.fromNamespaceAndPath("minecraft", "gameplay/piglin_bartering");
        ResourceLocation probeShear = ResourceLocation.fromNamespaceAndPath("minecraft", "shearing/bogged");
        ResourceLocation probeOther = ResourceLocation.fromNamespaceAndPath("minecraft", "gameplay/cat_morning_custom");
        try {
            return switch (bucket) {
                case TYPE_BLOCK -> pred.test(probeBlock) && !pred.test(probeChest) && !pred.test(probeEntity);
                case TYPE_CHEST -> pred.test(probeChest) && !pred.test(probeBlock) && !pred.test(probeEntity);
                case TYPE_FISHING -> pred.test(probeFish) && !pred.test(probeBlock) && !pred.test(probeOther);
                case TYPE_ENTITY -> pred.test(probeEntity) && !pred.test(probeBlock) && !pred.test(probeChest);
                case TYPE_EQUIPMENT -> pred.test(probeEquip) && !pred.test(probeBlock) && !pred.test(probeEntity);
                case TYPE_ARCHAEOLOGY -> pred.test(probeArch) && !pred.test(probeBlock) && !pred.test(probeChest);
                case TYPE_GIFT -> pred.test(probeGift) && !pred.test(probeBlock) && !pred.test(probeBarter);
                case TYPE_PIGLIN_BARTER -> pred.test(probeBarter) && !pred.test(probeBlock) && !pred.test(probeGift);
                case TYPE_SHEARING -> pred.test(probeShear) && !pred.test(probeBlock) && !pred.test(probeEntity);
                case TYPE_ALWAYS -> pred.test(probeBlock) && pred.test(probeChest) && pred.test(probeOther);
                case TYPE_NEVER -> !pred.test(probeBlock) && !pred.test(probeChest) && !pred.test(probeEntity) && !pred.test(probeOther);
                default -> false;
            };
        } catch (Throwable ignored) {
            return false;
        }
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
            if (!(rawSet instanceof HolderSet<?> holderSet)) {
                return null;
            }
            try {
                ArrayList<EntityType<?>> types = new ArrayList<>();
                Set<EntityType<?>> dedup = Collections.newSetFromMap(new IdentityHashMap<>());
                for (Holder<?> holder : holderSet) {
                    Object val = holder.value();
                    if (!(val instanceof EntityType<?> et)) {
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
     * 战利品表 ID 修改器倒排索引（在后台线程构建与查询）。
     */
    public static final class TableIndex {
        private final HashMap<ResourceLocation, List<SlotMod>> byExactTable = new HashMap<>();
        private final HashMap<String, List<SlotMod>> byNamespace = new HashMap<>();
        @SuppressWarnings("unchecked")
        private final List<SlotMod>[] byLootType = new List[TYPE_BUCKET_COUNT];
        private final ArrayList<SlotMod> alwaysMatch = new ArrayList<>();
        private final ArrayList<FallbackTableMod> fallbackMods = new ArrayList<>();
        private final int[] seenStamp;
        private final ArrayList<SlotMod> scratch = new ArrayList<>(16);
        private int stamp = 0;

        public final int totalCount;
        public final int exactTableCount;
        public final int namespaceCount;
        public final int lootTypeCount;
        public final int alwaysCount;
        public final int prunedCount;
        public final int fallbackCount;

        private TableIndex(List<ILootModifier<?>> tableMods, boolean enableSoftIndex) {
            this.totalCount = tableMods.size();
            this.seenStamp = new int[this.totalCount];
            for (int i = 0; i < TYPE_BUCKET_COUNT; ++i) {
                this.byLootType[i] = new ArrayList<>();
            }

            Map<Class<?>, Integer> typeLambdaMap = enableSoftIndex ? getLootTypeLambdaBuckets() : Collections.emptyMap();
            int exactCnt = 0;
            int nsCnt = 0;
            int typeCnt = 0;
            int alwaysCnt = 0;
            int prunedCnt = 0;
            int fbCnt = 0;

            for (int slot = 0; slot < tableMods.size(); ++slot) {
                ILootModifier<?> m = tableMods.get(slot);
                SlotMod sm = new SlotMod(slot, m);
                if (enableSoftIndex && LOOTJS_TABLE.equals(m.getClass().getName())) {
                    Object rawPreds = readField(m, "predicates");
                    if (rawPreds instanceof List<?> predList) {
                        HashSet<ResourceLocation> exactTables = new HashSet<>();
                        HashSet<String> namespaces = new HashSet<>();
                        ArrayList<Predicate<ResourceLocation>> extras = new ArrayList<>();
                        int[] flags = new int[2]; // [0]=战利品类型掩码，[1]=恒真标记
                        boolean decomposedOk = true;
                        for (int i = 0; i < predList.size(); ++i) {
                            if (!decomposeTablePredicate(predList.get(i), typeLambdaMap, exactTables, namespaces, flags, extras, 0)) {
                                decomposedOk = false;
                                break;
                            }
                        }
                        if (decomposedOk) {
                            if (flags[1] != 0) {
                                ++alwaysCnt;
                                this.alwaysMatch.add(sm);
                            } else if (exactTables.isEmpty() && namespaces.isEmpty() && flags[0] == 0 && extras.isEmpty()) {
                                ++prunedCnt;
                            } else {
                                if (!exactTables.isEmpty()) {
                                    ++exactCnt;
                                    for (ResourceLocation rl : exactTables) {
                                        this.byExactTable.computeIfAbsent(rl, k -> new ArrayList<>(2)).add(sm);
                                    }
                                }
                                if (!namespaces.isEmpty()) {
                                    ++nsCnt;
                                    for (String ns : namespaces) {
                                        this.byNamespace.computeIfAbsent(ns, k -> new ArrayList<>(2)).add(sm);
                                    }
                                }
                                if (flags[0] != 0) {
                                    ++typeCnt;
                                    for (int b = 0; b < TYPE_BUCKET_COUNT; ++b) {
                                        if ((flags[0] & (1 << b)) != 0) {
                                            this.byLootType[b].add(sm);
                                        }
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
                }
                ++fbCnt;
                this.fallbackMods.add(new FallbackTableMod(sm, null));
            }

            this.exactTableCount = exactCnt;
            this.namespaceCount = nsCnt;
            this.lootTypeCount = typeCnt;
            this.alwaysCount = alwaysCnt;
            this.prunedCount = prunedCnt;
            this.fallbackCount = fbCnt;
        }

        public static TableIndex build(List<ILootModifier<?>> tableMods) {
            return new TableIndex(tableMods, AlioptConfig.enableLegacyModifierOpt());
        }

        @SuppressWarnings("unchecked")
        private static boolean decomposeTablePredicate(
                Object predObj,
                Map<Class<?>, Integer> typeLambdaMap,
                Set<ResourceLocation> exactTables,
                Set<String> namespaces,
                int[] flags,
                List<Predicate<ResourceLocation>> extras,
                int depth
        ) {
            if (!(predObj instanceof Predicate<?>)) {
                return false;
            }
            if (depth > 16) {
                extras.add((Predicate<ResourceLocation>) predObj);
                return true;
            }
            Class<?> cls = predObj.getClass();
            String clsName = cls.getName();
            if (LOOTJS_ID_BY_LOCATION.equals(clsName)) {
                Object loc = readField(predObj, "location");
                if (loc instanceof ResourceLocation rl) {
                    exactTables.add(rl);
                    return true;
                }
                return false;
            }
            if (LOOTJS_ID_BY_MOD.equals(clsName)) {
                Object mod = readField(predObj, "mod");
                if (mod instanceof String ns) {
                    namespaces.add(ns);
                    return true;
                }
                return false;
            }
            if (LOOTJS_ID_OR.equals(clsName)) {
                Object filtersObj = readField(predObj, "filters");
                if (!(filtersObj instanceof List<?> filters)) {
                    return false;
                }
                for (int i = 0; i < filters.size(); ++i) {
                    if (!decomposeTablePredicate(filters.get(i), typeLambdaMap, exactTables, namespaces, flags, extras, depth + 1)) {
                        return false;
                    }
                }
                return true;
            }
            Integer typeBucket = typeLambdaMap.get(cls);
            if (typeBucket != null) {
                if (typeBucket == TYPE_ALWAYS) {
                    flags[1] = 1;
                } else if (typeBucket >= 0 && typeBucket < TYPE_BUCKET_COUNT) {
                    flags[0] |= (1 << typeBucket);
                }
                // TYPE_NEVER 在逻辑或中恒为 false，直接忽略
                return true;
            }
            extras.add((Predicate<ResourceLocation>) predObj);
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

            collectBucket(this.alwaysMatch, curStamp);
            if (!this.byExactTable.isEmpty()) {
                collectBucket(this.byExactTable.get(location), curStamp);
            }
            if (!this.byNamespace.isEmpty()) {
                collectBucket(this.byNamespace.get(location.getNamespace()), curStamp);
            }

            String path = location.getPath();
            if (path.startsWith("blocks/")) {
                collectBucket(this.byLootType[TYPE_BLOCK], curStamp);
            } else if (path.startsWith("chests/")) {
                collectBucket(this.byLootType[TYPE_CHEST], curStamp);
            } else if (path.startsWith("entities/")) {
                collectBucket(this.byLootType[TYPE_ENTITY], curStamp);
            } else if (path.startsWith("gameplay/fishing")) {
                collectBucket(this.byLootType[TYPE_FISHING], curStamp);
            } else if (path.startsWith("equipment/")) {
                collectBucket(this.byLootType[TYPE_EQUIPMENT], curStamp);
            } else if (path.startsWith("archaeology/")) {
                collectBucket(this.byLootType[TYPE_ARCHAEOLOGY], curStamp);
            } else if (path.startsWith("shearing/")) {
                collectBucket(this.byLootType[TYPE_SHEARING], curStamp);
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
                "[aliopt] Legacy ILootModifier index: build={}ms, match={}ms | block(total={}, idx={}, always={}, pruned={}, fb={}) | entity(total={}, idx={}, pruned={}, fb={}) | table(total={}, exact={}, ns={}, type={}, always={}, pruned={}, fb={}) | unbounded={}",
                buildMs, matchMs,
                blockIndex.totalCount, blockIndex.indexedCount, blockIndex.alwaysCount, blockIndex.prunedCount, blockIndex.fallbackCount,
                entityIndex.totalCount, entityIndex.indexedCount, entityIndex.prunedCount, entityIndex.fallbackCount,
                tableIndex.totalCount, tableIndex.exactTableCount, tableIndex.namespaceCount, tableIndex.lootTypeCount, tableIndex.alwaysCount, tableIndex.prunedCount, tableIndex.fallbackCount,
                unboundedCount
        );
    }
}
