package com.hp.aliopt.opt;

import com.hp.aliopt.config.AlioptConfig;
import com.yanny.aci.api.NumberInterval;
import com.yanny.aci.number.NumberFormatter;
import com.yanny.aci.tooltip.NumberOptions;
import com.yanny.aci.tooltip.TooltipLine;
import com.yanny.aci.tooltip.TooltipNode;
import com.yanny.aci.tooltip.TooltipStyle;
import com.yanny.ali.api.IItemNode;
import com.yanny.ali.compatibility.common.TradeLootType;
import com.yanny.ali.compatibility.common.TraderHeader;
import com.yanny.ali.plugin.common.NodeUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 客户端渲染、悬浮提示、槽位数量与文本排版的高性能缓存辅助（C1 / C2 / C6）：
 * 1. 所有缓存均严格有界，并在语言包切换或客户端数据重载（GenericUtils.processData）时自动清空，避免陈旧引用。
 * 2. 仅由客户端 Mixin 调用，绝不向服务端暴露客户端类依赖。
 */
public final class ClientRenderOptHelper {
    private static final int MAX_TOOLTIP_LINES_CACHE = 256;
    private static final int MAX_MULTI_TOOLTIP_CACHE = 128;
    private static final int MAX_SCROLL_LAYOUT_CACHE = 32;
    private static final int MAX_SLOT_COUNT_CACHE = 16384;
    private static final int MAX_TRADER_HEADER_CACHE = 128;
    private static final int MAX_ENTITY_NAME_CACHE = 512;
    private static final int MAX_VIEWPORT_DEPTH = 16;

    /** C1: ThreadLocal 复用 DecimalFormat，避免逐帧逐数字创建格式化器 */
    private static final ThreadLocal<CachedDecimalFormat> DECIMAL_FORMAT = new ThreadLocal<>();

    /** C1: NumberOptions.client 缓存 */
    private static String cachedLangCode;
    private static Locale cachedLocale;
    private static boolean cachedAdvanced;
    private static boolean cachedShowCharts;
    private static NumberOptions cachedNumberOptions;

    /** 语言切换检测指针：一旦 Minecraft 语言实例变化即自动失效全部文本相关缓存 */
    private static Language lastLanguage;

