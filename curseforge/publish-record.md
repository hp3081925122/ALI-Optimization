# 发布记录：ALI Optimization

- CF 项目 ID：1855958
- slug：ali-optimization
- 作者后台文件页：https://authors.curseforge.com/#/projects/1855958/files
- 常规设置页：https://authors.curseforge.com/#/projects/1855958/general
- 公开页：https://www.curseforge.com/minecraft/mc-mods/ali-optimization
- 源码仓库：https://github.com/hp3081925122/ALI-Optimization
- 项目图标：`curseforge/cf-project-icon.png`（400×400，原版 ALI 32×32 像素徽章 13× 最近邻锐利放大 + `ALI OPTIMIZATION` 标题）
- 分类：`Mods` / 主分类 `Performance` / 附加分类 `Addons`、`Server Utility`、`Map and Information`
- 协议与分发：`MIT License`、`Allow distribution to 3rd party`、`Allow Comments = true`

## 后续版本上传步骤

1. 构建正式 JAR：
   `.\gradlew.bat classes jar`
2. 更新 `curseforge/release-manifest.json` 中的版本号、`artifact`、`sha256`、`displayName` 与双语 `changelog`（必要时重新用 `upload_release.py query curseforge` 核对目标版本数字 ID）。
3. 使用技能脚本上传（令牌从环境变量 `CURSEFORGE_API_TOKEN` 读取）：
   `python C:\Users\30819\.codex\skills\curseforge-mod-publisher\scripts\cf-http\upload_release.py upload curseforge\release-manifest.json --project-id 1855958 --slug ali-optimization`

## 版本

| 版本 | 文件 ID | 目标版本与标签 | 状态 |
|---|---|---|---|
| 1.0.0 | 10085363 | Minecraft 1.21.1 (`11779`) / NeoForge (`10150`) / Client (`9638`) + Server (`9639`) / Java 21 (`11135`) / Release（必需依赖：`advanced-loot-info`、`advanced-core-info`；可选依赖：`jei`） | 2026-12-06 已上传，现已公开；文件页：https://www.curseforge.com/minecraft/mc-mods/ali-optimization/files/10085363；SHA256：`3c6d4cbf8a638454102a080c05d2225b4739304f4423d8dd2271d32b7e1ac19a` |
| 1.1.0 | [10092298](https://www.curseforge.com/minecraft/mc-mods/ali-optimization/files/10092298) | 1.21.1 (`11779`) / NeoForge (`10150`) / Client (`9638`) / Server (`9639`) / Java 21 (`11135`) / Release | 已公开。SHA-256 `680b7f30548b3bdb3e649cfe3fd45f2b23556e8da8191904f88c34e534e0e554` |
| 1.2.0 | [10442215](https://www.curseforge.com/minecraft/mc-mods/ali-optimization/files/10442215) | 1.21.1 (`11779`) / NeoForge (`10150`) / Client (`9638`) / Server (`9639`) / Java 21 (`11135`) / Release | 2026-12-19 上传获 HTTP 200 回执。SHA-256 `eb753291341046e94be00dc046ea93fd48b35df4f92f14bd7ad7bfffa8fa88c2` |

### 1.2.0

`aliopt-1.21.1-neoforge-1.2.0.jar` 同时支持以下两组前置。

- Advanced Loot Info 2.6.0 与 Advanced Core Info 1.6.0
- Advanced Loot Info 3.0.0 与 Advanced Core Info 1.7.0

两组均完成单人、独立服连接和重载测试，每轮核对 579 个 JEI 页面。正式包已核验两代适配类和上游依赖。
