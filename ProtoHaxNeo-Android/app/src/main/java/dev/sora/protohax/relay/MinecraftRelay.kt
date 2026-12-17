package dev.sora.protohax.relay

import java.net.InetSocketAddress
import kotlin.concurrent.thread
import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import dev.sora.protohax.MyApplication
import dev.sora.relay.game.GameSession
import dev.sora.relay.MinecraftRelayListener
import dev.sora.relay.MinecraftRelay as CoreMinecraftRelay
import dev.sora.protohax.relay.modules.ModuleESP
import dev.sora.relay.cheat.module.ModuleManager
import dev.sora.protohax.relay.modules.ModuleMusic
import dev.sora.relay.cheat.command.CommandManager
import dev.sora.relay.session.MinecraftRelaySession
import dev.sora.protohax.relay.modules.ModuleNameTags
import dev.sora.protohax.ui.overlay.ConfigSectionShortcut
import dev.sora.relay.cheat.config.ConfigManagerFileSystem
import org.cloudburstmc.netty.channel.raknet.RakReliability
import dev.sora.relay.cheat.command.impl.CommandDownloadWorld
import dev.sora.relay.session.listener.RelayListenerAutoCodec
import dev.sora.relay.cheat.config.section.ConfigSectionModule
import dev.sora.protohax.ui.components.screen.settings.Settings
import dev.sora.protohax.util.NetworkOptimizer
import dev.sora.protohax.nethernet.NetherNetManager
import dev.sora.relay.session.listener.xbox.RelayListenerXboxLogin

import dev.sora.relay.session.listener.RelayListenerEncryptedSession
import dev.sora.relay.cheat.module.impl.misc.ModuleResourcePackSpoof

object MinecraftRelay {

    @Volatile
    private var relay: CoreMinecraftRelay? = null

    val isRelayRunning: Boolean
        get() = relay?.isRunning == true

    val session = GameSession()
    var chineseMode = false
    val moduleManager: ModuleManager
    val configManager: ConfigManagerFileSystem

    @Volatile
    var modulesReady = false
        private set

    var loaderThread: Thread? = null

    init {
        moduleManager = ModuleManager(session)

        // load asynchronously
        loaderThread = thread {
            try {
                moduleManager.init()
                registerAdditionalModules(moduleManager)
                MyApplication.instance.getExternalFilesDir("resource_packs")?.also {
                    if (!it.exists()) it.mkdirs()
                    ModuleResourcePackSpoof.resourcePackProvider = ModuleResourcePackSpoof.FileSystemResourcePackProvider(it)
                }

                if (Settings.enableCommandManager.getValue(MyApplication.instance)) {
                    // command manager will register listener itself
                    val commandManager = CommandManager(session)
                    commandManager.init(moduleManager)
                    MyApplication.instance.getExternalFilesDir("downloaded_worlds")?.also {
                        commandManager.registerCommand(CommandDownloadWorld(session.eventManager, it))
                    }
                }
            } catch (t: Throwable) {
                logError("initialize modules", t)
            } finally {
                modulesReady = true
                // 模块是异步加载的：加载完成前 RenderLayerView 的首帧可能已经画过，
                // 这里主动通知悬浮渲染层重绘一次，避免 ArrayList 因首帧空列表而永久不刷新。
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching { MyApplication.overlayManager.loadHudOffset() }
                    runCatching { MyApplication.overlayManager.invalidateRenderLayer() }
                }
                // clean-up
                loaderThread = null
            }
        }

