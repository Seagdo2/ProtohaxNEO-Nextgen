# ProtohaxNEO-Nextgen

ProtoHaxNeo 1.26.70 安卓版跨版本组合构建仓库。

当前版本：**v3.0.2**（versionCode `22`，versionName `3.0.2`）
安装包：`release/ProtohaxNEO-1.26.70-V3.0.2.apk`

![v3.0.1 HUD Edit / 悬浮窗编辑（v3.0.2 沿用同一套界面）](docs/screenshots/v3.0.1-hud-edit.png)

![v3.0.1 游戏内效果（v3.0.2 沿用同一套界面）](docs/screenshots/v3.0.1-ingame.png)

## 功能状态声明

**v3.0.2 已同步 CloudburstMC/Protocol 最新 3.0 分支协议库，并补齐全部模块注册与协议适配。**

- 源码中的全部 **53 个模块**均已注册并编入 APK，包括此前遗漏的 `ModuleInfiniteAura`（百米大刀）与 `ModuleAntiBot`（防假人）。
- 此前 v3.0.1“仅渲染、杀戮发包、Hitbox 3 处有效，其余功能无效”的限制已解除。
- 各模块的实际效果仍取决于目标服务器版本、反作弊与配置，建议逐项开启验证。

## v3.0.2 更新内容

### 1. 协议库按 CloudburstMC/Protocol 最新源码同步并锁定

核对上游 `https://github.com/CloudburstMC/Protocol`：

- 默认分支：`3.0`
- 最新提交：`94107b5640f878b8f37f8d6c4b8da7dc7615524f`（2026-12-14，Serialize the third entity flag group and fix flags 131 and 132）
- `gradle.properties` 版本：`3.0.0.Beta15-SNAPSHOT`
- Maven 最新快照：`3.0.0.Beta15-20261214.154523-9`

当前 v3.0.1 使用的快照已经是上游最新构建，因此没有更高版本可升级；本次将全部协议库显式声明、强制统一版本并重新打入核心 shadowJar：

- `org.cloudburstmc.protocol:bedrock-connection:3.0.0.Beta15-SNAPSHOT`
- `org.cloudburstmc.protocol:bedrock-codec:3.0.0.Beta15-SNAPSHOT`
- `org.cloudburstmc.protocol:common:3.0.0.Beta15-SNAPSHOT`
- `org.cloudburstmc.netty:netty-transport-raknet:1.1.0.CR4-SNAPSHOT`
- `org.cloudburstmc.netty:netty-transport-common:1.1.0.CR4-SNAPSHOT`

已重新校验 1.26.70 对应的 `Bedrock_v2259` codec 及全部 66 个历史 codec 注册项（v291–v2259），无缺失或错名。

### 2. 恢复全部模块注册

- 在 `ModuleManager.init()` 中补注册 `ModuleInfiniteAura`。
- 校验 `CheatCategory` / `ModuleManager` 中所有 `CheatModule` 子类：**53/53 已注册**；安卓专属模块 `ModuleESP`、`ModuleMusic`、`ModuleNameTags` 仍由 `MinecraftRelay.registerAdditionalModules` 注册。
- 所有模块继续统一走 v1.4.9 的 1.26.70 `PlayerAuthInputPacket` 适配路径。

### 3. 版本与构建

- `versionCode 22` / `versionName "3.0.2"`。
- 核心 JDK 11：`publishToMavenLocal shadowJar --offline` 成功，新核心 JAR 已发布到本地 Maven 供安卓打包。
- 安卓 JDK 17：`:app:assembleRelease --offline` 成功。
- 签名证书 SHA-256 保持 `7031d7f0e7b2fdc380f748b5fa8695fae1a88429364384146936ba0040f5882f`，可直接覆盖安装旧版。
- APK SHA-256：`2d08242eca26a4648954dee3a321c08c56af3c85d055ac7a46e1da14bd020904`。

## 历史版本 v3.0.1 摘要

- 底座与账号登录器：v1.3.4
- 局域网代理逻辑：v1.3.8
- 功能分类、ArrayList 视觉、悬浮窗、模块与协议：v1.4.9
- 更完整的逐项差异见 [`docs/移植说明.md`](docs/移植说明.md) 第三十、三十一节。

## 构建信息

- 包名：`dev.sora.protohax`
- 版本：`versionCode 22` / `versionName 3.0.2`
- minSdk：28；targetSdk：34；架构：`arm64-v8a`
- 签名证书 SHA-256：`7031d7f0e7b2fdc380f748b5fa8695fae1a88429364384146936ba0040f5882f`
- APK SHA-256：`2d08242eca26a4648954dee3a321c08c56af3c85d055ac7a46e1da14bd020904`
- 核心依赖：Cloudburst `bedrock-connection` / `bedrock-codec` / `common` `3.0.0.Beta15-SNAPSHOT`（含 1.26.70 `Bedrock_v2259`；快照 `3.0.0.Beta15-20261214.154523-9`，对应上游 commit `94107b56`）

## 使用方法

1. 安装 `release/ProtohaxNEO-1.26.70-V3.0.2.apk`（可直接覆盖旧签名版本）。
2. 在应用内完成微软账号登录后，进入「账号」页面**手动点选**要使用的账号。
3. 由于 v1.3.8 局域网代理不包含 UDP 7551 发现，局域网列表为空属正常现象；请在 Minecraft 服务器列表手动添加并进入 `127.0.0.1:19132`。
4. 进入游戏后可按需开启各模块；如某模块在特定服务器上无效，请结合应用内日志排查服务端版本/反作弊差异。

## 源码结构

```text
ProtohaxNEO-Nextgen/
├── ProtoHaxNeo/                 # 核心库源码（Java / Kotlin / Gradle）
├── ProtoHaxNeo-Android/         # 安卓端源码（Android / Kotlin / Gradle）
├── docs/
│   ├── 移植说明.md               # 完整版本演进与第三十一节 v3.0.2 说明
│   └── screenshots/             # 实机截图
├── release/
│   ├── ProtohaxNEO-1.26.70-V3.0.1.apk
│   └── ProtohaxNEO-1.26.70-V3.0.2.apk
├── README.md
└── RELEASE_NOTES.md
```

## 从源码构建

1. 使用 JDK 11 在 `ProtoHaxNeo/` 执行：

   ```bash
   ./gradlew publishToMavenLocal shadowJar --offline
   ```

2. 使用 JDK 17 与 Android SDK 在 `ProtoHaxNeo-Android/` 执行：

   ```bash
   ./gradlew :app:assembleRelease --offline
   ```

3. 输出 APK 位于 `ProtoHaxNeo-Android/app/build/outputs/apk/release/app-release.apk`。

## 说明

- 本仓库为跨版本组合构建：**v1.3.4 登录器 + v1.3.8 局域网代理 + v1.4.9 模块/视觉/协议**，v3.0.2 在此基础上同步最新 Cloudburst Protocol 3.0 快照并补齐全部模块注册。
- 协议库版本已在 `ProtoHaxNeo/build.gradle` 显式锁定，避免传递依赖漂移。