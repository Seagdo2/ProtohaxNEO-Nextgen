package dev.sora.protohax.nethernet

import android.content.Context
import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.KeyPair
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 一条 NetherNet WebRTC 数据通道连接：
 * - 服务端（answerer）：接收 MC 客户端 offer，回带 a=identity 的 answer；
 * - 客户端（offerer）：创建 ReliableDataChannel / UnreliableDataChannel 并向远端服务器发 offer。
 *
 * 数据帧格式按官方 NetherNet：每片首字节为“剩余分片数”，单分片最多 10000 字节。
 * 载荷是无 RakNet 0xfe 头的 Bedrock batch（压缩格式与 RakNet 完全一致）。
 */
class WebRtcPeer(
    context: Context,
    private val isOfferer: Boolean,
    private val identity: PeerIdentity? = null,
    private val useStun: Boolean = false,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onOpen(peer: WebRtcPeer)
        fun onMessage(peer: WebRtcPeer, payload: ByteArray)
        fun onClosed(peer: WebRtcPeer, reason: String)
    }

    data class PeerIdentity(
        val keyPair: KeyPair,
        val token: String,
        val domain: String = "self"
    )

    companion object {
        const val CHANNEL_RELIABLE = "ReliableDataChannel"
        const val CHANNEL_UNRELIABLE = "UnreliableDataChannel"
        private const val MAX_FRAGMENT = 10_000

    }

    @Volatile
    private var pc: PeerConnection? = null
    @Volatile
    private var reliableChannel: DataChannel? = null
    @Volatile
    private var unreliableChannel: DataChannel? = null

    private val sendLock = Any()
    private var reliableOpen = false
    private val pendingOutgoing = ArrayDeque<ByteArray>()
    private var pendingBytes = 0
    private val openNotified = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private var closeNotified = AtomicBoolean(false)

    private val reassemblyLock = Any()
    private var promisedSegments = 0
    private var reassemblyBuffer = ByteArrayOutputStream()

    @Volatile
    private var iceGatheringLatch = CountDownLatch(1)

    init {
        val configuration = WebRtcCore.createConfiguration(useStun)
        val created = try {
            WebRtcCore.getFactory(context).createPeerConnection(configuration, object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState) {}
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                    logInfo("[NetherNet] ICE state=$state")
                    if (state == PeerConnection.IceConnectionState.FAILED || state == PeerConnection.IceConnectionState.CLOSED) {
                        close("ICE $state")
                    }
                }

                override fun onStandardizedIceConnectionChange(newState: PeerConnection.IceConnectionState) {}
                override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                    logInfo("[NetherNet] PC state=$newState")
                    if (newState == PeerConnection.PeerConnectionState.FAILED || newState == PeerConnection.PeerConnectionState.CLOSED) {
                        close("PC $newState")
                    }
                }

                override fun onIceConnectionReceivingChange(receiving: Boolean) {}
                override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState) {
                    if (newState == PeerConnection.IceGatheringState.COMPLETE) {
                        iceGatheringLatch.countDown()
                    }
                }

                override fun onIceCandidate(candidate: IceCandidate) {}
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
                override fun onAddStream(stream: MediaStream) {}
                override fun onRemoveStream(stream: MediaStream) {}
                override fun onDataChannel(channel: DataChannel) {
                    attachDataChannel(channel)
                }

                override fun onRenegotiationNeeded() {}
                override fun onAddTrack(receiver: RtpReceiver, mediaStreams: Array<out MediaStream>) {}
                override fun onRemoveTrack(receiver: RtpReceiver) {}
                override fun onTrack(transceiver: RtpTransceiver) {}
            })
        } catch (t: Throwable) {
            logError("create PeerConnection", t)
            throw t
        } ?: throw IllegalStateException("WebRTC createPeerConnection returned null")
        pc = created

        if (isOfferer) {
            // 客户端侧主动创建两条数据通道（与 Minecraft 客户端行为一致）
            val relInit = DataChannel.Init().apply {
                ordered = true
                negotiated = false
                protocol = ""
            }
            reliableChannel = created.createDataChannel(CHANNEL_RELIABLE, relInit)?.also { attachDataChannel(it) }
            val unrelInit = DataChannel.Init().apply {
                ordered = false
                maxRetransmits = 0
                negotiated = false
                protocol = ""
            }
            unreliableChannel = created.createDataChannel(CHANNEL_UNRELIABLE, unrelInit)?.also { attachDataChannel(it) }
        }
    }

    private fun attachDataChannel(channel: DataChannel) {
        val label = channel.label()
        logInfo("[NetherNet] data channel added: $label")
        if (label == CHANNEL_RELIABLE) {
            synchronized(sendLock) { reliableChannel = channel }
        } else if (label == CHANNEL_UNRELIABLE) {
            unreliableChannel = channel
        } else {
            logInfo("[NetherNet] ignoring unexpected data channel $label")
            return
        }
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                logInfo("[NetherNet] channel $label state=${channel.state()}")
                if (label == CHANNEL_RELIABLE) {
                    when (channel.state()) {
                        DataChannel.State.OPEN -> markReliableOpen(channel)
                        DataChannel.State.CLOSED, DataChannel.State.CLOSING -> close("reliable channel closed")
                        else -> {}
                    }
                } else if (label == CHANNEL_UNRELIABLE && channel.state() == DataChannel.State.CLOSED) {
                    close("unreliable channel closed")
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                if (label != CHANNEL_RELIABLE) return
                if (!buffer.binary) {
                    logInfo("[NetherNet] ignoring text message on reliable channel")
                    return
                }
                val data = buffer.data
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                handleIncomingFrame(bytes)
            }
        })
        if (channel.state() == DataChannel.State.OPEN) {
            if (label == CHANNEL_RELIABLE) markReliableOpen(channel)
        }
    }

    private fun markReliableOpen(channel: DataChannel) {
        val queued: List<ByteArray>
        synchronized(sendLock) {
            if (reliableOpen && reliableChannel === channel) return
            reliableChannel = channel
            reliableOpen = true
            queued = pendingOutgoing.toList()
            pendingOutgoing.clear()
            pendingBytes = 0
        }
        if (openNotified.compareAndSet(false, true)) {
            logInfo("[NetherNet] reliable channel OPEN")
            try {
                callbacks.onOpen(this)
            } catch (t: Throwable) {
                logError("NetherNet onOpen callback", t)
            }
        }
        for (message in queued) {
            val ch = synchronized(sendLock) { reliableChannel } ?: continue
            sendFrames(message, ch)
        }
    }

    /** 生成 offer 并等待 ICE 收集完成（HTTP 信令不支持 trickle），返回带 identity 的 SDP。 */
    fun createLocalOffer(timeoutMs: Long = 20_000): String {
        val connection = pc ?: throw IllegalStateException("peer closed")
        val offer = awaitSdp { observer, constraints -> connection.createOffer(observer, constraints) }
        setLocalDescriptionBlocking(connection, offer)
        val sdp = waitGatheringAndGetLocalDescription(connection, offer.description, timeoutMs)
        return attachIdentityIfNeeded(sdp)
    }

    /** 接收远端 offer，生成带 identity 的 answer（等待 ICE 收集完成）。 */
    fun createAnswerForOffer(offerSdp: String, timeoutMs: Long = 25_000): String {
        val connection = pc ?: throw IllegalStateException("peer closed")
        setRemoteDescriptionBlocking(connection, SessionDescription(SessionDescription.Type.OFFER, offerSdp))
        val answer = awaitSdp { observer, constraints -> connection.createAnswer(observer, constraints) }
        setLocalDescriptionBlocking(connection, answer)
        val sdp = waitGatheringAndGetLocalDescription(connection, answer.description, timeoutMs)
        return attachIdentityIfNeeded(sdp)
    }

    fun setRemoteAnswer(answerSdp: String) {
        val connection = pc ?: throw IllegalStateException("peer closed")
        setRemoteDescriptionBlocking(connection, SessionDescription(SessionDescription.Type.ANSWER, answerSdp))
    }

    private fun attachIdentityIfNeeded(sdp: String): String {
        val id = identity ?: return sdp
        val value = NetherNetCrypto.buildIdentityAttribute(sdp, id.keyPair.private, id.token, id.domain)
        return NetherNetCrypto.attachIdentity(sdp, value)
    }

    private fun awaitSdp(call: (SdpObserver, MediaConstraints) -> Unit): SessionDescription {
        val latch = CountDownLatch(1)
        var result: SessionDescription? = null
        var error: String? = null
        var finished = false
        val observer = object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) {
                synchronized(this) {
                    if (finished) return
                    finished = true
                    result = desc
                }
                latch.countDown()
            }

            override fun onSetSuccess() {}

            override fun onCreateFailure(msg: String?) {
                synchronized(this) {
                    if (finished) return
                    finished = true
                    error = msg ?: "unknown error"
                }
                latch.countDown()
            }

            override fun onSetFailure(msg: String?) {}
        }
        call(observer, MediaConstraints())
        if (!latch.await(8, TimeUnit.SECONDS)) {
            throw IllegalStateException("WebRTC create offer/answer timeout")
        }
        error?.let { throw IllegalStateException("WebRTC create offer/answer failed: $it") }
        return result ?: throw IllegalStateException("WebRTC returned null description")
    }

    private fun setLocalDescriptionBlocking(connection: PeerConnection, description: SessionDescription) {
        val latch = CountDownLatch(1)
        var error: String? = null
        connection.setLocalDescription(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) {}
            override fun onSetSuccess() {
                latch.countDown()
            }

            override fun onCreateFailure(msg: String?) {}
            override fun onSetFailure(msg: String?) {
                error = msg ?: "unknown error"
                latch.countDown()
            }
        }, description)
        if (!latch.await(5, TimeUnit.SECONDS)) throw IllegalStateException("WebRTC setLocalDescription timeout")
        error?.let { throw IllegalStateException("WebRTC setLocalDescription failed: $it") }
    }

    private fun setRemoteDescriptionBlocking(connection: PeerConnection, description: SessionDescription) {
        val latch = CountDownLatch(1)
        var error: String? = null
        connection.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) {}
            override fun onSetSuccess() {
                latch.countDown()
            }

            override fun onCreateFailure(msg: String?) {}
            override fun onSetFailure(msg: String?) {
                error = msg ?: "unknown error"
                latch.countDown()
            }
        }, description)
        if (!latch.await(5, TimeUnit.SECONDS)) throw IllegalStateException("WebRTC setRemoteDescription timeout")
        error?.let { throw IllegalStateException("WebRTC setRemoteDescription failed: $it") }
    }

    private fun waitGatheringAndGetLocalDescription(connection: PeerConnection, fallback: String, timeoutMs: Long): String {
        iceGatheringLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return connection.localDescription?.description ?: fallback
    }

    private fun handleIncomingFrame(frame: ByteArray) {
        if (frame.isEmpty()) {
            logError("[NetherNet] empty WebRTC frame")
            return
        }
        var complete: ByteArray? = null
        synchronized(reassemblyLock) {
            val segments = frame[0].toInt() and 0xff
            val payload = frame.copyOfRange(1, frame.size)
            if (promisedSegments > 0 && promisedSegments - 1 != segments) {
                logError("[NetherNet] invalid promised segments: expected ${promisedSegments - 1}, got $segments")
                close("invalid segmentation")
                return
            }
            promisedSegments = segments
            reassemblyBuffer.write(payload)
            if (promisedSegments == 0) {
                complete = reassemblyBuffer.toByteArray()
                reassemblyBuffer = ByteArrayOutputStream()
            }
        }
        val data = complete ?: return
        try {
            callbacks.onMessage(this, data)
        } catch (t: Throwable) {
            logError("NetherNet onMessage callback", t)
        }
    }

    private fun sendFrames(payload: ByteArray, channel: DataChannel) {
        if (channel.state() != DataChannel.State.OPEN) return
        val totalSegments = (payload.size + MAX_FRAGMENT - 1) / MAX_FRAGMENT
        if (totalSegments == 0) return
        if (totalSegments > 255) {
            logError("[NetherNet] payload too large for 255 segments: ${payload.size} bytes")
            close("payload too large")
            return
        }
        var offset = 0
        var remaining = totalSegments
        while (offset < payload.size) {
            if (closed.get() || channel.state() != DataChannel.State.OPEN) return
            remaining--
            val end = minOf(offset + MAX_FRAGMENT, payload.size)
            val length = end - offset
            val frame = ByteArray(length + 1)
            frame[0] = remaining.toByte()
            System.arraycopy(payload, offset, frame, 1, length)
            // 开服/传送等大突发时 libwebrtc 的 SCTP 发送缓冲可能暂满，send() 会返回 false；
            // 这不是连接坏了，必须等待 onBufferedAmountChange 把它排空后重发，直接关闭会导致进服第一波数据丢失。
            var retries = 0
            while (true) {
                val ok = try {
                    channel.send(DataChannel.Buffer(ByteBuffer.wrap(frame), true))
                } catch (t: Throwable) {
                    logError("NetherNet send", t)
                    false
                }
                if (ok) break
                if (closed.get() || channel.state() != DataChannel.State.OPEN) return
                retries++
                if (retries == 1 || retries % 200 == 0) {
                    logInfo("[NetherNet] send backpressure (buffered=${channel.bufferedAmount()}, retry=$retries)")
                }
                if (retries >= 2000) {
                    logError("[NetherNet] DataChannel send stalled for 10s (buffered=${channel.bufferedAmount()})")
                    close("send stalled")
                    return
                }
                try {
                    Thread.sleep(5)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
            offset = end
        }
    }

    fun send(payload: ByteArray) {
        if (closed.get()) return
        var channelToUse: DataChannel? = null
        synchronized(sendLock) {
            val channel = reliableChannel
            if (reliableOpen && channel != null && channel.state() == DataChannel.State.OPEN) {
                channelToUse = channel
            } else {
                // 未打开前缓存（最多 512 条 / 8MB，防止内存暴涨）
                if (pendingOutgoing.size < 512 && pendingBytes + payload.size < 8 * 1024 * 1024) {
                    pendingOutgoing.add(payload.copyOf())
                    pendingBytes += payload.size
                } else {
                    logError("[NetherNet] send queue overflow, dropping ${payload.size} bytes")
                }
                return
            }
        }
        channelToUse?.let { sendFrames(payload, it) }
    }

    fun close(reason: String = "closed") {
        if (!closed.compareAndSet(false, true)) return
        try {
            synchronized(sendLock) { reliableOpen = false }
            runCatching { reliableChannel?.unregisterObserver() }
            runCatching { unreliableChannel?.unregisterObserver() }
            runCatching { reliableChannel?.close() }
            runCatching { unreliableChannel?.close() }
            runCatching { reliableChannel?.dispose() }
            runCatching { unreliableChannel?.dispose() }
            reliableChannel = null
            unreliableChannel = null
            runCatching { pc?.close() }
            runCatching { pc?.dispose() }
            pc = null
            iceGatheringLatch.countDown()
            if (closeNotified.compareAndSet(false, true)) {
                callbacks.onClosed(this, reason)
            }
        } catch (t: Throwable) {
            logError("NetherNet close", t)
        }
    }

    val isClosed: Boolean get() = closed.get()
}