# ALI Optimization (`aliopt`)

面向 **Advanced Loot Info (ALI)** 的进存档性能优化附属模组（Minecraft `1.21.1` / NeoForge，兼容 ALI `2.6.0` 与 ACI `1.6.0`），在不改变任何战利品页、修改器匹配与 JEI/EMI/REI 展示结果的前提下，大幅降低进入存档时的服务端主线程卡顿与客户端注册耗时。

## 核心优化

- **GLM 倒排索引与条件探测优化（`enableGlmIndexing`）**：为 NeoForge `LootTableIdCondition` 补充 O(1) 页面解析器，按表 ID / 方块 / 实体类型 / ParamSet 构建倒排索引，将大型整合包中数千万次线性探测压低到十万级；复用探测用 `LootContext`（并覆写单次写入保护的 `queriedLootTableId`），对自动探测 GLM 的序列化与反射回退路径双向缓存。
- **旧版 `ILootModifier` 后台化与 LootJS 零依赖软索引（`enableLegacyModifierOpt`）**：将 `BLOCK` / `LOOT_TABLE` / `UNBOUNDED` 旧版修改器移出主线程至后台线程，并为 ALI 内置 `LootJsPlugin` 提供零硬依赖倒排索引与按需实体采样（无 LootJS 时自动跳过，反射异常时安全回退）。
- **服务端两阶段异步管线（`enableAsyncServerRead`）**：在 `ServerStartedEvent` 主线程仅保留依赖 `ServerLevel` 与实体的页面收集和交易解析，将 `SpawnInfo`、GLM 评估、页面构建与网络编码转移至后台单线程 `aliopt-loot-worker`；停服或 `/reload` 时安全取消并等待。
- **单人零压缩内存直传 + 远程高速 GZIP（`enableFastLocalSync` / `enableFastCompression`）**：单人本地内存连接跳过冗余的 GZIP 压缩、分片发包与解压；远程/局域网玩家按需惰性压缩为标准 RFC 1952 GZIP 分片，完全兼容原版 ALI 客户端。
- **解析与编码热路径优化（`enableParseAndEncodeOpt` / `enableFastTooltipPalette` / `enablePageCollectionOpt`）**：
  - 局部字符串池替代全局 `String.intern()` 锁竞争，缓存空 `TooltipNode`；
  - 简单标准战利品表（含默认方块掉落）在修改器物品过滤阶段零解析直接提取物品列表，并短路空操作列表；
  - `AliServerRegistry` 函数/条件展开无展开器快路径、`NodeUtils` 常量概率/数量零分配快路径与 O(1) 谓词过滤；
  - `EnchantRandomlyFunction` 附魔扫表命中第 2 项即刻短路并按无组件物品缓存；
  - `RegistryOps`、反射字段、反向注册表与 `EntityClasses` 跨存档缓存。
- **跳过未注册商人诊断扫描（`skipUnregisteredTraderScan`）**：可选跳过进存档主线程上仅用于输出控制台警告日志的占位实体扫描。
- **客户端解码与 JEI 索引优化（`enableClientProcessOpt` / `enableJeiIndexingOpt`）**：物品可见性缓存、消除 `keepItemNode` 二次判定与 `collectItems` 递归列表分配、POI 缓存，并在 JEI 仅采集原料的 `IngredientSupplierBuilder` 阶段跳过无用的 `RENDER_ONLY` 控件树布局（打开真实配方界面时完整保留原版布局）。

## 依赖

- Minecraft `1.21.1` + NeoForge
- [Advanced Loot Info (ALI)](https://www.curseforge.com/minecraft/mc-mods/advanced-loot-info)
- Advanced Core Info (ACI)
- JEI（可选，无硬依赖，未安装时自动跳过 JEI Mixin）

## 构建

```powershell
$env:JAVA_HOME = 'C:\Users\30819\.jdks\ms-21.0.11'
.\gradlew.bat compileJava
.\gradlew.bat jar
```