    /** C1: TooltipNode -> 不可变 List<TooltipLine> 的有界 LRU 缓存 */
    private static final LinkedHashMap<TooltipLinesKey, List<TooltipLine>> TOOLTIP_LINES_CACHE =
            new LinkedHashMap<>(384, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<TooltipLinesKey, List<TooltipLine>> eldest) {
                    return size() > MAX_TOOLTIP_LINES_CACHE;
                }
            };

    /** C1/H1: 多节点 List<TooltipNode> -> 不可变 List<TooltipLine> 的有界 LRU 缓存 */
    private static final LinkedHashMap<MultiTooltipLinesKey, List<TooltipLine>> MULTI_TOOLTIP_LINES_CACHE =
            new LinkedHashMap<>(192, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<MultiTooltipLinesKey, List<TooltipLine>> eldest) {
                    return size() > MAX_MULTI_TOOLTIP_CACHE;
                }
            };

    /** H1: EntityType 名称悬浮提示缓存（按 advancedTooltips 分桶，随语言切换清空） */
    private static final IdentityHashMap<EntityType<?>, List<TooltipLine>> ENTITY_NAME_SIMPLE_CACHE = new IdentityHashMap<>(128);
    private static final IdentityHashMap<EntityType<?>, List<TooltipLine>> ENTITY_NAME_ADV_CACHE = new IdentityHashMap<>(128);

    /** H2: AbstractScrollWidget 当前渲染期的内容空间可见视口栈（仅在渲染线程使用） */
    private static int viewportDepth = 0;
    private static final int[] VIEWPORT_MIN_X = new int[MAX_VIEWPORT_DEPTH];
    private static final int[] VIEWPORT_MIN_Y = new int[MAX_VIEWPORT_DEPTH];
    private static final int[] VIEWPORT_MAX_X = new int[MAX_VIEWPORT_DEPTH];
    private static final int[] VIEWPORT_MAX_Y = new int[MAX_VIEWPORT_DEPTH];

    /** C1: ScrollableTooltip 跨实例 Layout 缓存 */
    private static final LinkedHashMap<ScrollLayoutKey, Object> SCROLL_LAYOUT_CACHE =
            new LinkedHashMap<>(48, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<ScrollLayoutKey, Object> eldest) {
                    return size() > MAX_SCROLL_LAYOUT_CACHE;
                }
            };

    /** C2: IItemNode -> NumberInterval 槽位数量缓存 */
    private static final IdentityHashMap<IItemNode, NumberInterval> SLOT_COUNT_CACHE = new IdentityHashMap<>(1024);

    /** C6: TraderHeader 缓存（消除 JeiTradeLoot 每页 6 次重复构建） */
    private static final LinkedHashMap<TraderHeaderKey, TraderHeader> TRADER_HEADER_CACHE =
            new LinkedHashMap<>(192, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<TraderHeaderKey, TraderHeader> eldest) {
                    return size() > MAX_TRADER_HEADER_CACHE;
                }
            };

    private ClientRenderOptHelper() {
    }

    /**
     * 在客户端战利品数据重新解码前清理全部运行期渲染缓存。
     */
    public static void clearClientCaches() {
        TOOLTIP_LINES_CACHE.clear();
        MULTI_TOOLTIP_LINES_CACHE.clear();
        SCROLL_LAYOUT_CACHE.clear();
        SLOT_COUNT_CACHE.clear();
        TRADER_HEADER_CACHE.clear();
        ENTITY_NAME_SIMPLE_CACHE.clear();
        ENTITY_NAME_ADV_CACHE.clear();
        viewportDepth = 0;
        lastLanguage = null;
    }

    private static void checkLanguageEpoch() {
        Language current = Language.getInstance();
        if (current != lastLanguage) {
            TOOLTIP_LINES_CACHE.clear();
            MULTI_TOOLTIP_LINES_CACHE.clear();
            SCROLL_LAYOUT_CACHE.clear();
            TRADER_HEADER_CACHE.clear();
            ENTITY_NAME_SIMPLE_CACHE.clear();
            ENTITY_NAME_ADV_CACHE.clear();
            lastLanguage = current;
        }
    }

    // ==================== C1: DecimalFormat / NumberOptions / TooltipLines / ScrollLayout ====================

    @NotNull
    public static String formatNumber(double value, Locale locale) {
        if (Double.isInfinite(value)) {
            return value > 0.0 ? "\u221e" : "\u2212\u221e";
        }
        DecimalFormat format;
        if (AlioptConfig.enableClientRenderOpt()) {
            CachedDecimalFormat holder = DECIMAL_FORMAT.get();
            if (holder == null || !Objects.equals(holder.locale, locale)) {
                DecimalFormat df = new DecimalFormat("0.##", DecimalFormatSymbols.getInstance(locale));
                df.setRoundingMode(RoundingMode.HALF_UP);
                holder = new CachedDecimalFormat(locale, df);
                DECIMAL_FORMAT.set(holder);
            }
            format = holder.format;
        } else {
            format = new DecimalFormat("0.##", DecimalFormatSymbols.getInstance(locale));
            format.setRoundingMode(RoundingMode.HALF_UP);
        }
        String text = format.format(value);
        if (text.equals("-0")) {
            return "0";
        }
        return text.startsWith("-") ? "\u2212" + text.substring(1) : text;
    }

    @NotNull
    public static NumberOptions getClientNumberOptions(boolean showCharts) {
        Minecraft minecraft = Minecraft.getInstance();
        String selected = minecraft.getLanguageManager().getSelected();
        boolean advanced = minecraft.options.advancedItemTooltips;
        if (cachedNumberOptions != null
                && cachedAdvanced == advanced
                && cachedShowCharts == showCharts
                && Objects.equals(cachedLangCode, selected)) {
            return cachedNumberOptions;
        }
        Locale locale;
        if (Objects.equals(cachedLangCode, selected) && cachedLocale != null) {
            locale = cachedLocale;
        } else {
            int sep = selected.indexOf('_');
            locale = sep >= 0
                    ? new Locale(selected.substring(0, sep), selected.substring(sep + 1))
                    : new Locale(selected);
            cachedLangCode = selected;
            cachedLocale = locale;
        }
        NumberOptions created = new NumberOptions(advanced, showCharts, locale);
        cachedAdvanced = advanced;
        cachedShowCharts = showCharts;
        cachedNumberOptions = created;
        return created;
    }

    @NotNull
    public static List<TooltipLine> getOrComputeTooltipLines(
            TooltipNode tooltip,
            int pad,
            boolean showAdvanced,
            TooltipStyle style,
            NumberOptions options
    ) {
        checkLanguageEpoch();
        TooltipLinesKey key = new TooltipLinesKey(tooltip, pad, showAdvanced, style, options);
        List<TooltipLine> cached = TOOLTIP_LINES_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        List<TooltipLine> raw = tooltip.getLines(pad, showAdvanced, style, options);
        List<TooltipLine> immutable = raw.isEmpty() ? Collections.emptyList() : List.copyOf(raw);
        TOOLTIP_LINES_CACHE.put(key, immutable);
        return immutable;
    }

    @NotNull
    public static List<TooltipLine> getOrComputeTooltipLines(
            List<TooltipNode> tooltips,
            int pad,
            boolean showAdvanced,
            TooltipStyle style,
            NumberOptions options
    ) {
        int size = tooltips.size();
        if (size == 0) {
            return Collections.emptyList();
        }
        if (size == 1) {
            // 直接透传单节点缓存列表引用，保证 ScrollableTooltip 按引用命中的排版缓存 100% 生效
            return getOrComputeTooltipLines(tooltips.get(0), pad, showAdvanced, style, options);
        }
        checkLanguageEpoch();
        TooltipNode[] snapshot = new TooltipNode[size];
        for (int i = 0; i < size; ++i) {
            snapshot[i] = tooltips.get(i);
        }
        MultiTooltipLinesKey key = new MultiTooltipLinesKey(snapshot, pad, showAdvanced, style, options);
        List<TooltipLine> cached = MULTI_TOOLTIP_LINES_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        ArrayList<TooltipLine> merged = new ArrayList<>();
        for (int i = 0; i < size; ++i) {
            merged.addAll(getOrComputeTooltipLines(snapshot[i], pad, showAdvanced, style, options));
        }
        List<TooltipLine> immutable = merged.isEmpty() ? Collections.emptyList() : List.copyOf(merged);
        MULTI_TOOLTIP_LINES_CACHE.put(key, immutable);
        return immutable;
    }

    @Nullable
    public static List<TooltipLine> getCachedEntityNameTooltip(EntityType<?> type, boolean advanced) {
        checkLanguageEpoch();
        return (advanced ? ENTITY_NAME_ADV_CACHE : ENTITY_NAME_SIMPLE_CACHE).get(type);
    }

    public static List<TooltipLine> putCachedEntityNameTooltip(EntityType<?> type, boolean advanced, List<TooltipLine> lines) {
        List<TooltipLine> immutable = lines.isEmpty() ? Collections.emptyList() : List.copyOf(lines);
        IdentityHashMap<EntityType<?>, List<TooltipLine>> map = advanced ? ENTITY_NAME_ADV_CACHE : ENTITY_NAME_SIMPLE_CACHE;
        if (map.size() >= MAX_ENTITY_NAME_CACHE) {
            map.clear();
        }
        map.put(type, immutable);
        return immutable;
    }

    // ==================== H2: 滚动控件内容空间视口栈 ====================

    public static void pushViewport(int minX, int minY, int maxX, int maxY) {
        if (viewportDepth < MAX_VIEWPORT_DEPTH) {
            VIEWPORT_MIN_X[viewportDepth] = minX;
            VIEWPORT_MIN_Y[viewportDepth] = minY;
            VIEWPORT_MAX_X[viewportDepth] = maxX;
            VIEWPORT_MAX_Y[viewportDepth] = maxY;
        }
        ++viewportDepth;
    }

    public static void popViewport() {
        if (viewportDepth > 0) {
            --viewportDepth;
        }
    }

    public static boolean hasActiveViewport() {
        return viewportDepth > 0 && viewportDepth <= MAX_VIEWPORT_DEPTH;
    }

    public static int getCurrentViewportMinY() {
        return VIEWPORT_MIN_Y[viewportDepth - 1];
    }

    public static int getCurrentViewportMaxY() {
        return VIEWPORT_MAX_Y[viewportDepth - 1];
    }

    public static boolean isOutsideCurrentViewport(int x, int y, int width, int height) {
        if (viewportDepth <= 0 || viewportDepth > MAX_VIEWPORT_DEPTH) {
            return false;
        }
        int idx = viewportDepth - 1;
        return y + height < VIEWPORT_MIN_Y[idx]
                || y > VIEWPORT_MAX_Y[idx]
                || x + width < VIEWPORT_MIN_X[idx]
                || x > VIEWPORT_MAX_X[idx];
    }

    @Nullable
    public static Object getCachedScrollLayout(List<TooltipLine> lines, Font font, int wrapWidth, int capacity) {
        checkLanguageEpoch();
        return SCROLL_LAYOUT_CACHE.get(new ScrollLayoutKey(lines, font, wrapWidth, capacity));
    }

    public static void putCachedScrollLayout(List<TooltipLine> lines, Font font, int wrapWidth, int capacity, Object layout) {
        SCROLL_LAYOUT_CACHE.put(new ScrollLayoutKey(lines, font, wrapWidth, capacity), layout);
    }

    // ==================== C2: 槽位数量缓存 ====================

    @NotNull
    public static NumberInterval getSlotCountCached(IItemNode node) {
        NumberInterval cached = SLOT_COUNT_CACHE.get(node);
        if (cached != null) {
            return cached;
        }
        NumberInterval bounds = NumberFormatter.slotBounds(node.getCount());
        NumberInterval limit = NodeUtils.getCountLimit(node.getItem());
        NumberInterval result = limit != null ? bounds.clamp(limit.lo(), limit.hi()) : bounds;
        if (SLOT_COUNT_CACHE.size() >= MAX_SLOT_COUNT_CACHE) {
            SLOT_COUNT_CACHE.clear();
        }
        SLOT_COUNT_CACHE.put(node, result);
        return result;
    }

    // ==================== C6: GenericUtils 文本与 TraderHeader 缓存 ====================

    @Nullable
    public static TraderHeader getCachedTraderHeader(TradeLootType type, int maxWidth) {
        checkLanguageEpoch();
        return TRADER_HEADER_CACHE.get(new TraderHeaderKey(type, maxWidth, Minecraft.getInstance().font));
    }

    public static void putCachedTraderHeader(TradeLootType type, int maxWidth, TraderHeader header) {
        TRADER_HEADER_CACHE.put(new TraderHeaderKey(type, maxWidth, Minecraft.getInstance().font), header);
    }

    /**
     * 零正则、零 Stream 复现 GenericUtils.getFallbackText 行为：
     * 按 '/' 倒序分段，每段按 '_' 分词，首字母大写并用空格拼接。
     */
    @NotNull
    public static String getFallbackTextFast(String fallback) {
        int len = fallback.length();
        if (len == 0) {
            return "";
        }
        StringBuilder out = new StringBuilder(len);
        int segEnd = len;
        for (int i = len - 1; i >= -1; --i) {
            if (i == -1 || fallback.charAt(i) == '/') {
                int segStart = i + 1;
                if (segStart < segEnd) {
                    appendSegmentWords(fallback, segStart, segEnd, out);
                }
                segEnd = i;
            }
        }
        return out.toString();
    }

    private static void appendSegmentWords(String src, int start, int end, StringBuilder out) {
        int wordStart = start;
        for (int i = start; i <= end; ++i) {
            if (i == end || src.charAt(i) == '_') {
                if (wordStart < i) {
                    if (out.length() > 0) {
                        out.append(' ');
                    }
                    out.append(Character.toUpperCase(src.charAt(wordStart)));
                    if (wordStart + 1 < i) {
                        out.append(src, wordStart + 1, i);
                    }
                }
                wordStart = i + 1;
            }
        }
    }

    /**
     * 优化 GenericUtils.ellipsis：仅当语言文件缺少翻译键时才惰性计算 fallback 文本，
     * 并使用 Font.plainSubstrByWidth 线性截断，避免逐字符 substring 测量与短宽字符越界异常。
     */
    @NotNull
    public static Component ellipsisFast(String textKey, String fallback, int maxWidth, int dotsWidth) {
        Font font = Minecraft.getInstance().font;
        Language lang = Language.getInstance();
        String resolved = lang.has(textKey) ? lang.getOrDefault(textKey) : getFallbackTextFast(fallback);
        if (font.width(resolved) > maxWidth) {
            int avail = Math.max(0, maxWidth - dotsWidth);
            return Component.literal(font.plainSubstrByWidth(resolved, avail) + "...");
        }
        return Component.literal(resolved);
    }

    private static final class CachedDecimalFormat {
        final Locale locale;
        final DecimalFormat format;

        CachedDecimalFormat(Locale locale, DecimalFormat format) {
            this.locale = locale;
            this.format = format;
        }
    }

    private static final class TooltipLinesKey {
        final TooltipNode node;
        final int pad;
        final boolean showAdvanced;
        final TooltipStyle style;
        final NumberOptions options;
        final int hash;

        TooltipLinesKey(TooltipNode node, int pad, boolean showAdvanced, TooltipStyle style, NumberOptions options) {
            this.node = node;
            this.pad = pad;
            this.showAdvanced = showAdvanced;
            this.style = style;
            this.options = options;
            int h = System.identityHashCode(node);
            h = 31 * h + pad;
            h = 31 * h + (showAdvanced ? 1 : 0);
            h = 31 * h + Objects.hashCode(style);
            h = 31 * h + Objects.hashCode(options);
            this.hash = h;
        }

        @Override
        public int hashCode() {
            return this.hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof TooltipLinesKey other)) {
                return false;
            }
            return this.node == other.node
                    && this.pad == other.pad
                    && this.showAdvanced == other.showAdvanced
                    && Objects.equals(this.style, other.style)
                    && Objects.equals(this.options, other.options);
        }
    }

    private static final class MultiTooltipLinesKey {
        final TooltipNode[] nodes;
        final int pad;
        final boolean showAdvanced;
        final TooltipStyle style;
        final NumberOptions options;
        final int hash;

        MultiTooltipLinesKey(TooltipNode[] nodes, int pad, boolean showAdvanced, TooltipStyle style, NumberOptions options) {
            this.nodes = nodes;
            this.pad = pad;
            this.showAdvanced = showAdvanced;
            this.style = style;
            this.options = options;
            int h = 1;
            for (int i = 0; i < nodes.length; ++i) {
                h = 31 * h + System.identityHashCode(nodes[i]);
            }
            h = 31 * h + pad;
            h = 31 * h + (showAdvanced ? 1 : 0);
            h = 31 * h + Objects.hashCode(style);
            h = 31 * h + Objects.hashCode(options);
            this.hash = h;
        }

        @Override
        public int hashCode() {
            return this.hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof MultiTooltipLinesKey other)) {
                return false;
            }
            if (this.nodes.length != other.nodes.length
                    || this.pad != other.pad
                    || this.showAdvanced != other.showAdvanced
                    || !Objects.equals(this.style, other.style)
                    || !Objects.equals(this.options, other.options)) {
                return false;
            }
            for (int i = 0; i < this.nodes.length; ++i) {
                if (this.nodes[i] != other.nodes[i]) {
                    return false;
                }
            }
            return true;
        }
    }

    private static final class ScrollLayoutKey {
        final List<TooltipLine> lines;
        final Font font;
        final int wrapWidth;
        final int capacity;
        final int hash;

        ScrollLayoutKey(List<TooltipLine> lines, Font font, int wrapWidth, int capacity) {
            this.lines = lines;
            this.font = font;
            this.wrapWidth = wrapWidth;
            this.capacity = capacity;
            int h = System.identityHashCode(lines);
            h = 31 * h + System.identityHashCode(font);
            h = 31 * h + wrapWidth;
            h = 31 * h + capacity;
            this.hash = h;
        }

        @Override
        public int hashCode() {
            return this.hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ScrollLayoutKey other)) {
                return false;
            }
            return this.lines == other.lines
                    && this.font == other.font
                    && this.wrapWidth == other.wrapWidth
                    && this.capacity == other.capacity;
        }
    }

    private static final class TraderHeaderKey {
        final TradeLootType type;
        final int maxWidth;
        final Font font;
        final int hash;

        TraderHeaderKey(TradeLootType type, int maxWidth, Font font) {
            this.type = type;
            this.maxWidth = maxWidth;
            this.font = font;
            int h = System.identityHashCode(type);
            h = 31 * h + maxWidth;
            h = 31 * h + System.identityHashCode(font);
            this.hash = h;
        }

        @Override
        public int hashCode() {
            return this.hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof TraderHeaderKey other)) {
                return false;
            }
            return this.type == other.type && this.maxWidth == other.maxWidth && this.font == other.font;
        }
    }
}
