package dev.sora.protohax.nethernet

import android.content.Context
import dev.sora.protohax.MyApplication
import dev.sora.protohax.relay.RelayConfig
import dev.sora.protohax.util.NetworkOptimizer
import dev.sora.relay.session.MinecraftRelaySession
import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import io.netty.channel.Channel
import java.io.File
import java.net.InetSocketAddress
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 本机 MC 客户端（NetherNet / 1.26.50+）→ 本机信令/WebRTC → 回环 RakNet → 中继核心。
 * 核心仍然看到普通 RakNet 客户端，因此所有登录/加密/Module/ArrayList 逻辑原样复用。
 */
class NetherNetFrontendSession(
    context: Context,
    private val corePort: Int,
    serverIdentity: NetherNetServerIdentity,
    private val onFinished: (NetherNetFrontendSession) -> Unit
) : WebRtcPeer.Callbacks {

    private val peer = WebRtcPeer(
        context = context,
        isOfferer = false,
        identity = WebRtcPeer.PeerIdentity(serverIdentity.keyPair, serverIdentity.freshToken(), "self"),
        useStun = false,
        callbacks = this
    )

    private val lock = Any()
    private var webOpen = false
    private var rakReady = false
    private val closed = AtomicBoolean(false)
    private val toRak = ArrayDeque<ByteArray>()
    private val toWeb = ArrayDeque<ByteArray>()
    private var rakStarted = false

    private val rakEndpoint = RakTunnelEndpoint(
        onReady = { onRakReady() },
        onBedrockBatch = { batch -> onRakBatch(batch) },
        onClosed = { close("core RakNet closed") }
    )

    fun answer(offerSdp: String): String {
        return peer.createAnswerForOffer(offerSdp)
    }

    private fun startRakOnce() {
        synchronized(lock) {
            if (rakStarted || closed.get()) return
            rakStarted = true
        }
        logInfo("[NetherNet] client WebRTC open, connecting core relay at 127.0.0.1:$corePort")
        RakNetTunnel.connectClient(InetSocketAddress("127.0.0.1", corePort), rakEndpoint)
    }

    override fun onOpen(peer: WebRtcPeer) {
        val queued: List<ByteArray>
        synchronized(lock) {
            webOpen = true
            queued = toWeb.toList()
            toWeb.clear()
        }
        for (batch in queued) peer.send(batch)
        startRakOnce()
    }

    override fun onMessage(peer: WebRtcPeer, payload: ByteArray) {
        var direct: ByteArray? = null
        synchronized(lock) {
            if (closed.get()) return
            if (rakReady) direct = payload else {
                if (toRak.size < 1024) toRak.add(payload) else logError("[NetherNet] frontend toRak queue overflow")
            }
        }
        direct?.let { rakEndpoint.sendBedrockBatch(it) }
    }

    private fun onRakReady() {
        val queued: List<ByteArray>
        synchronized(lock) {
            rakReady = true
            queued = toRak.toList()
            toRak.clear()
        }
        for (batch in queued) rakEndpoint.sendBedrockBatch(batch)
        logInfo("[NetherNet] frontend tunnel to core relay ready (${queued.size} queued)")
    }

    private fun onRakBatch(batch: ByteArray) {
        var sendNow = false
        synchronized(lock) {
            if (closed.get()) return
            if (webOpen) sendNow = true else if (toWeb.size < 1024) toWeb.add(batch)
        }
        if (sendNow) {
            peer.send(batch)
        }
    }

    override fun onClosed(peer: WebRtcPeer, reason: String) {
        closeInternal(reason, closePeer = false)
    }

    fun close(reason: String = "closed") {
        closeInternal(reason, closePeer = true)
    }

    private fun closeInternal(reason: String, closePeer: Boolean) {
        if (!closed.compareAndSet(false, true)) return
        logInfo("[NetherNet] frontend session closed: $reason")
        if (closePeer) runCatching { peer.close(reason) }
        runCatching { rakEndpoint.close() }
        onFinished(this)
    }
}

/** 本机 NetherNet HTTP 信令服务：TCP 19132 与核心的 RakNet UDP 19132 并存。 */
class NetherNetFrontend(
    private val context: Context,
    private val port: Int,
    private val corePort: Int
) {
    private val serverIdentity = NetherNetServerIdentity(File(context.applicationContext.filesDir, "nethernet_identity.txt"))
    private val sessions = CopyOnWriteArrayList<NetherNetFrontendSession>()
    private val http = NetherNetHttpServer(port) { _, offer ->
        logInfo("[NetherNet] incoming MC client offer (${offer.length} bytes)")
        val session = NetherNetFrontendSession(context, corePort, serverIdentity) { sessions.remove(it) }
        sessions.add(session)
        try {
            val answer = session.answer(offer)
            logInfo("[NetherNet] answer generated (${answer.length} bytes)")
            answer
        } catch (t: Throwable) {
            sessions.remove(session)
            runCatching { session.close("answer failed") }
            throw t
        }
    }

    fun start() {
        http.start()
    }

    val isRunning: Boolean
        get() = http.isRunning

    fun stop() {
        runCatching { http.stop() }
        sessions.toList().forEach { runCatching { it.close("relay stopped") } }
        sessions.clear()
    }
}

