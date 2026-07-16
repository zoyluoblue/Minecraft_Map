# Third-Party Dependency Record / 第三方依赖记录

Verified on / 核验日期：`2026-07-15`

ZoyLuo Map does not shade or redistribute the dependencies below in its production JAR. Required runtime components are installed separately by the player or launcher; build-only and optional compile-only components are not runtime requirements. / ZoyLuo Map 不会将下列依赖 shade 或重新打包进正式 JAR。必需运行时组件由玩家或启动器单独安装；仅构建和可选 compile-only 组件不是运行时强制依赖。

| Component / 组件 | Pinned version / 固定版本 | Role / 用途 | License / 许可证 | Source / 来源 | Inspected artifact SHA-256 / 已检查制品 SHA-256 |
| --- | --- | --- | --- | --- | --- |
| Fabric Loader | `0.18.4` | Required runtime, not bundled / 必需运行时，不打包 | Apache-2.0 | [FabricMC/fabric-loader](https://github.com/FabricMC/fabric-loader) | `ea300b841949a290641db8c137e3da205462a089a7472d8f1657179fd23bcf4a` |
| Fabric API | `0.114.1+1.21.3` | Required runtime, not bundled / 必需运行时，不打包 | Apache-2.0 | [FabricMC/fabric](https://github.com/FabricMC/fabric) | `357a4fe24c7a7248320d2099b8567b65fd2f4271a3faf9c7f369dd2c18ab4157` |
| Mod Menu | `12.0.1` | Optional compile-only adapter; opt-in local runtime only / 可选 compile-only 适配器；仅显式启用本地运行 | MIT | [TerraformersMC/ModMenu](https://github.com/TerraformersMC/ModMenu) | `9dc371fac5aa9911169ce53bb8191a84825ece2f0d250bef7e123bf4bf66be63` |
| Yarn mappings v2 | `1.21.3+build.2` | Build-time names only / 仅构建期映射 | CC0-1.0 | [FabricMC/yarn](https://github.com/FabricMC/yarn) | `9aa7868d07af5b6a8f8b89c010cb329b1adb730a81e72e7796bc6cc6ebeb83bf` |
| Minecraft Java Edition | `1.21.3` | Launcher-provided game; not redistributed / 启动器提供的游戏本体；不重新分发 | Mojang/Microsoft terms | [Minecraft EULA](https://www.minecraft.net/eula) | Not redistributed / 不重新分发 |

## Enforcement / 强制检查

- `./gradlew check` resolves exactly `com.terraformersmc:modmenu:12.0.1`, verifies the approved JAR SHA-256 above, checks its `fabric.mod.json` identity/version/license, and confirms its embedded `LICENSE` contains the MIT license text. / `./gradlew check` 只解析 `com.terraformersmc:modmenu:12.0.1`，核对上述已批准 JAR SHA-256、`fabric.mod.json` 的身份/版本/许可证，并确认其 `LICENSE` 包含 MIT 许可证文本。
- `scripts/verify_release_artifact.py` rejects bundled Mod Menu/verification classes, nested JARs, unsafe paths, generated files, and missing release metadata. / `scripts/verify_release_artifact.py` 会拒绝被打包的 Mod Menu/验证类、嵌套 JAR、不安全路径、生成文件及缺失的发布 metadata。
- Version or hash changes require a deliberate review of source, license, supported Minecraft version, and the optional installed/absent runtime matrix before this record and the verifier are updated. / 版本或 hash 变化时，必须先重新检查来源、许可证、支持的 Minecraft 版本及可选依赖安装/缺失运行矩阵，再更新本记录和验证器。

Compilation and artifact inspection do not constitute a compatibility claim. Mod Menu, Sodium, Iris, Windows, and macOS remain unverified until the documented real-runtime matrix is executed. / 编译与制品检查不构成兼容性声明；在完成文档规定的真实运行矩阵前，Mod Menu、Sodium、Iris、Windows 和 macOS 仍保持未验证。
