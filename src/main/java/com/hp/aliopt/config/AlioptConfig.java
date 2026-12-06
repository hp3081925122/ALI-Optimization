package com.hp.aliopt.config;

import net.minecraftforge.common.ForgeConfigSpec;

/**
 * 模组配置定义（通用端 + 客户端），每项优化均支持独立开关，便于逐项验证与排错。
 */
public final class AlioptConfig {
    public static final ForgeConfigSpec COMMON_SPEC;
    public static final ForgeConfigSpec CLIENT_SPEC;

    private static final ForgeConfigSpec.BooleanValue ENABLE_GLM_INDEXING;
    private static final ForgeConfigSpec.BooleanValue ENABLE_LEGACY_MODIFIER_OPT;
    private static final ForgeConfigSpec.BooleanValue ENABLE_ASYNC_SERVER_READ;
    private static final ForgeConfigSpec.BooleanValue ENABLE_FAST_LOCAL_SYNC;
    private static final ForgeConfigSpec.BooleanValue ENABLE_FAST_COMPRESSION;
    private static final ForgeConfigSpec.IntValue COMPRESSION_LEVEL;
    private static final ForgeConfigSpec.BooleanValue ENABLE_FAST_TOOLTIP_PALETTE;
    private static final ForgeConfigSpec.BooleanValue ENABLE_PAGE_COLLECTION_OPT;
    private static final ForgeConfigSpec.BooleanValue ENABLE_PARSE_AND_ENCODE_OPT;
    private static final ForgeConfigSpec.BooleanValue ENABLE_NUMBER_EXPR_OPT;
    private static final ForgeConfigSpec.BooleanValue ENABLE_TOOLTIP_BUILDER_OPT;
    private static final ForgeConfigSpec.BooleanValue ENABLE_REGISTRY_HOT_PATH_OPT;
    private static final ForgeConfigSpec.BooleanValue ENABLE_ENCODE_DECODE_OPT;
    private static final ForgeConfigSpec.BooleanValue ENABLE_ENTITY_SCAN_OPT;
    private static final ForgeConfigSpec.BooleanValue SKIP_UNREGISTERED_TRADER_SCAN;
    private static final ForgeConfigSpec.BooleanValue ENABLE_DIAGNOSTIC_TIMING_LOG;

    private static final ForgeConfigSpec.BooleanValue ENABLE_JEI_INDEXING_OPT;
    private static final ForgeConfigSpec.BooleanValue ENABLE_CLIENT_PROCESS_OPT;
    private static final ForgeConfigSpec.BooleanValue ENABLE_CLIENT_RENDER_OPT;
    private static final ForgeConfigSpec.BooleanValue ENABLE_VIEWER_COMPAT_OPT;

