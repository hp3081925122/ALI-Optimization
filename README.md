# ALI Optimization (`aliopt`)

**ALI Optimization 1.2.0** 用于 Minecraft `26.1.2` / NeoForge，优化 Advanced Loot Info 的存档加载、掉落信息重载和配方查看器索引。同一个 JAR 已分别使用 ALI `2.6.0` + ACI `1.6.0` 和 ALI `3.0.0` + ACI `1.7.0` 测试。

## 核心优化

- **GLM 倒排索引与条件探测优化（`enableGlmIndexing`）**：为 NeoForge `LootTableIdCondition` 补充 O(1) 页面解析器，按表 ID / 方块 / 实体类型 / ParamSet 构建倒排索引，将大型整合包中数千万次线性探测压低到十万级；复用探测用 `LootContext`（并覆写单次写入保护的 `queriedLootTableId`），对自动探测 GLM 的序列化与反射回退路径双向缓存。
- **ALI 2.6 的 `ILootModifier` 后台化与 LootJS 零依赖软索引（`enableLegacyModifierOpt`）**：将 `BLOCK` / `LOOT_TABLE` / `UNBOUNDED` 旧版修改器移出主线程至后台线程，并为 ALI 内置 `LootJsPlugin` 提供零硬依赖倒排索引与按需实体采样（无 LootJS 时自动跳过，反射异常时安全回退）。
- **服务端后台构建（`enableAsyncServerRead`）** 在主线程收集依赖当前世界的数据，后台完成掉落解析与编码。连续重载时合并等待中的请求，编码失败后自动重试一次，仅发布完整结果。
- **单人零压缩内存直传 + 远程高速 GZIP（`enableFastLocalSync` / `enableFastCompression`）**：单人本地内存连接跳过冗余的 GZIP 压缩、分片发包与解压；远程/局域网玩家按需惰性压缩为标准 RFC 1952 GZIP 分片，完全兼容原版 ALI 客户端。
- **解析与编码热路径优化（`enableParseAndEncodeOpt` / `enableFastTooltipPalette` / `enablePageCollectionOpt`）**：
  - 局部字符串池替代全局 `String.intern()` 锁竞争，缓存空 `TooltipNode`；
  - 简单标准战利品表（含默认方块掉落）在修改器物品过滤阶段零解析直接提取物品列表，并短路空操作列表；
  - `AliServerRegistry` 函数/条件展开无展开器快路径、`NodeUtils` 常量概率/数量零分配快路径与 O(1) 谓词过滤；
  - `EnchantRandomlyFunction` 附魔扫表命中第 2 项即刻短路并按无组件物品缓存；
  - `RegistryOps`、反射字段、反向注册表与 `EntityClasses` 跨存档缓存。
- **跳过未注册商人诊断扫描（`skipUnregisteredTraderScan`）**：可选跳过进存档主线程上仅用于输出控制台警告日志的占位实体扫描。
- **客户端解码与 JEI 索引（`enableClientProcessOpt` / `enableJeiIndexingOpt`）** 缓存物品可见性与工作站信息，直接为常用节点收集 JEI 输入、输出和仅渲染的物品。遇到未知控件时使用完整布局。

## 依赖

- Minecraft `26.1.2` + NeoForge，Java `25`
- [Advanced Loot Info (ALI)](https://www.curseforge.com/minecraft/mc-mods/advanced-loot-info)
- [Advanced Core Info (ACI)](https://www.curseforge.com/minecraft/mc-mods/advanced-core-info)
- JEI 和 REI 为可选查看器。只在客户端安装 JEI 时，专服执行 `/reload` 后需重连刷新 JEI。双端安装 JEI 时可自动刷新。

## 构建

使用 Java 25。开发运行默认选择 ALI 3.0，添加 `-PaliGeneration=2` 可切换至 ALI 2.6。`classes` 编译两套适配代码，`jar` 将两套实现一起打包。

```powershell
.\gradlew.bat classes
.\gradlew.bat jar
```
