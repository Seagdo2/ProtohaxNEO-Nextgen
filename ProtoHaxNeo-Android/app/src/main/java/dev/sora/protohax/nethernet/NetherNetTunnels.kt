package dev.sora.protohax.nethernet

import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import io.netty.bootstrap.Bootstrap
import io.netty.bootstrap.ServerBootstrap
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInitializer
import io.netty.channel.EventLoopGroup
import io.netty.channel.SimpleChannelInboundHandler
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.channel.socket.nio.NioDatagramChannel
import io.netty.util.concurrent.DefaultThreadFactory
import org.cloudburstmc.netty.channel.raknet.RakChannelFactory
import org.cloudburstmc.netty.channel.raknet.RakReliability
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption
import org.cloudburstmc.netty.channel.raknet.packet.RakMessage
import java.net.InetSocketAddress
import java.util.Random

/**
 * 低层 RakNet 隧道端点：
 * - 中继核心与本地 NetherNet 前端之间、以及中继核心与本地 NetherNet 上游桥之间
 *   都通过 127.0.0.1 的 RakNet 回环连接传递 Bedrock batch；
 * - 这里从 RakMessage 中剥离/补回 RakNet 的 0xfe 帧头，只把无头 Bedrock batch 交给 WebRTC。
 */
class RakTunnelEndpoint(
    private val onReady: () -> Unit,
    private val onBedrockBatch: (ByteArray) -> Unit,
    private val onClosed: () -> Unit
) {
    @Volatile
    private var channel: Channel? = null
    @Volatile
    private var readyNotified = false
    @Volatile
    private var closedNotified = false

    internal fun attach(channel: Channel, notifyOnActive: Boolean = true) {
        this.channel = channel
        channel.pipeline().addLast("nethernet-tunnel", object : SimpleChannelInboundHandler<RakMessage>() {
            override fun channelActive(ctx: ChannelHandlerContext) {
                if (notifyOnActive) markReady()
            }

            override fun channelRead0(ctx: ChannelHandlerContext, msg: RakMessage) {
                val content = msg.content()
                val bytes = ByteArray(content.readableBytes())
                content.getBytes(content.readerIndex(), bytes)
                if (bytes.isEmpty()) return
                val batch = if (bytes[0] == 0xfe.toByte()) {
                    bytes.copyOfRange(1, bytes.size)
                } else {
                    // 理论上 RakNet Bedrock 帧必带 0xfe；遇到异常包直接透传避免静默丢包
                    bytes
                }
                try {
                    onBedrockBatch(batch)
                } catch (t: Throwable) {
                    logError("Rak tunnel onBatch", t)
                }
            }

            override fun channelInactive(ctx: ChannelHandlerContext) {
                notifyClosed()
            }

            override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
                logError("[NetherNet] RakNet tunnel error", cause)
                notifyClosed()
            }
        })
        channel.closeFuture().addListener { notifyClosed() }
        if (notifyOnActive && channel.isActive) markReady()
    }

    /** 由 RakNet 握手完成/connectFuture 成功事件触发，避免在客户端 UDP channelActive 时就提前放行数据。 */
    internal fun markReady() {
        if (readyNotified) return
        readyNotified = true
        logInfo("[NetherNet] RakNet tunnel ready")
        try {
            onReady()
        } catch (t: Throwable) {
            logError("Rak tunnel onReady", t)
        }
    }

    private fun notifyClosed() {
        if (closedNotified) return
        closedNotified = true
        try {
            onClosed()
        } catch (t: Throwable) {
            logError("Rak tunnel onClosed", t)
        }
    }

    fun sendBedrockBatch(batch: ByteArray) {
        val ch = channel ?: return
        if (!ch.isActive) return
        val frame = ByteArray(batch.size + 1)
        frame[0] = 0xfe.toByte()
        System.arraycopy(batch, 0, frame, 1, batch.size)
        ch.writeAndFlush(RakMessage(Unpooled.wrappedBuffer(frame), RakReliability.RELIABLE_ORDERED))
    }

    fun close() {
        val ch = channel
        if (ch != null) {
            runCatching { ch.close() }
        } else {
            notifyClosed()
        }
    }
}

object RakNetTunnel {
    private val group: EventLoopGroup by lazy {
        NioEventLoopGroup(2, DefaultThreadFactory("NetherNetBridge", true, Thread.MAX_PRIORITY))
    }

    fun connectClient(remote: InetSocketAddress, endpoint: RakTunnelEndpoint): ChannelFuture {
        val clientGuid = Random().nextLong()
        val bootstrap = Bootstrap()
            .group(group)
            .channelFactory(RakChannelFactory.client(NioDatagramChannel::class.java))
            .option(RakChannelOption.RAK_PROTOCOL_VERSION, 11)
            .option(RakChannelOption.RAK_GUID, clientGuid)
            .option(RakChannelOption.RAK_REMOTE_GUID, clientGuid)
            .option(RakChannelOption.RAK_CONNECT_TIMEOUT, 15_000L)
            .handler(object : ChannelInitializer<Channel>() {
                override fun initChannel(ch: Channel) {
                    endpoint.attach(ch, notifyOnActive = false)
                }
            })
        val future = bootstrap.connect(remote)
        future.addListener { f ->
            if (f.isSuccess) {
                endpoint.markReady()
            } else {
                logError("[NetherNet] RakNet tunnel client connect failed: $remote", f.cause())
                endpoint.close()
            }
        }
        return future
    }

    /**
     * 为每个上游会话创建一个仅监听 127.0.0.1 随机 UDP 端口的 RakNet 接入点，
     * 中继核心作为 RakNet 客户端连接进来；核心收到的 RakMessage 再经 NetherNet 发往真正上游。
     */
    fun startLocalServer(endpoint: RakTunnelEndpoint): ChannelFuture {
        val bootstrap = ServerBootstrap()
            .group(group)
            .channelFactory(RakChannelFactory.server(NioDatagramChannel::class.java))
            .option(RakChannelOption.RAK_GUID, Random().nextLong())
            .childHandler(object : ChannelInitializer<Channel>() {
                override fun initChannel(ch: Channel) {
                    endpoint.attach(ch)
                }
            })
        val future = bootstrap.bind(InetSocketAddress("127.0.0.1", 0))
        future.addListener { f ->
            if (!f.isSuccess) {
                logError("[NetherNet] create local RakNet tunnel failed", f.cause())
            }
        }
        return future
    }
}