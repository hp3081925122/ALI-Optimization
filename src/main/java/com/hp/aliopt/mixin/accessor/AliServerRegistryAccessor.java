package com.hp.aliopt.mixin.accessor;

import com.yanny.aci.manager.ManagedRegistry;
import com.yanny.ali.manager.AliServerRegistry;
import com.yanny.ali.plugin.glm.ILootContextPreparer;
import com.yanny.ali.plugin.glm.IPageResolver;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootTable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;
import java.util.Map;

/**
 * 访问 AliServerRegistry 内部的页面解析器注册表、上下文准备器列表与战利品表映射。
 */
@Mixin(value = AliServerRegistry.class, remap = false)
public interface AliServerRegistryAccessor {
    @Accessor("pageResolvers")
    ManagedRegistry<Class<?>, IPageResolver<Object>> aliopt$getPageResolvers();

    @Accessor("lootContextPreparers")
    List<ILootContextPreparer> aliopt$getLootContextPreparers();

    @Accessor("lootTableMap")
    Map<ResourceLocation, LootTable> aliopt$getLootTableMap();
}
