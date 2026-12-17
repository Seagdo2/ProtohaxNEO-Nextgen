# ProtohaxNEO-Nextgen

ProtoHaxNeo 1.26.70 安卓版跨版本组合构建仓库。

当前版本：**v3.0.1**（versionCode `21`，versionName `3.0.1`）
安装包：`release/ProtohaxNEO-1.26.70-V3.0.1.apk`

![v3.0.1 HUD Edit / 悬浮窗编辑](docs/screenshots/v3.0.1-hud-edit.png)

![v3.0.1 游戏内效果](docs/screenshots/v3.0.1-ingame.png)

## 功能状态声明

**目前仅以下 3 处功能有效：**

1. **渲染**（ArrayList、HUD、悬浮窗等视觉渲染）
2. **杀戮发包**（KillAura 发包）
3. **Hitbox**

**其余功能全部无效，等待后续更新。**

## v3.0.1 更新内容

本版本为按指定版本边界重新组合构建的 **v3.0.1**：

- **底座与账号登录器：v1.3.4**
  - `AccountManager`、`MicrosoftLoginActivity`、`MsaDeviceCodeLogin`、`HttpUtils` 等回退到 v1.3.4 逻辑。
  - 账号登录成功后不会自动选中，需要到「账号」页手动点选刚登录的账号（v1.3.4 原始行为）。
- **局域网代理逻辑：v1.3.8**
  - 保留 v1.3.8 的 NetherNet 代理：TCP 19132 HTTP 信令、WebRTC 数据通道、回环 RakNet、上游 NetherNet 隧道与 watchdog 自愈。
  - 保留 v1.3.8 的 `android.googleplay` / `uwp.store` 回退、PlayFab 多人会话 token 获取逻辑。
  - 使用 v1.3.8 的 `XboxLiveAuth` 多人会话身份链，但 OkHttp 客户端超时配置恢复为 v1.3.4。
  - 回退 v1.4.9 的 UDP 7551 局域网发现 `NetherNetDiscovery.kt`，不包含 trickle ICE 等后续代理改动。
- **功能分类、ArrayList 视觉、悬浮窗、模块与协议：v1.4.9**
  - 保留 v1.4.9 全部模块与分类、`ModuleArrayList` / `ArrayListRenderer`、动态岛、HUD 编辑、主题与悬浮窗改动。
  - 保留 v1.4.9 的 Cloudburst 1.26.70 `Bedrock_v2259` 协议适配与测试。
  - 为 v1.4.9 的 `ModuleDeviceSpoof` 等模块接好 `loginKeyPair` 密钥传递。
- **已撤回的后续登录/代理改动**
  - 删除 v1.3.9 的 `RelayLoginSerializer.kt`、`TokenWithChainPayload`、`RelayListenerLoginRejected.kt`，不再发送 Token+Certificate 登录信封。
  - 不包含 v1.4.x 的 SISU 直连、Mojang 根公钥固定证书链、DeviceOS 对齐、clientData 重写等登录/代理改动。
  - 不包含 v1.5.0 / v1.5.1 的 ViaBedrock 登录重写与 `/v1/join` PongData 字段修正；`/v1/join` 与 TCP 19132 行为保持 v1.3.8 快照。

更详细的逐项差异与文件级取舍见 [`docs/移植说明.md`](docs/移植说明.md) 第三十节，以及 [`RELEASE_NOTES.md`](RELEASE_NOTES.md)。

## 构建信息

- 包名：`dev.sora.protohax`
- 版本：`versionCode 21` / `versionName 3.0.1`
- minSdk：28；targetSdk：34；架构：`arm64-v8a`
- 签名证书 SHA-256：`7031d7f0e7b2fdc380f748b5fa8695fae1a88429364384146936ba0040f5882f`
- APK SHA-256：`cebb5e9742771d48aa56905f223274b4c4f8eb8ab9202480a750973145469094`
- 核心依赖：Cloudburst `bedrock-connection` / `bedrock-codec` / `common` `3.0.0.Beta15-SNAPSHOT`（含 1.26.70 `Bedrock_v2259`）

## 使用方法

1. 安装 `release/ProtohaxNEO-1.26.70-V3.0.1.apk`（可直接覆盖旧签名版本）。
2. 在应用内完成微软账号登录后，进入「账号」页面**手动点选**要使用的账号。
3. 由于 v1.3.8 局域网代理不包含 UDP 7551 发现，局域网列表为空属正常现象；请在 Minecraft 服务器列表手动添加并进入 `127.0.0.1:19132`。

## 源码结构

```text
ProtohaxNEO-Nextgen/
├── ProtoHaxNeo/                 # 核心库源码（Java / Kotlin / Gradle）
├── ProtoHaxNeo-Android/         # 安卓端源码（Android / Kotlin / Gradle）
├── docs/
│   ├── 移植说明.md               # 完整版本演进与第三十节 v3.0.1 说明
│   └── screenshots/             # v3.0.1 实机截图
├── release/
│   └── ProtohaxNEO-1.26.70-V3.0.1.apk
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

- 本仓库为跨版本组合构建：**v1.3.4 登录器 + v1.3.8 局域网代理 + v1.4.9 模块/视觉/协议**。
- v3.0.1 目前仅渲染、杀戮发包、Hitbox 三处功能有效，其余功能等待后续更新。