    static {
        ForgeConfigSpec.Builder common = new ForgeConfigSpec.Builder();
        common.comment("ALI Optimization 通用端配置 / ALI Optimization Common Configuration");

        common.push("server");
        ENABLE_GLM_INDEXING = common
                .comment(
                        "启用全局战利品修改器（GLM）倒排索引、LootTableId 快速解析与 ParamSet 纯条件缓存，避免 O(页面×GLM) 线性探测。",
                        "Enable inverted indexing for Global Loot Modifiers (GLM), fast LootTableId resolution, and ParamSet-pure condition caching to avoid O(pages * GLMs) probing."
                )
                .define("enableGlmIndexing", true);

        ENABLE_LEGACY_MODIFIER_OPT = common
                .comment(
                        "将旧版 ILootModifier（BLOCK/LOOT_TABLE/UNBOUNDED）匹配移至后台线程，并为 ALI 内置 LootJS 插件提供零依赖倒排索引与按需实体采样（无 LootJS 时自动跳过，反射异常时安全回退）。",
                        "Move legacy ILootModifier (BLOCK/LOOT_TABLE/UNBOUNDED) matching off the server thread and enable zero-dependency inverted indexing plus on-demand entity sampling for ALI's built-in LootJS plugin (automatically skipped when LootJS is absent and safely falls back on reflection failure)."
                )
                .define("enableLegacyModifierOpt", true);

        ENABLE_ASYNC_SERVER_READ = common
                .comment(
                        "启用 ServerStartedEvent 后台单线程异步构建战利品数据（实体与交易仍在主线程安全采集），消除进存档主线程卡顿。",
                        "Run pure-data loot table evaluation, building, and encoding on a background worker thread after ServerStartedEvent to prevent server-thread world-entry stalls."
                )
                .define("enableAsyncServerRead", true);

        ENABLE_FAST_LOCAL_SYNC = common
                .comment(
                        "单人内置服务端（本地内存连接）直传原始数据，跳过冗余的 GZIP 压缩、分片发包与客户端解压；联机/局域网远程玩家仍走标准兼容分片协议。",
                        "Bypass redundant GZIP compression, packet chunking, and decompression on singleplayer local memory connections; remote/LAN players still receive standard GZIP chunks."
                )
                .define("enableFastLocalSync", true);

        ENABLE_FAST_COMPRESSION = common
                .comment(
                        "远程同步时使用 64KB 缓冲区与快速 GZIP 压缩等级（标准 RFC 1952 格式，兼容原版 ALI 客户端）。",
                        "Use a 64KB buffer and configurable fast GZIP compression level for remote sync (100% compatible with vanilla ALI clients)."
                )
                .define("enableFastCompression", true);

        COMPRESSION_LEVEL = common
                .comment(
                        "远程同步 GZIP 压缩等级（1 最快，6 为 Java 默认值，9 压缩率最高）。",
                        "GZIP compression level for remote sync (1 = fastest, 6 = Java default, 9 = best compression)."
                )
                .defineInRange("compressionLevel", 1, 1, 9);

        ENABLE_FAST_TOOLTIP_PALETTE = common
                .comment(
                        "使用局部字符串池替代全局 String.intern() 锁竞争，并加速客户端 TooltipNodePalette 解码。",
                        "Replace global String.intern() contention in TooltipNodePalette with a per-palette string pool and streamline client palette decoding."
                )
                .define("enableFastTooltipPalette", true);

        ENABLE_PAGE_COLLECTION_OPT = common
                .comment(
                        "优化方块/生物/玩法页面收集、默认方块掉落快速判定及跨存档 EntityClasses 反射缓存。",
                        "Optimize block/entity/gameplay page collection, fast default block drop detection, and process-lifetime EntityClasses reflection caching."
                )
                .define("enablePageCollectionOpt", true);

        ENABLE_PARSE_AND_ENCODE_OPT = common
                .comment(
                        "优化战利品节点解析、概率/数量常量快速计算、函数/条件展开、编码谓词检查与缺失提示词缓存。",
                        "Optimize loot node parsing, constant chance/count fast paths, function/condition unwrapping, encode predicate checks, and missing-tooltip caches."
                )
                .define("enableParseAndEncodeOpt", true);

        ENABLE_NUMBER_EXPR_OPT = common
                .comment(
                        "优化 NumberExpr 表达式常量池、零流算术折叠、写时复制 transform 以及 NodeUtils 权重与条件只读扫描。",
                        "Optimize NumberExpr constant interning, stream-free arithmetic folding, copy-on-write transform, and read-only weight/condition scans in NodeUtils."
                )
                .define("enableNumberExprOpt", true);

        ENABLE_TOOLTIP_BUILDER_OPT = common
                .comment(
                        "优化 TooltipBuilder 空节点短路与免数组拷贝，复用 TooltipNode 空键并为其提供调色板直查 ID。",
                        "Optimize TooltipBuilder empty short-circuiting and copy avoidance, reuse TooltipNode empty CacheKey, and attach direct palette IDs."
                )
                .define("enableTooltipBuilderOpt", true);

        ENABLE_REGISTRY_HOT_PATH_OPT = common
                .comment(
                        "优化 ClassKeyedMap 单表直查、ManagedRegistry 缺失键缓存与免 Optional 装箱，以及 AliServerRegistry 热路径直查。",
                        "Optimize ClassKeyedMap single-table lookup, ManagedRegistry missing-key cache and raw lookups, and AliServerRegistry hot paths."
                )
                .define("enableRegistryHotPathOpt", true);

        ENABLE_ENCODE_DECODE_OPT = common
                .comment(
                        "优化服务端/客户端编解码热路径（原始 int 翻译键字典、ResourceLocation 预编码缓存、CoreListNode 写时复制裁剪、ItemNode 懒加载与写时复制），100% 保持原版线协议兼容。",
                        "Optimize server/client encode/decode hot paths (primitive int dictionary, ResourceLocation wire cache, CoreListNode copy-on-write prune, ItemNode lazy/COW items) with 100% vanilla wire compatibility."
                )
                .define("enableEncodeDecodeOpt", true);

        ENABLE_ENTITY_SCAN_OPT = common
                .comment(
                        "优化 EntityLootTableResolver 命名空间实体扫描（按 EntityClasses 跳过非 Mob 实体创建）及 resolveAll 排序与单次解析。",
                        "Optimize EntityLootTableResolver namespace scanning (skip non-Mob instantiation via EntityClasses) and single-pass resolveAll."
                )
                .define("enableEntityScanOpt", true);

        SKIP_UNREGISTERED_TRADER_SCAN = common
                .comment(
                        "跳过进存档主线程上的“未注册商人实体”诊断日志扫描（仅影响控制台警告日志，不影响任何交易或战利品显示）。",
                        "Skip the server-thread unregistered-trader diagnostic log scan on world start (only suppresses dev warning logs; does not affect any trades or loot info)."
                )
                .define("skipUnregisteredTraderScan", true);

        ENABLE_DIAGNOSTIC_TIMING_LOG = common
                .comment(
                        "是否输出细粒度进存档各阶段耗时诊断日志（英文输出，仅用于基准对比与排错）。",
                        "Log fine-grained per-phase timing diagnostics during world entry and JEI registration."
                )
                .define("enableDiagnosticTimingLog", false);
        common.pop();
        COMMON_SPEC = common.build();

        ForgeConfigSpec.Builder client = new ForgeConfigSpec.Builder();
        client.comment("ALI Optimization 客户端配置 / ALI Optimization Client Configuration");

        client.push("client");
        ENABLE_JEI_INDEXING_OPT = client
                .comment(
                        "在 JEI 进存档配方索引期跳过无用的 RENDER_ONLY 控件树布局与交易标题字体测量，并合并不可见原料槽位注册。",
                        "Skip unused RENDER_ONLY widget layout and trader header font measurement during JEI recipe indexing on world entry, and batch invisible ingredient registration."
                )
                .define("enableJeiIndexingOpt", true);

        ENABLE_CLIENT_PROCESS_OPT = client
                .comment(
                        "优化客户端战利品数据解压（64KB 缓冲）、物品可见性判定缓存与村民工作站点查询。",
                        "Optimize client loot data decompression (64KB buffer), memoize item visibility checks, and cache POI lookups for villager job sites."
                )
                .define("enableClientProcessOpt", true);

        ENABLE_CLIENT_RENDER_OPT = client
                .comment(
                        "优化客户端悬浮提示渲染与槽位绘制（Tooltip 行缓存、ScrollableTooltip 跨实例布局缓存、DecimalFormat 线程复用、NumberOptions 与槽位数量缓存）。",
                        "Optimize client hover tooltip and slot rendering (tooltip line cache, cross-instance ScrollableTooltip layout cache, ThreadLocal DecimalFormat, cached NumberOptions and slot counts)."
                )
                .define("enableClientRenderOpt", true);

        ENABLE_VIEWER_COMPAT_OPT = client
                .comment(
                        "优化 JEI / EMI / REI 兼容层（REI O(1) 谓词、EMI 工作站去重与双布局消除、JEI 真实页面双布局与 O(N^2) 槽位查找消除、GenericUtils 文本与商人标题缓存）。",
                        "Optimize JEI / EMI / REI compatibility layers (O(1) REI predicates, EMI workstation deduplication and double-layout removal, JEI GUI double-layout and O(N^2) slot lookup fixes, GenericUtils text/header caches)."
                )
                .define("enableViewerCompatOpt", true);
        client.pop();
        CLIENT_SPEC = client.build();
    }

