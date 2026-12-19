package com.hp.aliopt;

import net.neoforged.fml.loading.FMLLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Mixin 条件加载插件：按运行时已安装模组决定是否启用可选兼容 Mixin（JEI / REI）。
 */
public final class AlioptMixinPlugin implements IMixinConfigPlugin {
    private boolean jeiLoaded;
    private boolean reiLoaded;

    @Override
    public void onLoad(String mixinPackage) {
        this.jeiLoaded = isModLoaded("jei");
        this.reiLoaded = isModLoaded("roughlyenoughitems");
    }

    private static boolean isModLoaded(String modId) {
        try {
            FMLLoader loader = FMLLoader.getCurrentOrNull();
            return loader != null
                    && loader.getLoadingModList() != null
                    && loader.getLoadingModList().getModFileById(modId) != null;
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
        if (mixinClassName.contains(".rei.")) {
            return this.reiLoaded;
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
