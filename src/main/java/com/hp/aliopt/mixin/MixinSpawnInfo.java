package com.hp.aliopt.mixin;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.FastLookupSortedSet;
import com.yanny.aci.spawn.SpawnInfo;
import com.yanny.aci.tooltip.TooltipNode;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 优化 ACI SpawnInfo（H3）：
 * 1. 构造期将 dimensionBiomes 包装为 O(1) 查询且保序的 FastLookupSortedSet，将 structureBiomes 转为 HashSet，消除 Collections.disjoint 的 TreeSet O(B log B) 开销。
 * 2. buildEntityTooltip 对无任何群系与结构刷怪配置的实体 O(1) 早退返回空节点，避免空转扫描全维度与全群系。
 * 3. 使用 ThreadLocal DecimalFormat 替代非线程安全的静态 COST_FORMAT。
 */
@Mixin(value = SpawnInfo.class, remap = false)
public abstract class MixinSpawnInfo {
    @Unique
    private static final ThreadLocal<DecimalFormat> ALIOPT_COST_FORMAT = ThreadLocal.withInitial(
            () -> new DecimalFormat("0.###", DecimalFormatSymbols.getInstance(Locale.ROOT))
    );

    @Shadow
    @Final
    private Map<ResourceLocation, Set<ResourceLocation>> dimensionBiomes;

    @Shadow
    @Final
    private Map<ResourceLocation, Set<ResourceLocation>> structureBiomes;

    @Shadow
    @Final
    private Map<EntityType<?>, Map<ResourceLocation, List<?>>> entityBiomes;

    @Shadow
    @Final
    private Map<EntityType<?>, Map<ResourceLocation, List<?>>> entityStructures;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void aliopt$wrapBiomeSetsForFastLookup(CallbackInfo ci) {
        if (!AlioptConfig.enablePageCollectionOpt()) {
            return;
        }
        for (Map.Entry<ResourceLocation, Set<ResourceLocation>> entry : this.dimensionBiomes.entrySet()) {
            Set<ResourceLocation> value = entry.getValue();
            if (value != null && !value.isEmpty() && !(value instanceof FastLookupSortedSet)) {
                entry.setValue(new FastLookupSortedSet<>(value));
            }
        }
        for (Map.Entry<ResourceLocation, Set<ResourceLocation>> entry : this.structureBiomes.entrySet()) {
            Set<ResourceLocation> value = entry.getValue();
            if (value != null && !value.isEmpty() && !(value instanceof HashSet)) {
                entry.setValue(new HashSet<>(value));
            }
        }
    }

    @Inject(method = "buildEntityTooltip", at = @At("HEAD"), cancellable = true)
    private void aliopt$fastEmptyEntitySpawnTooltip(EntityType<?> type, CallbackInfoReturnable<TooltipNode> cir) {
        if (!AlioptConfig.enablePageCollectionOpt()) {
            return;
        }
        Map<ResourceLocation, List<?>> biomes = this.entityBiomes.get(type);
        Map<ResourceLocation, List<?>> structures = this.entityStructures.get(type);
        if ((biomes == null || biomes.isEmpty()) && (structures == null || structures.isEmpty())) {
            cir.setReturnValue(TooltipNode.empty());
        }
    }

    @Redirect(
            method = "addSpawn",
            at = @At(value = "INVOKE", target = "Ljava/text/DecimalFormat;format(D)Ljava/lang/String;")
    )
    private static String aliopt$threadSafeCostFormat(DecimalFormat ignored, double value) {
        return ALIOPT_COST_FORMAT.get().format(value);
    }
}
