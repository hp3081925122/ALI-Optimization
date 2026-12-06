package com.hp.aliopt.mixin.client;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ClientProcessHelper;
import com.yanny.ali.compatibility.common.GenericUtils;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.level.block.Block;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

/**
 * 独立拆分的村民工作站点查询缓存 Mixin：
 * 若检测到 ALI-JobSites-Fix 等覆写 getJobSites 的补丁模组，由 AlioptMixinPlugin 自动跳过本 Mixin。
 */
@Mixin(value = GenericUtils.class, remap = false)
public abstract class MixinGenericUtilsJobSites {
    @Inject(method = "getJobSites", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetJobSites(@Nullable VillagerProfession profession, CallbackInfoReturnable<Set<Block>> cir) {
        if (AlioptConfig.enableClientProcessOpt()) {
            cir.setReturnValue(ClientProcessHelper.getJobSitesFast(profession));
        }
    }
}
