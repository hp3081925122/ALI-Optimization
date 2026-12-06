# ALI Optimization

A world-entry and loading performance optimization addon for **Advanced Loot Info (ALI)** and **Advanced Core Info (ACI)**. It moves ALI's heavy loot evaluation, page building, and encoding off the server thread, optimizes Global Loot Modifier & LootJS indexing, bypasses redundant singleplayer GZIP compression, and speeds up client decoding and JEI recipe registration — keeping 100% identical loot pages, modifier results, and JEI recipes.

## Benchmarks

### All the Mods 10 (51,766 pages, 2,819 GLMs, 14,098 loot tables — 3-run average)

| Metric | Baseline (ALI) | **With ALI Optimization** | Improvement |
|---|---:|---:|---:|
| Server main-thread blocking | 9,561 ms | **~450 ms** | **~95% less stall** |
| GLM evaluation | 349 ms (main thread) | **69 ms** (background) | **5.1× faster**, off main thread |
| Page building | 7,765 ms (main thread) | **3,721 ms** (background) | **2.1× faster**, off main thread |
| Total loot processing | 8,699 ms (main thread) | **4,540 ms** (background) | **-47.8%**, off main thread |
| JEI recipe registration (`ali:jei_plugin`) | 1,077 ms | **871 ms** | **-19.1%** |

### FTB StoneBlock 4 (411 mods, 26,225 pages, 1,216 modifiers incl. LootJS)

| Metric | Baseline (cold / warm) | **With ALI Optimization (cold)** | Improvement |
|---|---:|---:|---:|
| Server main-thread blocking | 5,827 ms / 5,164 ms | **1,069 ms** | **-81.7% / -79.3%** |
| GLM evaluation | 145 ms / 287 ms (main thread) | **20 ms** (background) | **7.3×–14.4× faster**, off main thread |
| `Started reading -> Player login` | 11,946 ms / 9,460 ms | **8,518 ms** | **-3.43 s / -0.94 s** |
| JEI recipe registration (`ali:jei_plugin`) | 1,090 ms / 1,162 ms | **466.6 ms** | **2.3×–2.5× faster** |

*(1.0.0 additionally offloads legacy `ILootModifier` / LootJS matching off the server thread and adds zero-parse item extraction for default block drops to further reduce LootJS modpack overhead.)*

## Notes

- Requires **Advanced Loot Info (ALI)** and **Advanced Core Info (ACI)**; **JEI** and **LootJS** are optional.
- **Client-only / server-only compatible** (no custom packets; 100% wire-compatible with vanilla ALI).
- Every optimization is toggleable in `config/aliopt-common.toml` and `config/aliopt-client.toml`.

Source Code: <https://github.com/hp3081925122/ALI-Optimization>

---

# ALI 优化（ALI Optimization）

面向 **Advanced Loot Info (ALI)** 与 **Advanced Core Info (ACI)** 的进存档与加载性能优化附属模组。将耗时的战利品表评估、页面构建与编码移至后台线程，优化全局战利品修改器与 LootJS 索引，跳过单人模式冗余的 GZIP 压缩往返，并加速客户端解码与 JEI 配方注册，同时保持所有战利品页、修改器结果与 JEI 配方 100% 一致。

## 实测优化效果

### All the Mods 10（51,766 页、2,819 个 GLM、14,098 张战利品表 —— 3 轮均值）

| 测试项 | 优化前（原版 ALI） | **安装本模组后** | 提升 |
|---|---:|---:|---:|
| 服务端主线程阻塞 | 9,561 ms | **约 450 ms** | **主线程阻塞降低约 95%** |
| GLM 评估耗时 | 349 ms（主线程） | **69 ms**（后台） | **提速 5.1×**，移出主线程 |
| 页面构建耗时 | 7,765 ms（主线程） | **3,721 ms**（后台） | **提速 2.1×**，移出主线程 |
| 服务端战利品总处理耗时 | 8,699 ms（主线程） | **4,540 ms**（后台） | **-47.8%**，移出主线程 |
| JEI 配方注册（`ali:jei_plugin`） | 1,077 ms | **871 ms** | **-19.1%** |

### FTB StoneBlock 4（411 个模组、26,225 页、1,216 个修改器含 LootJS）

| 测试项 | 优化前（冷启 / 热启） | **安装本模组后（冷启）** | 提升 |
|---|---:|---:|---:|
| 服务端主线程阻塞 | 5,827 ms / 5,164 ms | **1,069 ms** | **-81.7% / -79.3%** |
| GLM 评估耗时 | 145 ms / 287 ms（主线程） | **20 ms**（后台） | **提速 7.3×–14.4×**，移出主线程 |
| `Started reading -> 玩家登录完成` | 11,946 ms / 9,460 ms | **8,518 ms** | **快 3.43 s / 0.94 s** |
| JEI 配方注册（`ali:jei_plugin`） | 1,090 ms / 1,162 ms | **466.6 ms** | **提速 2.3×–2.5×** |

*（正式版 1.0.0 还额外加入了旧版 `ILootModifier` / LootJS 后台软索引与默认方块表零解析物品提取，进一步降低带 LootJS 整合包的进存档耗时。）*

## 说明

- 需要前置 **Advanced Loot Info (ALI)** 与 **Advanced Core Info (ACI)**；**JEI** 与 **LootJS** 均为可选。
- **支持仅客户端或仅服务端单装**（无自定义网络包，与原版 ALI 协议 100% 兼容）。
- 所有优化项均可在 `config/aliopt-common.toml` 与 `config/aliopt-client.toml` 中独立开关。

源码仓库：<https://github.com/hp3081925122/ALI-Optimization>