    private AlioptConfig() {
    }

    public static boolean enableGlmIndexing() {
        return readBool(ENABLE_GLM_INDEXING, true);
    }

    public static boolean enableLegacyModifierOpt() {
        return readBool(ENABLE_LEGACY_MODIFIER_OPT, true);
    }

    public static boolean enableAsyncServerRead() {
        return readBool(ENABLE_ASYNC_SERVER_READ, true);
    }

    public static boolean enableFastLocalSync() {
        return readBool(ENABLE_FAST_LOCAL_SYNC, true);
    }

    public static boolean enableFastCompression() {
        return readBool(ENABLE_FAST_COMPRESSION, true);
    }

    public static int compressionLevel() {
        try {
            return COMMON_SPEC.isLoaded() ? COMPRESSION_LEVEL.get() : 1;
        } catch (Throwable ignored) {
            return 1;
        }
    }

    public static boolean enableFastTooltipPalette() {
        return readBool(ENABLE_FAST_TOOLTIP_PALETTE, true);
    }

    public static boolean enablePageCollectionOpt() {
        return readBool(ENABLE_PAGE_COLLECTION_OPT, true);
    }

    public static boolean enableParseAndEncodeOpt() {
        return readBool(ENABLE_PARSE_AND_ENCODE_OPT, true);
    }