/**
 * 上游 NetherNet 桥：
 * 中继核心以为自己在连一个普通 RakNet 上游（实际是 127.0.0.1 随机端口的本地接入点），
 * 这里把 RakMessage 的 0xfe 帧头剥掉后经 WebRTC 数据通道发给真正的 NetherNet 服务器，再反向转发回来。
 */
class NetherNetUpstreamTunnel(
    context: Context,
    private val signaling: NetherNetHttpClient.SignalingEndpoint,
    private val targetHost: String,
    private val targetPort: Int,
    private val keyPair: java.security.KeyPair?,
    private val token: String?,
    optimize: Boolean,
    private val onClosed: (NetherNetUpstreamTunnel) -> Unit
) : WebRtcPeer.Callbacks {

    private val networkId = Random().nextLong().toULong().toString()
    private val identity: WebRtcPeer.PeerIdentity? = if (keyPair != null && token != null) {
        WebRtcPeer.PeerIdentity(keyPair, token, "https://authorization.franchise.minecraft-services.net")
    } else {
        null
    }
    private val peer: WebRtcPeer = WebRtcPeer(
        context = context,
        isOfferer = true,
        identity = identity,
        useStun = optimize,
        callbacks = this
    )

    private val lock = Any()
    private var webOpen = false
    private var rakReady = false
    private val closed = AtomicBoolean(false)
    private val toRak = ArrayDeque<ByteArray>()
    private val toWeb = ArrayDeque<ByteArray>()
    private var serverChannel: Channel? = null
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "NetherNetUpstream").apply { isDaemon = true }
    }

    private val rakEndpoint = RakTunnelEndpoint(
        onReady = { onRakReady() },
        onBedrockBatch = { batch -> onCoreBatch(batch) },
        onClosed = { close("core RakNet client closed") }
    )

    /** 绑定本地接入点并异步发起 WebRTC 握；返回给核心连接的本机地址。 */
    fun start(): InetSocketAddress {
        val future = RakNetTunnel.startLocalServer(rakEndpoint)
        val channel = future.syncUninterruptibly().channel()
        serverChannel = channel
        val port = (channel.localAddress() as InetSocketAddress).port
        logInfo("[NetherNet] upstream tunnel listening 127.0.0.1:$port -> $targetHost:$targetPort (${signaling.baseUrl})")
        worker.execute { establishWebRtc() }
        return InetSocketAddress("127.0.0.1", port)
    }

    private fun establishWebRtc() {
        try {
            val offer = peer.createLocalOffer()
            logInfo("[NetherNet] sending offer to ${signaling.baseUrl}/v1/join/$networkId (identity=${identity != null})")
            val answer = NetherNetHttpClient.requestAnswer(signaling, networkId, offer)
            logInfo("[NetherNet] upstream answer received (${answer.length} bytes)")
            peer.setRemoteAnswer(answer)
        } catch (t: Throwable) {
            logError("[NetherNet] upstream WebRTC negotiation failed", t)
            close("WebRTC negotiate failed: ${t.message ?: t}")
        }
    }

    override fun onOpen(peer: WebRtcPeer) {
        val queued: List<ByteArray>
        synchronized(lock) {
            webOpen = true
            queued = toWeb.toList()
            toWeb.clear()
        }
        logInfo("[NetherNet] upstream WebRTC channel open, flushing ${queued.size} queued batch(es)")
        for (batch in queued) peer.send(batch)
    }

    override fun onMessage(peer: WebRtcPeer, payload: ByteArray) {
        var sendNow: ByteArray? = null
        synchronized(lock) {
            if (closed.get()) return
            if (rakReady) sendNow = payload else if (toRak.size < 1024) toRak.add(payload)
        }
        sendNow?.let { rakEndpoint.sendBedrockBatch(it) }
    }

    private fun onRakReady() {
        val queued: List<ByteArray>
        synchronized(lock) {
            rakReady = true
            queued = toRak.toList()
            toRak.clear()
        }
        for (batch in queued) rakEndpoint.sendBedrockBatch(batch)
        logInfo("[NetherNet] core relay connected to upstream tunnel (${queued.size} queued)")
        // 若核心连接比 WebRTC 打开早，RequestNetworkSettings 已进 toWeb，等 onOpen 统一 flush。
    }

    private fun onCoreBatch(batch: ByteArray) {
        var sendNow = false
        synchronized(lock) {
            if (closed.get()) return
            if (webOpen) sendNow = true else if (toWeb.size < 1024) toWeb.add(batch)
        }
        if (sendNow) peer.send(batch)
    }

    override fun onClosed(peer: WebRtcPeer, reason: String) {
        closeInternal(reason, closePeer = false)
    }

    fun close(reason: String = "closed") {
        closeInternal(reason, closePeer = true)
    }

    private fun closeInternal(reason: String, closePeer: Boolean) {
        if (!closed.compareAndSet(false, true)) return
        logInfo("[NetherNet] upstream tunnel closed: $reason")
        if (closePeer) runCatching { peer.close(reason) }
        runCatching { rakEndpoint.close() }
        runCatching { serverChannel?.close() }
        runCatching { worker.shutdownNow() }
        onClosed(this)
    }
}

