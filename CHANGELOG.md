# Changelog / 变更日志

All notable ZoyLuo Map changes are documented here. English and Simplified Chinese release notes follow the same structure. / ZoyLuo Map 的所有重要变更均记录于此；英文与简体中文 Release Notes 保持相同结构。

The project follows [Semantic Versioning](https://semver.org/). / 本项目遵循[语义化版本](https://semver.org/lang/zh-CN/)。

## [Unreleased] / [未发布]

No changes yet. / 暂无变更。

## [0.1.1] - 2026-07-18 / [0.1.1] - 2026-07-18

### English

#### Added

- No new gameplay features were added in this patch.

#### Changed

- Streamlined the bilingual public README and documented how to use and rebind every default map shortcut.

#### Fixed

- Other players now use the same compact directional triangle as the local player across the minimap, full-screen map, and settings preview. Other players remain blue; animals and monsters retain their compact category-colored markers.
- Removed the cursor-following terrain and control-hint card from the full-screen map so it no longer covers explored terrain. The zoom rail tooltip, wheel zoom, drag pan, and right-click actions remain available.

#### Performance

- Moving the pointer across the full-screen map no longer triggers terrain-detail lookups for the removed hover card. No large-world benchmark claims changed.

#### Compatibility

- Compatibility remains Minecraft Java Edition `1.21.3`, Fabric Loader `>=0.18.4`, Fabric API `>=0.114.1+1.21.3`, Java `>=21`, and optional Mod Menu `>=12.0.1 <13.0.0`.

#### Migration

- This is a drop-in client update with no registry, network protocol, configuration Schema, waypoint, profile, or map-cache format changes. Backups remain recommended for every pre-`1.0.0` Alpha update.

#### Known issues

- `0.1.1` remains an Alpha preview, not a verified stable release.
- Windows/macOS physical hardware, multiplayer, Sodium/Iris, Mod Menu installed/absent, dedicated-server smoke, real permission-server teleport, the complete bilingual visual matrix, and large explored-world performance remain incompletely verified.
- Linux remains unsupported and unverified.

### 简体中文

#### 新增

- 此补丁未增加新玩法功能。

#### 变更

- 精简双语公开 README，并补充全部默认地图快捷键的使用与重绑方法。

#### 修复

- 小地图、全屏地图和设置预览中的其他玩家现在与自己统一使用紧凑的方向三角形。其他玩家保持蓝色；动物和怪物继续使用紧凑的分类色标记。
- 移除全屏地图中跟随鼠标的地形与操作提示卡，不再遮挡已探索地形；右侧缩放轨 tooltip、滚轮缩放、拖动平移及右键操作仍然保留。

#### 性能

- 鼠标划过全屏地图时，不再为已移除的提示卡查询地形详情；大规模世界性能基准结论不变。

#### 兼容性

- 兼容范围保持为 Minecraft Java Edition `1.21.3`、Fabric Loader `>=0.18.4`、Fabric API `>=0.114.1+1.21.3`、Java `>=21`，以及可选 Mod Menu `>=12.0.1 <13.0.0`。

#### 迁移

- 本次为可直接替换的客户端更新，不修改 registry、网络协议、配置 Schema、路径点、档案或地图缓存格式。每次升级 `1.0.0` 前 Alpha 版本仍建议先备份。

#### 已知问题

- `0.1.1` 仍是 Alpha 预览，不是已经验证的稳定版本。
- Windows/macOS 真实硬件、多人服务器、Sodium/Iris、安装/未安装 Mod Menu、独立服务端 smoke、真实权限服务器传送、完整双语视觉矩阵及大规模已探索世界性能仍未完成充分验证。
- Linux 仍不支持且未验证。

## [0.1.0] - 2026-07-16 / [0.1.0] - 2026-07-16

### English

#### Added

- Added a configurable circular or square HUD minimap with six positions, cardinal directions, independent content zoom, and bounded frame sizing.
- Added a full-screen multi-dimension world map with pan, cursor-centered wheel zoom, a right-side zoom rail, surface views, automatic nearby cave views, and height-based Nether slices.
- Added a list-first Coordinates & Waypoints manager with current/custom coordinates, named color swatches, icons, searchable groups, favorites, filters, sorting, batch actions, delete confirmation, and one-step undo.
- Added optional same-dimension coordinate teleport that requires a live executable vanilla `/tp` route, submits at most one command, and never bypasses permission or force-loads the destination.
- Added client-tracked living-entity radar with searchable category and EntityType filters. Item drops, arrows, minecarts, boats, offline positions, health, ownership data, and movement history are excluded.
- Added per-server Fair Play controls that hide other players, living radar, cave/Nether slices, and coordinate teleport while retaining surface maps, local waypoints, and the player's own position.
- Added local profiles, multi-dimension map caches, the latest death point, privacy-preserving server identity, bounded data-recovery paths, and local backup recovery for versioned JSON data.
- Added seven globally rebindable keyboard actions with duplicate rejection, conflict warnings, per-action reset, and single-key or modifier-chord capture.
- Added English and Simplified Chinese player-facing text through Minecraft's native language setting, with automated key parity checks.
- Added reproducible Gradle archives, source JAR output, SHA-256 manifests, dependency/license checks, and release-artifact inspection.

#### Changed

- Unified the public display name as `ZoyLuo Map` while retaining the stable `minecraft_map` Mod ID, Java packages, data path, and Schema IDs.
- Simplified settings into four primary categories plus Advanced, using direct color/state switches, bounded sliders, visible scrollbars, and responsive layouts.
- Kept all map, waypoint, profile, and configuration data local to the current installation; no telemetry, analytics, cloud synchronization, map upload, or server-address upload is implemented.

#### Performance

- Added explicit bounds for client-thread snapshots, compute/load/save queues, active memory, disk use, tile scans, LOD work, and missing-tile requests.
- Large-scale FPS, GPU, memory, and disk targets remain requirements, not benchmark-verified claims.

#### Compatibility

- Targets Minecraft Java Edition `1.21.3`, Fabric Loader `>=0.18.4`, Fabric API `>=0.114.1+1.21.3`, and Java `>=21`.
- Mod Menu `>=12.0.1 <13.0.0` is optional; the normal shortcuts and map settings remain available without it.
- Server installation is not required by design because the Mod is client-only.

#### Migration

- This is the first public Alpha. Pre-`1.0.0` data compatibility is not yet a stable public contract; back up `.minecraft/config/minecraft_map` before upgrading or downgrading.
- Existing development Schema 1 files accept the optional controls, radar exclusions, layer mode, favorites, and custom-group fields with safe defaults when absent.

#### Known issues

- `0.1.0` is an Alpha preview, not a verified stable release.
- Windows/macOS physical hardware, multiplayer, Sodium/Iris, Mod Menu installed/absent, dedicated-server smoke, real permission-server teleport, the complete bilingual visual matrix, and large explored-world performance remain incompletely verified.
- Linux is unsupported and unverified for this release.
- Cave views use only chunk data already received by the client, but may reveal underground spaces inside those received chunks.

### 简体中文

#### 新增

- 增加可配置的圆形或方形 HUD 小地图，支持六个位置、方位显示、独立内容缩放及有界显示框尺寸。
- 增加多维度全屏世界地图，支持平移、以光标为中心的滚轮缩放、右侧缩放轨、地表视图、自动附近洞穴视图及按高度下界切片。
- 增加以列表为核心的“坐标与路径点”管理器，支持当前位置/自定义坐标、命名可视色块、图标、可搜索分组、收藏、筛选、排序、批量操作、删除确认及一次撤销。
- 增加可选同维度坐标传送；仅在实时存在可执行的原版 `/tp` 路径时提交至多一次命令，绝不绕过权限或强制加载目的地。
- 增加仅显示客户端正在追踪活体的实体雷达，并支持可搜索的大类与 EntityType 筛选。掉落物、箭矢、矿车、船、离线位置、生命值、归属数据及移动历史被排除。
- 增加按服务器保存的公平模式；启用后隐藏其他玩家、活体雷达、洞穴/下界切片及坐标传送，同时保留地表地图、本地路径点和玩家自己的位置。
- 增加本地档案、多维度地图缓存、最近死亡点、保护隐私的服务器身份、有界数据恢复流程，以及版本化 JSON 数据的本地备份恢复。
- 增加七个全局可重绑键盘动作，支持重复拒绝、冲突警告、逐动作重置及单键/修饰键组合录入。
- 增加通过 Minecraft 原生语言设置切换的 English 与简体中文玩家文本，并自动检查语言 key 一致性。
- 增加可复现 Gradle 归档、源码 JAR、SHA-256 清单、依赖/许可证检查及发布制品检查。

#### 变更

- 将公开显示名称统一为 `ZoyLuo Map`，同时保持稳定的 `minecraft_map` Mod ID、Java package、数据路径与 Schema ID 不变。
- 将设置简化为四个主要分类与 Advanced，统一使用直接颜色/状态开关、有界滑块、可见滚动条和响应式布局。
- 地图、路径点、档案和配置数据全部保存在当前安装环境本地；不提供遥测、分析、云同步、地图上传或服务器地址上传。

#### 性能

- 为客户端线程快照、计算/加载/保存队列、活跃内存、磁盘使用、tile 扫描、LOD 工作及缺失 tile 请求增加明确上限。
- 大规模 FPS、GPU、内存与磁盘目标仍是需求，不是已经通过基准验证的宣传结论。

#### 兼容性

- 面向 Minecraft Java Edition `1.21.3`、Fabric Loader `>=0.18.4`、Fabric API `>=0.114.1+1.21.3` 及 Java `>=21`。
- Mod Menu `>=12.0.1 <13.0.0` 为可选项；不安装时仍可使用普通快捷键与地图设置。
- 本 Mod 为纯客户端设计，服务器无需安装。

#### 迁移

- 这是首个公开 Alpha。`1.0.0` 前的数据兼容性尚未成为稳定公开契约；升级或降级前请备份 `.minecraft/config/minecraft_map`。
- 既有开发期 Schema 1 文件缺少可选 controls、雷达排除、图层模式、收藏及自定义分组字段时，会使用安全默认值。

#### 已知问题

- `0.1.0` 是 Alpha 预览，不是已经验证的稳定版本。
- Windows/macOS 真实硬件、多人服务器、Sodium/Iris、安装/未安装 Mod Menu、独立服务端 smoke、真实权限服务器传送、完整双语视觉矩阵及大规模已探索世界性能仍未完成充分验证。
- 此版本不支持且未验证 Linux。
- 洞穴视图只使用客户端已经接收的区块数据，但仍可能显示这些区块内的地下空间。

[Unreleased]: https://github.com/zoyluoblue/Minecraft_Map/compare/v0.1.1...HEAD
[0.1.1]: https://github.com/zoyluoblue/Minecraft_Map/releases/tag/v0.1.1
[0.1.0]: https://github.com/zoyluoblue/Minecraft_Map/releases/tag/v0.1.0
