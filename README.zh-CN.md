# ZoyLuo Map —— 面向 Minecraft 1.21.3 的 Fabric 小地图与全屏世界地图

[English](README.md) · [Modrinth](https://modrinth.com/mod/zoyluo-map) · [GitHub Releases](https://github.com/zoyluoblue/Minecraft_Map/releases) · [问题反馈](https://github.com/zoyluoblue/Minecraft_Map/issues) · [MIT 许可证](LICENSE)

![ZoyLuo Map minimap and full-screen world map feature visual / ZoyLuo Map 小地图与全屏世界地图功能视觉图](media/zoyluo-map-minimap-world-map-bilingual.webp)

ZoyLuo Map 是面向 Minecraft Java Edition 1.21.3 的早期 Alpha 纯客户端 Fabric 小地图与全屏世界地图。已探索地形、路径点、地图档案和设置保存在玩家本机，并提供可筛选的实时实体雷达、自动洞穴视图及按服务器启用的公平模式；服务器按设计无需安装本 Mod。

> **0.1.1 Alpha：** 这是公开预览版，不是已经验证的稳定版本。源码与制品自动检查已通过，但 Windows/macOS、多人服务器、Sodium/Iris、独立服务端行为、权限服务器传送、完整双语视觉矩阵及大规模性能仍需真实环境验证。

## 快速信息

| 项目 | 要求或状态 |
| --- | --- |
| Minecraft | 仅 Java Edition `1.21.3` |
| Loader | Fabric Loader `>=0.18.4` |
| 必需依赖 | 面向 Minecraft `1.21.3` 的 Fabric API `>=0.114.1+1.21.3` |
| Java | `>=21` |
| 安装端 | 按设计为纯客户端；服务器无需安装 |
| 可选集成 | Mod Menu `>=12.0.1 <13.0.0` |
| 语言 | English 与简体中文；通过 Minecraft 原生语言设置切换 |
| 发布通道 | Alpha / 早期预览 |
| 许可证 | MIT |

## 0.1.1 Alpha 功能

### 小地图与世界地图

- 圆形或方形 HUD 小地图、六个屏幕位置、方位显示、可配置显示框尺寸及独立内容缩放。
- 支持平移、以光标为中心的滚轮缩放、右侧缩放轨及最大 10,000 方块可见直径的全屏地图。
- 缓存浏览主世界、下界与末地，并分别保存各维度的视图与图层状态。
- 主世界自动显示附近洞穴视图；下界按高度显示切片，且只使用客户端已经收到的区块数据。

### 坐标与路径点

- 按 `B` 打开以列表为核心的“坐标与路径点”管理器，不会自动创建标记。
- 保存当前位置，或在已知维度输入有限的自定义 `X/Y/Z` 坐标。
- 搜索、筛选、排序、收藏、分组、定色、编辑、显示/隐藏、批量整理及删除路径点。
- 支持命名可视色块、图标、可搜索分组、一次撤销及保留最近一个死亡点。
- 可选的同维度传送仅在实时命令树允许时提交一次原版 `/tp` 命令；绝不绕过服务器权限或强制加载目的地。

### 追踪实体雷达

- 在已配置范围内显示客户端正在追踪的活体实体。
- 自己与其他玩家统一使用紧凑的方向三角形；其他玩家保持蓝色，非玩家活体仍使用紧凑的分类色标记。
- 支持按大类与 EntityType 搜索和勾选，也可包含其他 Mod 正确注册的活体类型。
- 掉落物、箭矢、矿车、船、离线位置、生命值、归属信息及移动历史不进入雷达。

### 公平模式

- 公平模式按服务器保存；当服务器规则限制雷达、洞穴视图或传送辅助时可单独启用。
- 启用后隐藏其他玩家、活体实体雷达、洞穴/下界切片和坐标传送，同时保留地表地图、本地路径点及玩家自己的位置。
- ZoyLuo Map 不推断世界种子、不强制加载区块，也不绘制客户端尚未接收的区块。

### 本地优先数据

- 地图数据按保护隐私的服务器身份、玩家 UUID、档案和维度隔离。
- 同一账号在同一安装环境重连后，可以恢复自己的地图与路径点。
- 不提供遥测、分析、云同步、地图上传、服务器地址上传或玩家移动历史。
- 工作队列、缓存、扫描与磁盘使用具有明确实现上限；大规模 FPS、GPU、内存与磁盘目标尚未通过基准实测。

## 图库

![ZoyLuo Map coordinates, waypoint groups, entity radar filters, and Fair Play feature visual / ZoyLuo Map 坐标、路径点分组、实体雷达筛选与公平模式功能视觉图](media/zoyluo-map-waypoints-radar-bilingual.webp)

## 安装

### 环境要求

- Minecraft Java Edition `1.21.3`
- Fabric Loader `0.18.4` 或更高版本
- 面向 Minecraft `1.21.3` 的 Fabric API `0.114.1+1.21.3` 或更高版本
- Java `21` 或更高版本
- 可选：Mod Menu `12.x`

### 安装步骤

1. 为 Minecraft `1.21.3` 安装 Fabric Loader。
2. 安装对应版本的 Fabric API。
3. 从 [Modrinth](https://modrinth.com/mod/zoyluo-map) 或 [GitHub Releases](https://github.com/zoyluoblue/Minecraft_Map/releases) 下载 ZoyLuo Map `0.1.1` Alpha JAR。
4. 将本 Mod 与 Fabric API JAR 放入客户端的 `mods` 文件夹。
5. 启动 Minecraft，并使用 `M`、`Left Alt/Option + M` 或 `B`。

按设计，服务器无需安装 ZoyLuo Map。升级或降级 Alpha 构建前请备份 `.minecraft/config/minecraft_map`；`1.0` 前的数据兼容性尚未成为稳定公开契约。

## 默认快捷键

全部七个动作都可在 ZoyLuo Map 设置中全局重绑。完全重复的绑定会被拒绝；与 Minecraft 或其他 Mod 的潜在冲突会提示警告，但不会静默替换玩家的选择。

| 平台 | 默认按键 | 操作 |
| --- | --- | --- |
| Windows / macOS | `M` | 打开或关闭全屏地图 |
| Windows | `Left Alt + M` | 打开或关闭地图设置 |
| macOS | `Left Option + M` | 打开或关闭地图设置 |
| Windows / macOS | `B` | 打开或关闭“坐标与路径点” |
| Windows / macOS | `上方向键` / `下方向键` | 在 `0.25..16` 范围内放大 / 缩小地图内容 |
| Windows / macOS | `左方向键` / `右方向键` | 在 `64..256` 像素范围内放大 / 缩小地图显示框 |

### 使用方法

1. **打开全屏地图：** 游戏中按 `M`；再次按 `M` 或按 `Esc` 关闭。地图内可使用鼠标滚轮缩放、按住鼠标左键拖动平移、右键点击位置打开地图操作，并按 `Home` 回到玩家位置。
2. **打开地图设置：** Windows 按住 `Left Alt` 再按 `M`；macOS 按住 `Left Option` 再按 `M`。组合键优先于单独的 `M`，因此只会打开设置，不会同时打开全屏地图。
3. **管理坐标与路径点：** 按 `B` 打开“坐标与路径点”；再次按 `B` 或按 `Esc` 关闭。
4. **调整小地图：** 仅在未打开菜单的游戏过程中，轻按 `上方向键` / `下方向键` 调整地图缩放，轻按 `左方向键` / `右方向键` 调整小地图显示框大小。每次重新按键只调整一个有界步长；需要继续调整时先松开再按。
5. **修改快捷键：** 打开 **地图设置 → 控制**，点击对应功能的 **修改**，输入新的按键或组合键，再用 **应用** 或 **完成** 保存；点击 **默认** 只恢复当前功能的默认绑定。

文本输入框获得焦点或正在录入新快捷键时，地图快捷键会暂时停用。完全重复的绑定会被拒绝；与 Minecraft 或其他 Mod 的潜在冲突只会提示，不会静默替换玩家的绑定。

## 数据、隐私与服务器规则

- 面向玩家的设置与路径点保存在本地 `.minecraft/config/minecraft_map`。
- 文件名不使用原始服务器地址；服务器数据通过本地加盐的加密摘要识别。
- 路径点不会共享给其他玩家或设备，也不会自动同步。
- 洞穴视图使用 Minecraft 客户端已经接收的区块数据。即使玩家没有亲自走过所有空间，它仍可能显示这些已接收区块内的地下空间。
- 跨维度、公平模式开启、断线、坐标无效，或实时原版命令树未提供可执行 `/tp` 路径时，坐标传送都会被禁用。
- 如果服务器规则禁止雷达或洞穴地图，请在进入前启用公平模式。

## 常见问题

### ZoyLuo Map 是纯客户端 Mod 吗？

是。它按纯客户端 Fabric Mod 设计，服务器无需安装；此 Alpha 的独立服务端 smoke 仍未完成。

### 支持哪个 Minecraft 版本？

当前 Alpha 仅面向 Minecraft Java Edition `1.21.3`，并使用 Fabric Loader 与 Fabric API。

### Fabric API 必须安装吗？Mod Menu 呢？

Fabric API 是必需依赖。Mod Menu 为可选项，只增加一个集成入口。

### 会显示客户端尚未收到的区块吗？

不会。ZoyLuo Map 不推断世界种子、不强制加载区块，也不显示客户端尚未接收的区块；洞穴切片仍可能显示玩家没有亲自走过、但已经包含在已接收区块数据中的地下空间。

### 实体雷达显示什么？

它只显示客户端正在追踪的活体实体，并受范围与 EntityType 筛选控制。掉落物、箭矢、矿车、船、离线位置、生命值、名称及移动历史都被排除。

### 可以无权限传送吗？

不可以。传送仅限当前维度，需要关闭公平模式、实时命令树存在可执行的原版 `/tp` 路径，并且至多提交一次命令尝试。

### 会上传地图或玩家数据吗？

不会。本 Mod 没有遥测、分析、云同步、地图上传、服务器地址上传或玩家移动历史。

### 路径点会分享给其他玩家或设备吗？

不会。路径点保留在当前安装环境本地，不会自动分享或同步。

### 兼容 Sodium、Iris、Windows、macOS 或 Linux 吗？

此 Alpha 尚未完成兼容性验证。Windows 与 macOS 是目标平台，Sodium 与 Iris 是期望集成；Linux 当前不支持且未验证。

### 0.1.1 是稳定版本吗？

不是。版本 `0.1.1` 是 Alpha 预览；文档规定的 `1.0.0` 兼容性、UI、服务器和性能门禁仍未完成。

## 构建与验证

```bash
./gradlew clean check releaseBundle
```

项目面向 Java 21 构建，并在 `build/libs/` 生成 remapped JAR、sources JAR 与 `SHA256SUMS.txt`。自动检查覆盖本地化 key 一致性、核心数据规则、有界 pipeline 行为、坐标界面布局几何、传送安全及发布制品内容，但不能替代上文列出的真实兼容与交互测试。

已批准的依赖版本与许可证记录在[第三方声明](THIRD_PARTY_NOTICES.md)中；版本详情见[变更日志](CHANGELOG.md)。

## 支持与许可证

请通过 [GitHub Issues](https://github.com/zoyluoblue/Minecraft_Map/issues) 报告可复现问题，并附上 Minecraft 版本、Fabric Loader/Fabric API 版本、相关 Mod 列表、复现步骤、日志及公平模式是否开启。附加文件前请移除服务器地址与个人数据。

ZoyLuo Map 使用 [MIT 许可证](LICENSE)。这是独立社区项目，与 Mojang Studios 或 Microsoft 无关联，也未获得其背书。
