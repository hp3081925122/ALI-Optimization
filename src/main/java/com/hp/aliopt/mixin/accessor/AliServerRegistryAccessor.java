package com.hp.aliopt.mixin.accessor;

import com.yanny.aci.manager.ManagedRegistry;
import com.yanny.ali.manager.AliServerRegistry;
import com.yanny.ali.plugin.glm.ILootContextPreparer;
import com.yanny.ali.plugin.glm.IPageResolver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * 访问 AliServerRegistry 内部的页面解析器注册表与上下文准备器列表。
 */
@Mixin(value = AliServerRegistry.class, remap = false)
public interface AliServerRegistryAccessor {
    @Accessor("pageResolvers")
    ManagedRegistry<Class<?>, IPageResolver<Object>> aliopt$getPageResolvers();

    @Accessor("lootContextPreparers")
    List<ILootContextPreparer> aliopt$getLootContextPreparers();
}
