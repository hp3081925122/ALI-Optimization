package com.hp.aliopt.opt;

import com.yanny.aci.tooltip.TooltipNode;

/**
 * 挂接在 TooltipNodePalette 上的内部访问接口，用于零分配获取空节点单例（S2）。
 */
public interface TooltipPaletteAccess {
    TooltipNode aliopt$getOrCreateEmpty();
}
