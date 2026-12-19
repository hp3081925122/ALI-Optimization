package com.hp.aliopt.opt;

import com.hp.aliopt.AliGeneration;
import com.yanny.ali.api.IDataNode;
import com.yanny.ali.api.ILootModifier;
import com.yanny.ali.api.IServerUtils;
import com.yanny.ali.manager.AliServerRegistry;
import com.yanny.ali.plugin.common.nodes.LootTableNode;
import com.yanny.ali.plugin.glm.IGlobalLootModifierWrapper;
import com.yanny.ali.plugin.glm.IPageLootModifier;
import com.yanny.ali.plugin.glm.LootPage;
import com.yanny.ali.plugin.glm.PageMatch;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootTable;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 隔离两代互不兼容的掉落模型。每个构建只使用一个实现，跨版本边界的列表不混入另一代的元素。
 */
public interface LootApi {
    LootApi INSTANCE = create();

    private static LootApi create() {
        if (!AliGeneration.MODERN) {
            return new Ali2LootApi();
        }
        // 新版实现在独立源码集中编译，启动时只解析一次，构建及逐项匹配均为直接调用。
        try {
            return Class.forName("com.hp.aliopt.opt.Ali3LootApi", true, LootApi.class.getClassLoader())
                    .asSubclass(LootApi.class).getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to load ALI 3 support", e);
        }
    }

    List<?> operations(ILootModifier<?> modifier);

    List<?> operations(IPageLootModifier modifier, LootPage page, PageMatch match);

    boolean matches(Object operation, ItemStack stack);

    boolean alwaysMatches(Object source, Object operation, boolean checkLootJs);

    boolean addsItems(Object operation);

    Optional<IPageLootModifier> autoDetected(IServerUtils utils, IGlobalLootModifierWrapper modifier);

    void clearModifiers();

    void clearParseCaches();

    Tables tables(AliServerRegistry registry);

    interface Tables {
        Set<ResourceLocation> references(Map<ResourceLocation, LootTable> tables, Map<ResourceLocation, LootTable> fakeTables);

        IDataNode parse(@Nullable LootTable table, List<?> operations, @Nullable LootTableNode cachedPlain);

        // 只有能精确还原物品栈时才跳过完整解析。
        default boolean collectItems(LootTable table, List<ItemStack> out) {
            return false;
        }
    }
}
