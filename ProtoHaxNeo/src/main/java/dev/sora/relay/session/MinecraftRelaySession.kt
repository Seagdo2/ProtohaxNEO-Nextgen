package dev.sora.relay.session

import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import io.netty.util.ReferenceCountUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.cloudburstmc.protocol.bedrock.BedrockClientSession
import org.cloudburstmc.protocol.bedrock.BedrockPeer
import org.cloudburstmc.protocol.bedrock.BedrockServerSession
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.DisconnectPacket
import java.net.InetSocketAddress
import java.security.KeyPair
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 局域网中继会话。
 *
 * 按 LuminaRelaySession 的方式把上游连接延迟到收到本地客户端 LoginPacket 之后：
 * 本地 RakNet/NetworkSettings 握手立刻完成，登录包先保存在登录监听器里，等上游
 * NetworkSettingsPacket 到达并完成压缩协商后才把登录包发给上游。这样国际服上游
 * 握手再慢也不会卡住本地客户端的 RakNet 握手（旧实现是在 createSession0 里同步
 * 连接上游，导致本地客户端直接超时无法加入）。
 */
class MinecraftRelaySession(
    peer: BedrockPeer,
    subClientId: Int,
    threadPriority: Int = Thread.NORM_PRIORITY
) : BedrockServerSession(peer, subClientId) {

    /** 由 MinecraftRelay 在创建会话时填入（可以是未解析的域名地址） */
    var upstreamAddress: InetSocketAddress? = null

    /** MinecraftRelay 注入的上游连接函数 */
    var upstreamConnector: ((MinecraftRelaySession) -> Unit)? = null

    /** 本次登录使用的 P-384 密钥对；模块（如 DeviceSpoof）重签 clientJwt 时必须复用它，不能另生成新密钥 */
    @Volatile
    var loginKeyPair: KeyPair? = null

    /** NetherNet 上游连接所需的身份（由登录监听器在准备 LoginPacket 时写入） */
    @Volatile
    var netherNetKeyPair: KeyPair? = null

    /** 由微软服务签发的 multiplayer token；离线模式为自签名 token；null 表示匿名 */
    @Volatile
    var netherNetToken: String? = null

    /** 上游本次是否通过 NetherNet WebRTC 隧道连接（决定 LoginPacket 使用 TokenPayload 还是传统链） */
    @Volatile
    var upstreamViaNetherNet: Boolean = false

    /** 会话彻底关闭时通知 MinecraftRelay 做清理 */
    var onClosed: (() -> Unit)? = null

    private val closed = AtomicBoolean(false)
    val isClosed: Boolean
        get() = closed.get()

    private val upstreamStarted = AtomicBoolean(false)

    var client: MinecraftRelayClientSession? = null
        set(value) {
            value?.let { c ->
                c.codec = codec
                val serverHelper = this@MinecraftRelaySession.peer.codecHelper
                c.peer.codecHelper.apply {
                    blockDefinitions = serverHelper.blockDefinitions
                    itemDefinitions = serverHelper.itemDefinitions
                    cameraPresetDefinitions = serverHelper.cameraPresetDefinitions
                    encodingSettings = serverHelper.encodingSettings
                }
                while (true) {
                    val queued = queuedPackets.poll() ?: break
                    if (queued.immediate) {
                        c.sendPacketImmediately(queued.packet)
                    } else {
                        c.sendPacket(queued.packet)
                    }
                }
            }
            field = value
        }

    private data class QueuedPacket(val packet: BedrockPacket, val immediate: Boolean)
    private val queuedPackets = ConcurrentLinkedQueue<QueuedPacket>()

    val listeners = mutableListOf<MinecraftRelayPacketListener>()

    private val relayExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "RakRelay").apply {
            isDaemon = true
            priority = threadPriority
        }
    }

    private val scope = CoroutineScope(relayExecutor.asCoroutineDispatcher() + SupervisorJob())

    init {
        packetHandler = SessionCloseHandler { reason ->
            handleDisconnect("client", reason)
        }
    }

    private fun handleDisconnect(source: String, reason: String) {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        logInfo("$source disconnect: $reason")
        try {
            if (source == "client") {
                client?.disconnect()
            } else {
                this@MinecraftRelaySession.disconnect()
            }
        } catch (_: Throwable) {
        }
        try {
            scope.cancel()
        } catch (_: Throwable) {
        }
        try {
            relayExecutor.shutdown()
        } catch (_: Throwable) {
        }
        listeners.forEach { l ->
            try {
                l.onDisconnect(true, reason)
            } catch (t: Throwable) {
                logError("disconnect handle", t)
            }
        }
        try {
            onClosed?.invoke()
        } catch (t: Throwable) {
            logError("session close callback", t)
        }
    }

    /** 供外部（例如中继停止）主动关闭整个会话 */
    fun closeFromRelay() {
        handleDisconnect("relay", "relay stopped")
    }

    override fun onPacket(wrapper: BedrockPacketWrapper) {
        if (closed.get()) {
            return
        }
        val packet = wrapper.packet
        ReferenceCountUtil.retain(packet)

        runCatching {
            scope.launch {
                try {
                    for (l in listeners) {
                        val keep = try {
                            l.onPacketOutbound(packet)
                        } catch (t: Throwable) {
                            logError("packet outbound", t)
                            true
                        }
                        if (!keep) {
                            return@launch
                        }
                    }
                    outboundPacket(packet)
                } catch (t: Throwable) {
                    logError("packet outbound", t)
                }
            }
        }.onFailure { logError("schedule packet outbound", it) }
    }

    override fun setCodec(codec: BedrockCodec) {
        super.setCodec(codec)
        client?.let { c ->
            c.codec = codec
            val serverHelper = peer.codecHelper
            c.peer.codecHelper.apply {
                blockDefinitions = serverHelper.blockDefinitions
                itemDefinitions = serverHelper.itemDefinitions
                cameraPresetDefinitions = serverHelper.cameraPresetDefinitions
                encodingSettings = serverHelper.encodingSettings
            }
        }
    }

    /** 只在收到 LoginPacket 时连接一次上游（Lumina 的按需连接方式） */
    fun connectUpstreamOnce() {
        if (!upstreamStarted.compareAndSet(false, true)) {
            return
        }
        val connector = upstreamConnector
        if (connector == null) {
            upstreamStarted.set(false)
            throw IllegalStateException("upstream connector is not initialized")
        }
        try {
            connector.invoke(this)
        } catch (t: Throwable) {
            upstreamStarted.set(false)
            throw t
        }
    }

    fun outboundPacket(packet: BedrockPacket) {
        val c = client
        if (c != null) {
            c.sendPacket(packet)
        } else {
            queuedPackets.offer(QueuedPacket(packet, false))
        }
    }

    /** 立即发给上游（绕过批量队列），用于 RequestNetworkSettings / Login / 握手包 */
    fun outboundPacketImmediately(packet: BedrockPacket) {
        val c = client
        if (c != null) {
            c.sendPacketImmediately(packet)
        } else {
            queuedPackets.offer(QueuedPacket(packet, true))
        }
    }

    fun inboundPacket(packet: BedrockPacket) {
        if (!closed.get()) {
            sendPacket(packet)
        }
    }

    fun inboundPacketImmediately(packet: BedrockPacket) {
        if (!closed.get()) {
            sendPacketImmediately(packet)
        }
    }

    /** 在本地客户端对应的 Netty 事件循环上串行执行管线变更（压缩切换等）与发包，避免与写事件乱序 */
    fun runOnServerEventLoop(block: () -> Unit) {
        val eventLoop = peer.channel.eventLoop()
        if (eventLoop.inEventLoop()) {
            block()
        } else {
            val future = eventLoop.submit { block() }
            future.syncUninterruptibly()
            if (!future.isSuccess) {
                throw future.cause()
            }
        }
    }

    /** 在上游会话的 Netty 事件循环上串行执行加密/压缩切换与立即发包 */
    fun runOnClientEventLoop(block: (MinecraftRelayClientSession) -> Unit): Boolean {
        val c = client ?: return false
        val eventLoop = c.peer.channel.eventLoop()
        val task = Runnable { block(c) }
        if (eventLoop.inEventLoop()) {
            task.run()
        } else {
            val future = eventLoop.submit(task)
            future.syncUninterruptibly()
            if (!future.isSuccess) {
                throw future.cause()
            }
        }
        return true
    }

    fun sendDisconnectAndClose(message: String) {
        if (closed.get()) {
            return
        }
        val safeMessage = message.take(512)
        try {
            val packet = DisconnectPacket()
            packet.setKickMessage(safeMessage)
            inboundPacketImmediately(packet)
        } catch (t: Throwable) {
            logError("send disconnect packet", t)
        }
        runCatching {
            scope.launch {
                delay(250L)
                runCatching { disconnect(safeMessage) }
            }
        }
    }

    fun onUpstreamConnectFailed(cause: Throwable?) {
        if (cause != null) {
            logError("connect upstream failed", cause)
        } else {
            logError("connect upstream failed")
        }
        sendDisconnectAndClose("无法连接上游服务器: ${cause?.message ?: "连接超时或网络不可达"}")
    }

    inner class MinecraftRelayClientSession(peer: BedrockPeer, subClientId: Int) : BedrockClientSession(peer, subClientId) {

        init {
            packetHandler = SessionCloseHandler { reason ->
                handleDisconnect("server", reason)
            }
        }

        override fun onPacket(wrapper: BedrockPacketWrapper) {
            if (closed.get()) {
                return
            }
            val packet = wrapper.packet
            ReferenceCountUtil.retain(packet)

            runCatching {
                scope.launch {
                    try {
                        for (l in listeners) {
                            val keep = try {
                                l.onPacketInbound(packet)
                            } catch (t: Throwable) {
                                logError("packet inbound", t)
                                true
                            }
                            if (!keep) {
                                return@launch
                            }
                        }
                        inboundPacket(packet)
                    } catch (t: Throwable) {
                        logError("packet inbound", t)
                    }
                }
            }.onFailure { logError("schedule packet inbound", it) }
        }
    }
}