package com.hp.aliopt.mixin.client;

import com.hp.aliopt.config.AlioptConfig;
import com.hp.aliopt.opt.ClientRenderOptHelper;
import com.yanny.aci.api.NumberInterval;
import com.yanny.ali.api.IDataNode;
import com.yanny.ali.api.IItemNode;
import com.yanny.ali.plugin.client.TooltipUtils;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * 优化客户端 TooltipUtils（1.20.1 Forge / C2）：
 * 1. getSlotCount 按 IItemNode 实例记忆化 NumberInterval，避免每帧重复计算 slotBounds 与展开标签。
 * 2. getDisplayedOption 对单选项直接 O(1) 返回，多选项采用无 Stream 索引循环。
 */
@Mixin(value = TooltipUtils.class, remap = false)
public abstract class MixinClientTooltipUtils {
    @Inject(method = "getSlotCount", at = @At("HEAD"), cancellable = true)
    private static void aliopt$cachedGetSlotCount(IItemNode node, CallbackInfoReturnable<NumberInterval> cir) {
        if (AlioptConfig.enableClientRenderOpt()) {
            cir.setReturnValue(ClientRenderOptHelper.getSlotCountCached(node));
        }
    }

    @Inject(method = "getDisplayedOption", at = @At("HEAD"), cancellable = true)
    private static void aliopt$fastGetDisplayedOption(List<IDataNode> options, ItemStack displayed, CallbackInfoReturnable<IDataNode> cir) {
        if (!AlioptConfig.enableClientRenderOpt()) {
            return;
        }
        int optSize = options.size();
        if (optSize == 1) {
            cir.setReturnValue(options.get(0));
            return;
        }
        for (int i = 0; i < optSize; ++i) {
            IDataNode option = options.get(i);
            List<ItemStack> items = ((IItemNode) option).getItems();
            for (int j = 0; j < items.size(); ++j) {
                if (ItemStack.isSameItemSameTags(items.get(j), displayed)) {
                    cir.setReturnValue(option);
                    return;
                }
            }
        }
        cir.setReturnValue(options.get(0));
    }
}