        configManager = ConfigManagerFileSystem(MyApplication.instance.getExternalFilesDir("configs")!!, ".json").also {
            it.addSection(ConfigSectionModule(moduleManager))
            it.addSection(ConfigSectionShortcut(MyApplication.overlayManager))
        }
    }

    private fun registerAdditionalModules(moduleManager: ModuleManager) {
        runCatching { moduleManager.registerModule(ModuleESP()) }.onFailure { logError("register ModuleESP", it) }
        runCatching { moduleManager.registerModule(ModuleMusic()) }.onFailure { logError("register ModuleMusic", it) }
        runCatching { moduleManager.registerModule(ModuleNameTags()) }.onFailure { logError("register ModuleNameTags", it) }
    }

    private fun constructRelay(): CoreMinecraftRelay {
        val coreRelay = CoreMinecraftRelay(object : MinecraftRelayListener {
            override fun onSessionCreation(session: MinecraftRelaySession): InetSocketAddress {
                // 1) Lumina AutoCodec：本地应答 RequestNetworkSettings + 按客户端协议选 codec + 放开编码上限
                session.listeners.add(RelayListenerAutoCodec(session))
                // 2) 游戏会话（模块/事件），需要在登录监听器消费 LoginPacket 之前准备物品/方块定义表
                this@MinecraftRelay.session.netSession = session
                session.listeners.add(this@MinecraftRelay.session)
                // 3) 每个会话独立的登录/加密监听器（Lumina 式：收到 Login 才连接上游，
                //    等上游 NetworkSettings 协商好压缩后再发登录包，并使上游加密握手在代理侧终止）
                val forceOffline = Settings.offlineSessionEncryption.getValue(MyApplication.instance)
                val account = AccountManager.currentAccount
                val loginListener: RelayListenerEncryptedSession = try {
                    if (account != null && !forceOffline) {
                        val accessToken = account.refresh()
                        logInfo("LAN relay uses Xbox account: ${account.remark} (${account.platform.deviceType}, full auth)")
                        RelayListenerXboxLogin(accessToken, account.platform)
                    } else {
                        if (forceOffline) {
                            logInfo("offline session override enabled, using self-signed login")
                        } else {
                            logInfo("no Xbox account selected, using self-signed login for this session")
                        }
                        RelayListenerEncryptedSession()
                    }
                } catch (t: Throwable) {
                    if (account != null && !forceOffline) {
                        logError("Xbox account ${account.remark} refresh/prepare failed, falling back to offline self-signed login; online upstream servers will reject this", t)
                    } else {
                        logError("prepare login listener", t)
                    }
                    RelayListenerEncryptedSession()
                }
                loginListener.session = session
                session.loginKeyPair = loginListener.loginKeyPair
                session.listeners.add(loginListener)

                val address = RelayConfig.targetAddress()
                logInfo("SessionCreation -> upstream $address (connect deferred until LoginPacket)")
                return address
            }
        })
        // 上游为 NetherNet 服务器（1.26.50+）时，核心通过本地回环 RakNet 接入点连接到
        // NetherNetUpstreamTunnel；探测失败则回调返回 null，核心继续直连旧版 RakNet 服务器。
        coreRelay.upstreamAddressOverride = { session, upstream ->
            NetherNetManager.prepareUpstreamBridge(session, upstream)
        }
        return coreRelay
    }

    fun updateNetworkOptimization(enabled: Boolean = NetworkOptimizer.isEnabled(MyApplication.instance)) {
        relay?.setNetworkOptimization(enabled)
    }

    fun updateReliability() {
        relay?.optionReliability = if (Settings.enableRakReliability.getValue(MyApplication.instance))
            RakReliability.RELIABLE_ORDERED else RakReliability.RELIABLE
    }

    fun updateChinese() {
        chineseMode = !Settings.enableChinese.getValue(MyApplication.instance)
    }

    fun updateChineseNew() {
        chineseMode = Settings.enableChinese.getValue(MyApplication.instance)
    }

    /**
     * 按 Lumina 的 captureMode 启动中继：
     * 真实 RakNet 服务端绑定 0.0.0.0:19132，带 RAK_ADVERTISEMENT 与随机 GUID；
     * 核心绑定时会移除 RakServerRateLimiter，并设置 BedrockChannelInitializer/PacketDirection 与编码上限。
     */
    fun announceRelayUp() {
        loaderThread?.join()
        if (!RelayConfig.isConfigured()) {
            throw IllegalStateException("请先在主界面填写上游服务器地址")
        }
        NetworkOptimizer.applyToCurrentThread()
        if (relay == null) {
            relay = constructRelay()
        }
        updateReliability()
        updateNetworkOptimization()
        if (!relay!!.isRunning) {
            val bindAddress = InetSocketAddress("0.0.0.0", RelayConfig.LAN_PORT)
            logInfo("starting Lumina LAN relay on $bindAddress -> ${RelayConfig.host()}:${RelayConfig.port()}")
            relay!!.bind(bindAddress)
            logInfo("LAN relay started (port ${RelayConfig.LAN_PORT})")
        }
        // MC 1.26.50+/26.60+ 不再用 RakNet，必须同时提供 TCP 19132 的 NetherNet HTTP 信令 + WebRTC。
        // 放在 bind 判断之外：若上次 bind 成功但 TCP 前端启动失败，重试时也能重新拉起前端。
        try {
            NetherNetManager.startFrontend(MyApplication.instance, RelayConfig.LAN_PORT)
        } catch (t: Throwable) {
            runCatching { if (relay?.isRunning == true) relay?.stop() }
            throw t
        }
    }

    /**
     * VPN 启动/切换或系统杀后台后保活：检查核心 UDP 中继与 TCP NetherNet 前端，只重建缺失的部分。
     * @return true 表示执行了恢复动作
     */
    fun ensureRelayAlive(): Boolean {
        loaderThread?.join()
        if (!RelayConfig.isConfigured()) {
            logInfo("relay watchdog: upstream not configured, skip")
            return false
        }
        val coreAlive = relay?.isRunning == true
        val frontAlive = NetherNetManager.isFrontendRunning()
        if (coreAlive && frontAlive) return false
        logInfo("relay watchdog: core=$coreAlive netherNetFrontend=$frontAlive, restoring local relay")
        try {
            if (!coreAlive) {
                if (relay != null) {
                    runCatching { relay?.stop() }
                    relay = null
                }
                relay = constructRelay()
                updateReliability()
                updateNetworkOptimization()
                relay!!.bind(InetSocketAddress("0.0.0.0", RelayConfig.LAN_PORT))
                logInfo("LAN relay restored (port ${RelayConfig.LAN_PORT})")
            } else {
                updateReliability()
                updateNetworkOptimization()
            }
            NetherNetManager.ensureFrontend(MyApplication.instance, RelayConfig.LAN_PORT)
            logInfo("relay watchdog: restore done (core=${relay?.isRunning == true}, netherNetFrontend=${NetherNetManager.isFrontendRunning()})")
            return true
        } catch (t: Throwable) {
            logError("relay watchdog restore failed", t)
            return false
        }
    }

    fun stopRelay() {
        try {
            relay?.let {
                if (it.isRunning) it.stop()
            }
        } catch (t: Throwable) {
            logError("stop relay", t)
        } finally {
            runCatching { NetherNetManager.stop() }.onFailure { logError("stop NetherNet frontend", it) }
            relay = null
        }
    }
}
