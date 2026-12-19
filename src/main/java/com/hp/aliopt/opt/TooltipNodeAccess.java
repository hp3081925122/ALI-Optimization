package com.hp.aliopt.opt;

import com.yanny.aci.tooltip.TooltipNodePalette;
import com.yanny.aci.tooltip.CacheKey;

/**
 * 挂接在 TooltipNode 上的内部访问接口，用于 O(1) 获取所属调色板索引 ID（S5）。
 */
public interface TooltipNodeAccess {
    CacheKey aliopt$decodedKey();

    int aliopt$getPaletteId(TooltipNodePalette owner);

    void aliopt$setPaletteId(TooltipNodePalette owner, int id);
}
