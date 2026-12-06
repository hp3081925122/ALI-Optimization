package com.hp.aliopt.opt;

import com.yanny.aci.CommonLogUtils;
import com.yanny.ali.api.IDataNode;
import com.yanny.ali.api.IItemNode;
import com.yanny.ali.api.ListNode;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 客户端通用数据处理辅助（不依赖 JEI，适用于 JEI / EMI / REI 全部配方查看器）。
 */
public final class ClientProcessHelper {
    private static volatile List<Holder.Reference<PoiType>> cachedPoiHolders;
    private static volatile int cachedPoiRegistrySize = -1;

    private ClientProcessHelper() {
    }

    /**
     * 对无自定义组件补丁的普通 ItemStack 按 Item 引用做单次解析期可见性缓存，大幅减少重复可见性查询。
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

    /**
     * 单列表累加收集节点树内的全部物品，消除原版递归每层分配临时 ArrayList 的开销。
     */
    public static List<ItemStack> collectItemsFast(IDataNode node) {
        ArrayList<ItemStack> out = new ArrayList<>(4);
        collectItemsInto(node, out);
        return out;
    }

    private static void collectItemsInto(IDataNode node, List<ItemStack> out) {
        if (node instanceof ListNode listNode) {
            List<IDataNode> children = listNode.nodes();
            for (int i = 0; i < children.size(); ++i) {
                collectItemsInto(children.get(i), out);
            }
        } else if (node instanceof IItemNode itemNode) {
            out.addAll(itemNode.getItems());
        }
    }

    /**
     * 复用已收集的 POI 注册表持有者列表解析村民工作站点方块，避免每个职业重复遍历流。
     */
    public static Set<Block> getJobSitesFast(@Nullable VillagerProfession profession) {
        if (profession == null) {
            return Set.of();
        }
        Predicate<Holder<PoiType>> acquirableJobSite = profession.acquirableJobSite();
        try {
            List<Holder.Reference<PoiType>> holders = getPoiHolders();
            HashSet<Block> blocks = null;
            for (int i = 0; i < holders.size(); ++i) {
                Holder.Reference<PoiType> holder = holders.get(i);
                if (acquirableJobSite.test(holder)) {
                    if (blocks == null) {
                        blocks = new HashSet<>(4);
                    }
                    for (BlockState state : holder.value().matchingStates()) {
                        blocks.add(state.getBlock());
                    }
                }
            }
            return blocks != null ? blocks : Set.of();
        } catch (Throwable e) {
            CommonLogUtils.getLogger("ali").warn("Failed to resolve job sites for profession {} with error {}", profession.name(), e.getMessage(), e);
            return Set.of();
        }
    }

    private static List<Holder.Reference<PoiType>> getPoiHolders() {
        int currentSize = BuiltInRegistries.POINT_OF_INTEREST_TYPE.size();
        List<Holder.Reference<PoiType>> cached = cachedPoiHolders;
        if (cached != null && cachedPoiRegistrySize == currentSize) {
            return cached;
        }
        List<Holder.Reference<PoiType>> built = BuiltInRegistries.POINT_OF_INTEREST_TYPE.listElements().toList();
        cachedPoiHolders = built;
        cachedPoiRegistrySize = currentSize;
        return built;
    }
}
