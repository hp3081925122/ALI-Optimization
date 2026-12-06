package com.hp.aliopt;

import com.hp.aliopt.config.AlioptConfig;
import com.mojang.logging.LogUtils;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import org.slf4j.Logger;

/**
 * ALI Optimization 模组入口：注册通用与客户端配置开关。
 */
@Mod(Aliopt.MOD_ID)
public final class Aliopt {
    public static final String MOD_ID = "aliopt";
    public static final Logger LOGGER = LogUtils.getLogger();

    public Aliopt() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, AlioptConfig.COMMON_SPEC);
        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, AlioptConfig.CLIENT_SPEC);
        LOGGER.info("[aliopt] Loaded ALI Optimization addon");
    }
}
