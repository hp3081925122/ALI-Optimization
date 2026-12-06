package com.hp.aliopt;

import com.hp.aliopt.config.AlioptConfig;
import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import org.slf4j.Logger;

/**
 * ALI Optimization 模组入口：注册通用与客户端配置开关。
 */
@Mod(Aliopt.MOD_ID)
public final class Aliopt {
    public static final String MOD_ID = "aliopt";
    public static final Logger LOGGER = LogUtils.getLogger();

    public Aliopt(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.COMMON, AlioptConfig.COMMON_SPEC);
        modContainer.registerConfig(ModConfig.Type.CLIENT, AlioptConfig.CLIENT_SPEC);
        LOGGER.info("[aliopt] Loaded ALI Optimization addon");
    }
}
