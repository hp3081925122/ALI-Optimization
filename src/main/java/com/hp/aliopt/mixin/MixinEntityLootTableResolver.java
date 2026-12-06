package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.ali.api.ICommonUtils;
import com.yanny.ali.configuration.AliConfig;
import com.yanny.ali.plugin.common.EntityClasses;
import com.yanny.ali.plugin.common.EntityLootTableResolver;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.storage.loot.LootTable;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 优化 EntityLootTableResolver（S6）：
 * 1. scanNamespace 借助进程级缓存的 EntityClasses 跳过已知非 Mob 实体类型（投射物/载具/展示实体等），直接减少服务端主线程 Entity 实例化开销。
 * 2. resolveAll 使用零分配 ResourceLocation 字典序比较器，并复用第一轮解析结果避免第二轮重复 resolve。
 */
@Mixin(value = EntityLootTableResolver.class, remap = false)
public abstract class MixinEntityLootTableResolver {
    @Unique
    private static final String ALIOPT_ENTITY_PREFIX = "entities/";

    @Unique
    private static final EntityClasses ALIOPT_ENTITY_CLASSES = new EntityClasses();

    @Unique
    private static final Comparator<ResourceLocation> ALIOPT_RL_COMPARATOR = MixinEntityLootTableResolver::aliopt$compareResourceLocation;

    @Shadow
    @Final
    private static Logger LOGGER;

    @Shadow
    @Final
    private Map<ResourceLocation, List<EntityType<?>>> typesByLootTable;

    @Shadow
    @Final
    private Set<String> scannedNamespaces;

    @Shadow
    @Final
    private ICommonUtils utils;

    @Shadow
    public abstract List<EntityType<?>> resolve(ResourceLocation lootTable);

    @Shadow
    public abstract List<Entity> getEntities(EntityType<?> type);

    @Shadow
    private void addMapping(ResourceLocation lootTable, EntityType<?> type, @Nullable EntityLootTableResolver.PageReason reason) {
        throw new AssertionError();
    }

    @Shadow
    @Nullable
    private EntityLootTableResolver.PageReason reason(ResourceLocation lootTable, List<EntityType<?>> types) {
        throw new AssertionError();
    }

    @Inject(method = "scanNamespace", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastScanNamespace(ResourceLocation lootTable, CallbackInfoReturnable<List<EntityType<?>>> cir) {
        if (!AlioptConfig.enableEntityScanOpt()) {
            return;
        }
        String namespace = lootTable.getNamespace();
        if (this.scannedNamespaces.add(namespace)) {
            long startTime = System.currentTimeMillis();
            int scannedTypes = 0;
            for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
                if (type == EntityType.PLAYER) {
                    continue;
                }
                ResourceLocation typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(type);
                if (!typeKey.getNamespace().equals(namespace)) {
                    continue;
                }
                // 若通过缓存反射已确认该实体类型并非 Mob 子类，则无需在主线程实例化实体
                Class<?> entityClass = ALIOPT_ENTITY_CLASSES.find(type);
                if (entityClass != null && !Mob.class.isAssignableFrom(entityClass)) {
                    continue;
                }
                ++scannedTypes;
                List<Entity> created = this.getEntities(type);
                for (int i = 0; i < created.size(); ++i) {
                    Entity entity = created.get(i);
                    if (entity instanceof Mob mob) {
                        ResourceKey<LootTable> entityLootTable = mob.getLootTable();
                        if (entityLootTable != null) {
                            this.addMapping(entityLootTable.location(), type, null);
                        }
                    }
                }
            }
            LOGGER.warn("Loot table {} belongs to no entity by its id, had to create {} entities of {} to find out ({}ms). Declare it in the entityLootTables configuration to skip this.",
                    lootTable, scannedTypes, namespace, System.currentTimeMillis() - startTime);
        }
        List<EntityType<?>> types = this.typesByLootTable.get(lootTable);
        if (types == null) {
            if (((AliConfig) this.utils.getConfiguration()).logMoreStatistics) {
                LOGGER.info("Loot table {} belongs to no entity, treating it as gameplay loot", lootTable);
            }
            cir.setReturnValue(Collections.emptyList());
            return;
        }
        cir.setReturnValue(types);
    }

    @Inject(method = "resolveAll", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastResolveAll(Collection<ResourceLocation> lootTables, CallbackInfoReturnable<List<EntityLootTableResolver.EntityPage>> cir) {
        if (!AlioptConfig.enableEntityScanOpt()) {
            return;
        }
        ArrayList<ResourceLocation> sorted = new ArrayList<>(lootTables);
        sorted.sort((a, b) -> {
            boolean aEnt = a.getPath().startsWith(ALIOPT_ENTITY_PREFIX);
            boolean bEnt = b.getPath().startsWith(ALIOPT_ENTITY_PREFIX);
            if (aEnt != bEnt) {
                return aEnt ? -1 : 1;
            }
            return aliopt$compareResourceLocation(a, b);
        });

        HashMap<EntityType<?>, TreeSet<ResourceLocation>> tablesByType = new HashMap<>(256);
        HashMap<ResourceLocation, List<EntityType<?>>> resolvedCache = new HashMap<>(Math.max(16, sorted.size()));
        for (int i = 0; i < sorted.size(); ++i) {
            ResourceLocation lootTable = sorted.get(i);
            List<EntityType<?>> types = this.resolve(lootTable);
            if (!types.isEmpty()) {
                resolvedCache.put(lootTable, types);
                tablesByType.computeIfAbsent(types.get(0), k -> new TreeSet<>(ALIOPT_RL_COMPARATOR)).add(lootTable);
            }
        }

        ArrayList<EntityLootTableResolver.EntityPage> result = new ArrayList<>(resolvedCache.size());
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            TreeSet<ResourceLocation> tables = tablesByType.get(type);
            if (tables == null) {
                continue;
            }
            for (ResourceLocation lootTable : tables) {
                List<EntityType<?>> types = this.typesByLootTable.get(lootTable);
                if (types == null) {
                    types = resolvedCache.get(lootTable);
                    if (types == null) {
                        types = this.resolve(lootTable);
                    }
                }
                result.add(new EntityLootTableResolver.EntityPage(lootTable, types, this.reason(lootTable, types)));
            }
        }
        cir.setReturnValue(result);
    }

    /**
     * 与 ResourceLocation.toString().compareTo(...) 逐字符完全等价的零分配比较。
     */
    @Unique
    private static int aliopt$compareResourceLocation(ResourceLocation a, ResourceLocation b) {
        String nsA = a.getNamespace();
        String nsB = b.getNamespace();
        String pA = a.getPath();
        String pB = b.getPath();
        int lenA = nsA.length() + 1 + pA.length();
        int lenB = nsB.length() + 1 + pB.length();
        int lim = Math.min(lenA, lenB);
        int nsLenA = nsA.length();
        int nsLenB = nsB.length();
        for (int i = 0; i < lim; ++i) {
            char cA = i < nsLenA ? nsA.charAt(i) : (i == nsLenA ? ':' : pA.charAt(i - nsLenA - 1));
            char cB = i < nsLenB ? nsB.charAt(i) : (i == nsLenB ? ':' : pB.charAt(i - nsLenB - 1));
            if (cA != cB) {
                return cA - cB;
            }
        }
        return lenA - lenB;
    }
}