    public static boolean enableNumberExprOpt() {
        return readBool(ENABLE_NUMBER_EXPR_OPT, true);
    }

    public static boolean enableTooltipBuilderOpt() {
        return readBool(ENABLE_TOOLTIP_BUILDER_OPT, true);
    }

    public static boolean enableRegistryHotPathOpt() {
        return readBool(ENABLE_REGISTRY_HOT_PATH_OPT, true);
    }

    public static boolean enableEncodeDecodeOpt() {
        return readBool(ENABLE_ENCODE_DECODE_OPT, true);
    }

    public static boolean enableEntityScanOpt() {
        return readBool(ENABLE_ENTITY_SCAN_OPT, true);
    }

    public static boolean skipUnregisteredTraderScan() {
        return readBool(SKIP_UNREGISTERED_TRADER_SCAN, true);
    }

    public static boolean enableDiagnosticTimingLog() {
        return readBool(ENABLE_DIAGNOSTIC_TIMING_LOG, false);
    }

    public static boolean enableJeiIndexingOpt() {
        return readClientBool(ENABLE_JEI_INDEXING_OPT, true);
    }

    public static boolean enableClientProcessOpt() {
        return readClientBool(ENABLE_CLIENT_PROCESS_OPT, true);
    }

    public static boolean enableClientRenderOpt() {
        return readClientBool(ENABLE_CLIENT_RENDER_OPT, true);
    }

    public static boolean enableViewerCompatOpt() {
        return readClientBool(ENABLE_VIEWER_COMPAT_OPT, true);
    }

    private static boolean readBool(ForgeConfigSpec.BooleanValue value, boolean fallback) {
        try {
            return COMMON_SPEC.isLoaded() ? value.get() : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static boolean readClientBool(ForgeConfigSpec.BooleanValue value, boolean fallback) {
        try {
            return CLIENT_SPEC.isLoaded() ? value.get() : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