/** 全局 NetherNet 生命周期与上游隧道选择。 */
object NetherNetManager {
    @Volatile
    private var frontend: NetherNetFrontend? = null
    private val upstreamTunnels = CopyOnWriteArrayList<NetherNetUpstreamTunnel>()

    fun startFrontend(context: Context, port: Int = RelayConfig.LAN_PORT) {
        synchronized(this) {
            if (frontend?.isRunning == true) return
            // 旧实例若处于半死状态（accept 线程退出/端口被重置），先干净关闭再重新绑定
            if (frontend != null) {
                logInfo("[NetherNet] frontend not running, restarting on TCP $port")
                runCatching { frontend?.stop() }
                frontend = null
            }
            val created = NetherNetFrontend(context, port, port)
            try {
                created.start()
                frontend = created
                logInfo("[NetherNet] frontend started on TCP $port")
            } catch (t: Throwable) {
                logError("[NetherNet] frontend start failed on TCP $port", t)
                throw t
            }
        }
    }

    /** 网络切换/VPN 启动后调用：只在前端未存活时重建，避免打断正常会话。 */
    fun ensureFrontend(context: Context, port: Int = RelayConfig.LAN_PORT): Boolean {
        synchronized(this) {
            if (frontend?.isRunning == true) return false
            startFrontend(context, port)
            return true
        }
    }

    fun isFrontendRunning(): Boolean = frontend?.isRunning == true

    fun stop() {
        synchronized(this) {
            runCatching { frontend?.stop() }
            frontend = null
        }
        upstreamTunnels.toList().forEach { runCatching { it.close("relay stopped") } }
        upstreamTunnels.clear()
    }

    /**
     * 核心在收到本地 LoginPacket 后调用（RakRelay 线程）：
     * 1) 先探测上游是否支持 NetherNet（GET /v1/join，https→http）；
     * 2) 支持则建立本地 RakNet 接入点并开始 WebRTC offer，返回本地地址让核心连接；
     * 3) 不支持则返回 null，核心沿用原有直接 RakNet 连接（兼容 1.26.50 之前的服务器）。
     */
    fun prepareUpstreamBridge(session: MinecraftRelaySession, upstream: InetSocketAddress): InetSocketAddress? {
        val host = upstream.hostString
        val port = upstream.port
        val endpoint = try {
            NetherNetHttpClient.discover(host, port)
        } catch (t: Throwable) {
            logError("[NetherNet] probe upstream $host:$port failed", t)
            null
        }
        if (endpoint == null) {
            logInfo("[NetherNet] upstream $host:$port does not answer NetherNet signaling, using direct RakNet")
            return null
        }
        val keyPair = session.netherNetKeyPair
        val token = session.netherNetToken
        logInfo("[NetherNet] upstream $host:$port supports NetherNet; identity=${if (keyPair != null && token != null) "authenticated" else "anonymous"}")
        val tunnel = NetherNetUpstreamTunnel(
            context = MyApplication.instance,
            signaling = endpoint,
            targetHost = host,
            targetPort = port,
            keyPair = keyPair,
            token = token,
            optimize = NetworkOptimizer.isEnabled(MyApplication.instance),
            onClosed = { upstreamTunnels.remove(it) }
        )
        return try {
            val localAddress = tunnel.start()
            upstreamTunnels.add(tunnel)
            localAddress
        } catch (t: Throwable) {
            logError("[NetherNet] failed to create upstream tunnel", t)
            runCatching { tunnel.close("start failed") }
            null
        }
    }
}