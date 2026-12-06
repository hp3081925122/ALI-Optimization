package com.hp.aliopt.opt;

import net.minecraft.resources.ResourceLocation;

/**
 * 附加在原版 LootContext 上的探测追踪接口，用于检测条件测试期间是否读取了 queriedLootTableId 及强制重置查询表 ID。
 */
public interface ProbeLootContextAccess {
    void aliopt$beginTableIdTrack();

    boolean aliopt$endTableIdTrack();

    void aliopt$clearVisited();

    void aliopt$forceSetQueriedLootTableId(ResourceLocation id);
}
