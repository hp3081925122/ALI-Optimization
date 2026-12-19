package com.hp.aliopt;

import net.minecraftforge.fml.loading.FMLLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Mixin 条件加载插件：
 * 1. 按运行时已安装模组决定是否启用可选兼容 Mixin（JEI / EMI / REI）。
 * 2. 若检测到 ALI-JobSites-Fix 等覆写 GenericUtils.getJobSites 的补丁模组，自动跳过本模组的 getJobSites Mixin 以避免冲突。
 */
public final class AlioptMixinPlugin implements IMixinConfigPlugin {
    private boolean jeiLoaded;
    private boolean emiLoaded;
    private boolean reiLoaded;
    private boolean jobSitesFixLoaded;

    @Override
    public void onLoad(String mixinPackage) {
        this.jeiLoaded = isModLoaded("jei");
        this.emiLoaded = isModLoaded("emi");
        this.reiLoaded = isModLoaded("roughlyenoughitems");
        this.jobSitesFixLoaded = isModLoaded("ali_jobsites_fix")
                || isModLoaded("alijobsitesfix")
                || isModLoaded("jobsitesfix")
                || isModLoaded("ali-jobsites-fix");
    }

    private static boolean isModLoaded(String modId) {
        try {
            return FMLLoader.getLoadingModList() != null
                    && FMLLoader.getLoadingModList().getModFileById(modId) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (!AliGeneration.SUPPORTED) {
            return false;
        }
        if (mixinClassName.contains(".v3.")) {
            return AliGeneration.MODERN;
        }
        if (mixinClassName.contains(".legacy.") || mixinClassName.endsWith(".MixinNodeUtils")
                || mixinClassName.endsWith(".MixinEntityLootCategory") || mixinClassName.endsWith(".MixinBlockLootCategory")) {
            return !AliGeneration.MODERN;
        }
        if (mixinClassName.contains(".jei.")) {
            return this.jeiLoaded;
        }
        if (mixinClassName.contains(".emi.")) {
            return this.emiLoaded;
        }
        if (mixinClassName.contains(".rei.")) {
            return this.reiLoaded;
        }
        if (mixinClassName.endsWith(".MixinGenericUtilsJobSites")) {
            return !this.jobSitesFixLoaded;
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
