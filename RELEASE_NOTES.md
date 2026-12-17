# ProtohaxNEO-Nextgen v3.0.1

**发布文件：** `ProtohaxNEO-1.26.70-V3.0.1.apk`
**版本：** v3.0.1（versionCode 21 / versionName 3.0.1）
**包名：** `dev.sora.protohax`（minSdk 28 / targetSdk 34 / arm64-v8a）

## 当前功能状态

目前仅支持以下 3 处功能：

1. 渲染（ArrayList / HUD / 悬浮窗等视觉渲染）
2. 杀戮发包（KillAura 发包）
3. Hitbox

其余功能全部无效，等待后续更新。

## 更新内容

### 1. 底座与账号登录器回退到 v1.3.4

- 安卓账号登录管理 `AccountManager`、登录界面 `MicrosoftLoginActivity` 回退到 v1.3.4。
- 核心微软设备码登录 `MsaDeviceCodeLogin`、`HttpUtils` 回退到 v1.3.4。
- 登录成功后不自动切换当前账号，需要在「账号」页手动点选账号（v1.3.4 原始行为）。

### 2. 局域网代理逻辑回退到 v1.3.8

- 采用 v1.3.8 的 NetherNet 代理实现：`NetherNetBridge`、`NetherNetHttp`、`NetherNetTunnels`、`NetherNetCrypto`、`WebRtcCore`、`WebRtcPeer`。
- 保留 TCP 19132 HTTP 信令、WebRTC 数据通道、回环 RakNet、上游 NetherNet 隧道与 watchdog 自愈。
- 保留 v1.3.8 的 `android.googleplay` / `uwp.store` 回退、PlayFab 多人会话 token 获取，以及 `XboxLiveAuth` 多人会话身份链；OkHttp 客户端超时配置恢复为 v1.3.4。
- 删除 v1.4.9 新增的 UDP 7551 局域网发现 `NetherNetDiscovery.kt`，并回退 WebRTC trickle ICE 等后续代理改动。
- 局域网列表为空时，请从服务器列表手动添加并进入 `127.0.0.1:19132`。

### 3. 功能分类、ArrayList 视觉、悬浮窗、模块与协议采用 v1.4.9

- 保留 v1.4.9 全部模块与分类（`LuminaDynamicIsland`、`SolsticeKillAura`、`SolsticeVelocity`、`ColorValue`、`ModuleDeviceSpoof` 等）。
- 保留 v1.4.9 的 `ModuleArrayList`、`ArrayListRenderer`、HUD 编辑、动态岛、主题与悬浮窗改动。
- 保留 v1.4.9 的 Cloudburst 1.26.70 `Bedrock_v2259` 协议适配与测试。
- 接通 `loginKeyPair` 到 v1.4.9 的 `ModuleDeviceSpoof` 等模块。

### 4. 撤回 v1.3.9 之后的登录/代理改动

- 删除 `RelayLoginSerializer.kt`、`TokenWithChainPayload`、`RelayListenerLoginRejected.kt`；不再发送 Token+Certificate 登录信封。
- 不包含 v1.4.x 的 SISU 直连、Mojang 根公钥固定证书链、DeviceOS 对齐、clientData 重写、Windows10/uwp.store 的 storePlatform 改动。
- 不包含 v1.5.0 / v1.5.1 的 ViaBedrock 登录重写与 `/v1/join` PongData 字段修正；`/v1/join` 与 TCP 19132 行为保持 v1.3.8 快照。

## 构建校验

- `aapt2 dump badging`：`package: name='dev.sora.protohax' versionCode='21' versionName='3.0.1'`
- `apksigner verify --print-certs`：签名证书 SHA-256 `7031d7f0e7b2fdc380f748b5fa8695fae1a88429364384146936ba0040f5882f`
- APK SHA-256：`cebb5e9742771d48aa56905f223274b4c4f8eb8ab9202480a750973145469094`
- DEX 抽查包含：`android.googleplay`、`NetherNet multiplayer token acquired`、`NetherNet upstream login uses multiplayer TokenPayload`、`NetherNetManager`、`SolsticeKillAura`、`LuminaDynamicIsland`、`Color Mode`、`loginKeyPair`
- DEX 抽查不包含：`RelayLoginSerializer`、`TokenWithChainPayload`、`NetherNetDiscovery`、`LAN discovery`、`RelayListenerLoginRejected`、`upstream login uses Token+Certificate`

## 实机截图

![v3.0.1 HUD Edit](docs/screenshots/v3.0.1-hud-edit.png)

![v3.0.1 游戏内效果](docs/screenshots/v3.0.1-ingame.png)