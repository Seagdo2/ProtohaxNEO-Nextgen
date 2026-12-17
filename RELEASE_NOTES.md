# ProtohaxNEO-Nextgen v3.0.2

**发布文件：** `ProtohaxNEO-1.26.70-V3.0.2.apk`
**版本：** v3.0.2（versionCode 22 / versionName 3.0.2）
**包名：** `dev.sora.protohax`（minSdk 28 / targetSdk 34 / arm64-v8a）

## 当前功能状态

**v3.0.2 已同步 CloudburstMC/Protocol 最新 3.0 分支协议库，并补齐全部模块注册与 1.26.70 协议适配。**

- 源码中全部 **53 个模块**均已注册并编入 APK（含此前遗漏的 `ModuleInfiniteAura` 百米大刀、`ModuleAntiBot` 防假人）。
- 此前 v3.0.1“仅渲染、杀戮发包、Hitbox 3 处有效，其余功能无效”的声明已解除。
- 各模块实际效果取决于目标服务器版本、反作弊与配置，建议逐项验证。

## 更新内容

### 1. 协议库更新与版本锁定

根据 `https://github.com/CloudburstMC/Protocol` 最新 `3.0` 分支核对：

- 最新提交：`94107b5640f878b8f37f8d6c4b8da7dc7615524f`（2026-12-14）
- 版本：`3.0.0.Beta15-SNAPSHOT`
- Maven 快照：`3.0.0.Beta15-20261214.154523-9`

v3.0.1 已使用该最新快照，无更新版本可拉取；本次将所有协议库显式声明并强制统一版本，全部打入核心 shadowJar：

- `bedrock-connection` · `bedrock-codec` · `common`：`3.0.0.Beta15-SNAPSHOT`
- `netty-transport-raknet` · `netty-transport-common`：`1.1.0.CR4-SNAPSHOT`

同时复核 1.26.70 的 `Bedrock_v2259` codec 与 `RelayListenerAutoCodec` 中 v291–v2259 共 66 个 codec 注册项，无缺失或错名。

### 2. 全部模块恢复注册

- `ModuleManager.init()` 补上 `registerModule(ModuleInfiniteAura())`。
- 全量扫描确认 53 个 `CheatModule` 子类全部注册；安卓专属模块 `ModuleESP`、`ModuleMusic`、`ModuleNameTags` 由 `MinecraftRelay.registerAdditionalModules` 注册。
- 保留 v1.4.9 的 1.26.70 `PlayerAuthInputPacket` 适配与各模块发包默认字段补齐逻辑。

### 3. 版本与构建校验

- `aapt2 dump badging`：`package: name='dev.sora.protohax' versionCode='22' versionName='3.0.2'`
- `apksigner verify --print-certs`：签名证书 SHA-256 `7031d7f0e7b2fdc380f748b5fa8695fae1a88429364384146936ba0040f5882f`（可直接覆盖安装历史版本）
- APK SHA-256：`2d08242eca26a4648954dee3a321c08c56af3c85d055ac7a46e1da14bd020904`
- 核心 JAR 包含 `Bedrock_v2259`、`ModuleAntiBot`、`ModuleInfiniteAura`；APK DEX 包含 `ModuleInfiniteAura`、`ModuleAntiBot`、`Bedrock_v2259`。

## 实机截图（v3.0.1 界面，v3.0.2 沿用）

![v3.0.1 HUD Edit](docs/screenshots/v3.0.1-hud-edit.png)

![v3.0.1 游戏内效果](docs/screenshots/v3.0.1-ingame.png)

## 历史版本 v3.0.1

v3.0.1 为 **v1.3.4 登录器 + v1.3.8 局域网代理 + v1.4.9 模块/视觉/协议** 的组合构建，详细取舍见 `docs/移植说明.md` 第三十节。