package dev.sora.relay

import dev.sora.relay.game.GameSession
import dev.sora.relay.session.CustomFrameIdCodec
import dev.sora.relay.session.MinecraftRelaySession
import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import io.netty.bootstrap.Bootstrap
import io.netty.bootstrap.ServerBootstrap
import io.netty.channel.Channel
import io.netty.channel.ChannelFactory
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelOption
import io.netty.channel.EventLoopGroup
import io.netty.channel.ServerChannel
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.channel.socket.nio.NioDatagramChannel
import io.netty.util.concurrent.DefaultThreadFactory
import org.cloudburstmc.netty.channel.raknet.RakChannelFactory
import org.cloudburstmc.netty.channel.raknet.RakReliability
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption
import org.cloudburstmc.netty.handler.codec.raknet.server.RakServerRateLimiter
import org.cloudburstmc.protocol.bedrock.BedrockClientSession
import org.cloudburstmc.protocol.bedrock.BedrockPeer
import org.cloudburstmc.protocol.bedrock.BedrockPong
import org.cloudburstmc.protocol.bedrock.BedrockServerSession
import org.cloudburstmc.protocol.bedrock.PacketDirection
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec
import org.cloudburstmc.protocol.bedrock.codec.v2259.Bedrock_v2259
import org.cloudburstmc.protocol.bedrock.netty.codec.FrameIdCodec
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockChannelInitializer
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.random.Random


open class MinecraftRelay(private val listener: MinecraftRelayListener,
                     val motd: BedrockPong = DEFAULT_PONG,
                     val packetCodec: BedrockCodec = Bedrock_v2259.CODEC) {

	private var channelFuture: ChannelFuture? = null
	private var eventLoopGroup: EventLoopGroup? = null
	private val sessions = CopyOnWriteArrayList<MinecraftRelaySession>()
	private val upstreamChannels = ConcurrentHashMap<MinecraftRelaySession, Channel>()

	val isRunning: Boolean
		get() = channelFuture != null

	/**
	 * affects latency
	 */
	var optionReliability = RakReliability.RELIABLE_ORDERED

	/**
	 * 网络优化开关（设置页切换后调用 setNetworkOptimization）：
	 * - 复用事件循环并使用高优先级线程
	 * - 扩大 UDP 收发缓冲区
	 * - 优先解析 IPv4 上游地址（国际服在移动网络下更稳）
	 * - 放宽上游 RakNet 连接超时
	 */
	@Volatile
	var optimizeNetwork: Boolean = false
		private set

	/**
	 * 可选的上游连接重定向钩子（供 Android 端的 NetherNet 桥接使用）。
	 * 返回非 null 时，中继的 RakNet 上游连接会被连接到该本地地址；
	 * 钩子内部负责把 Bedrock batch 转发到真正的 upstream（NetherNet WebRTC 或直连）。
	 */
	var upstreamAddressOverride: ((MinecraftRelaySession, InetSocketAddress) -> InetSocketAddress?)? = null

	fun setNetworkOptimization(enabled: Boolean) {
		optimizeNetwork = enabled
	}

	open fun channelFactory(): ChannelFactory<out ServerChannel> {
		return RakChannelFactory.server(NioDatagramChannel::class.java)
	}

	private fun createEventLoopGroup(): EventLoopGroup {
		val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
		val priority = if (optimizeNetwork) Thread.MAX_PRIORITY else Thread.NORM_PRIORITY
		return NioEventLoopGroup(threads, DefaultThreadFactory("ProtoHaxRelay", true, priority))
	}

    fun bind(address: InetSocketAddress) {
		assert(!isRunning) { "server is already running" }

        motd
            .ipv4Port(address.port)
            .ipv6Port(address.port)

		val group = createEventLoopGroup()
		eventLoopGroup = group

		val bootstrap = ServerBootstrap()
            .channelFactory(channelFactory())
            .option(RakChannelOption.RAK_ADVERTISEMENT, motd.toByteBuf())
            // 固定 GUID 会让多次启动的局域网广播互相干扰，Lumina 的做法是每次随机
            .option(RakChannelOption.RAK_GUID, Random.nextLong())
            .option(ChannelOption.SO_REUSEADDR, true)
            .group(group)
            .childHandler(BedrockRelayInitializer())
		if (optimizeNetwork) {
			bootstrap.option(ChannelOption.SO_RCVBUF, 1 shl 20)
			bootstrap.option(ChannelOption.SO_SNDBUF, 1 shl 20)
		}

        channelFuture = bootstrap.bind(address).syncUninterruptibly()
        // Lumina 局域网中继同款：去掉 RakNet 服务端限速器，避免客户端高速发包（移动/战斗）被丢包
        channelFuture!!.channel().pipeline().let { pipeline ->
            if (pipeline.get(RakServerRateLimiter.NAME) != null) {
                pipeline.remove(RakServerRateLimiter.NAME)
            }
        }
    }

	fun stop() {
		assert(isRunning) { "server is not running" }

		val future = channelFuture
		channelFuture = null
		try {
			future?.channel()?.close()?.syncUninterruptibly()
			future?.channel()?.parent()?.close()?.syncUninterruptibly()
		} catch (t: Throwable) {
			logError("close relay server", t)
		}
		sessions.toList().forEach { runCatching { it.closeFromRelay() } }
		sessions.clear()
		upstreamChannels.values.forEach { runCatching { it.close() } }
		upstreamChannels.clear()
		try {
			eventLoopGroup?.shutdownGracefully(0, 2, TimeUnit.SECONDS)
		} catch (_: Throwable) {
		}
		eventLoopGroup = null
	}

	private fun resolveUpstream(address: InetSocketAddress): InetSocketAddress {
		if (!address.isUnresolved) {
			return address
		}
		val host = address.hostString
		val resolved = InetAddress.getAllByName(host)
		if (resolved.isEmpty()) {
			throw IllegalStateException("无法解析上游服务器地址: $host")
		}
		val chosen = if (optimizeNetwork) {
			resolved.firstOrNull { it is Inet4Address } ?: resolved.first()
		} else {
			resolved.first()
		}
		if (optimizeNetwork && chosen is Inet4Address) {
			logInfo("optimized DNS: $host -> IPv4 ${chosen.hostAddress}")
		}
		return InetSocketAddress(chosen, address.port)
	}

	private fun connectUpstream(session: MinecraftRelaySession) {
		val rawAddress = session.upstreamAddress
			?: throw IllegalStateException("上游服务器地址未配置")
		val group = eventLoopGroup
			?: throw IllegalStateException("中继服务尚未启动")

		val overrideAddress = try {
			upstreamAddressOverride?.invoke(session, rawAddress)
		} catch (t: Throwable) {
			logError("upstream tunnel prepare failed", t)
			session.onUpstreamConnectFailed(t)
			return
		}
		val remote = if (overrideAddress != null) {
			session.upstreamViaNetherNet = true
			logInfo("upstream via NetherNet/RakNet tunnel: $rawAddress -> $overrideAddress")
			overrideAddress
		} else {
			resolveUpstream(rawAddress)
		}
		val clientGuid = Random.nextLong()
		val bootstrap = Bootstrap()
			.group(group)
			.channelFactory(RakChannelFactory.client(NioDatagramChannel::class.java))
			.option(RakChannelOption.RAK_PROTOCOL_VERSION, session.codec.raknetProtocolVersion)
			.option(RakChannelOption.RAK_GUID, clientGuid)
			.option(RakChannelOption.RAK_REMOTE_GUID, clientGuid)
			// Lumina 给跨国真实服务器留足握手时间；默认 10 秒在丢包链路上很容易误判超时
			.option(RakChannelOption.RAK_CONNECT_TIMEOUT, if (optimizeNetwork) 60_000L else 30_000L)
			.handler(object : BedrockChannelInitializer<BedrockClientSession>() {
				override fun preInitChannel(channel: Channel) {
					// Lumina: 中继 → 远端服务端方向
					channel.attr(PacketDirection.ATTRIBUTE).set(PacketDirection.SERVER_BOUND)
					super.preInitChannel(channel)
				}

				override fun createSession0(peer: BedrockPeer, subClientId: Int): BedrockClientSession {
					logInfo("server connected: $remote")
					return session.MinecraftRelayClientSession(peer, subClientId).also {
						session.client = it
					}
				}

				override fun initSession(clientSession: BedrockClientSession) {
					// 与 Lumina EncryptedLoginPacketListener.connectServer 一致：
					// 上游 RakNet 以及 Bedrock 会话就绪后，主动按已选 codec 的 protocol 发起 NetworkSettings 协商。
					try {
						val request = RequestNetworkSettingsPacket()
						request.protocolVersion = session.codec.protocolVersion
						session.outboundPacketImmediately(request)
						logInfo("sent RequestNetworkSettings to upstream (protocol=${request.protocolVersion})")
					} catch (t: Throwable) {
						logError("send upstream RequestNetworkSettings", t)
						session.onUpstreamConnectFailed(t)
					}
				}

				override fun postInitChannel(channel: Channel) {
					super.postInitChannel(channel)
					// use custom reliability settings
					injectFrameIdCodec(channel, CustomFrameIdCodec(reliability = optionReliability))
				}
			})
		if (optimizeNetwork) {
			bootstrap.option(ChannelOption.SO_RCVBUF, 1 shl 20)
			bootstrap.option(ChannelOption.SO_SNDBUF, 1 shl 20)
		}

		logInfo("connecting upstream $remote ...")
		val future = try {
			bootstrap.connect(remote)
		} catch (t: Throwable) {
			session.onUpstreamConnectFailed(t)
			return
		}
		upstreamChannels[session] = future.channel()
		future.addListener { f ->
			if (!f.isSuccess) {
				upstreamChannels.remove(session)
				session.onUpstreamConnectFailed(f.cause())
			}
		}
	}

    inner class BedrockRelayInitializer : BedrockChannelInitializer<BedrockServerSession>() {

        override fun preInitChannel(channel: Channel) {
            // Lumina: 本地客户端 → 中继方向
            channel.attr(PacketDirection.ATTRIBUTE).set(PacketDirection.CLIENT_BOUND)
            super.preInitChannel(channel)
        }

        override fun createSession0(peer: BedrockPeer, subClientId: Int): BedrockServerSession {
			val session = MinecraftRelaySession(
				peer,
				subClientId,
				if (optimizeNetwork) Thread.MAX_PRIORITY else Thread.NORM_PRIORITY
			)
			sessions.add(session)
			session.upstreamConnector = { connectUpstream(it) }
			session.onClosed = {
				sessions.remove(session)
				upstreamChannels.remove(session)?.let { channel -> runCatching { channel.close() } }
			}
			// 只注册监听器和记录目标地址，不在这里连接上游；
			// 真正连接上游要等登录监听器收到本地 LoginPacket 后调用 connectUpstreamOnce()。
			val address = try {
				listener.onSessionCreation(session)
			} catch (t: Throwable) {
				sessions.remove(session)
				session.onClosed = null
				throw t
			}
			session.upstreamAddress = address
			logInfo("client connected, upstream pending: $address")
			return session
        }

        override fun initSession(session: BedrockServerSession) {
            session.codec = packetCodec
        }

		override fun postInitChannel(channel: Channel) {
			super.postInitChannel(channel)
			// use custom reliability settings
			injectFrameIdCodec(channel)
		}
    }

	private fun injectFrameIdCodec(channel: Channel, codec: CustomFrameIdCodec = CustomFrameIdCodec.INSTANCE) {
		channel.pipeline().addBefore(FrameIdCodec.NAME, CustomFrameIdCodec.NAME, codec)
		channel.pipeline().remove(FrameIdCodec.NAME)
		channel.pipeline().addBefore(CustomFrameIdCodec.NAME, FrameIdCodec.NAME, codec)
		channel.pipeline().remove(CustomFrameIdCodec.NAME)
	}

    companion object {
        private val DEFAULT_PONG = BedrockPong()
            .edition("MCPE")
            .motd("ProtoHax")
            .playerCount(0)
            .maximumPlayerCount(20)
            .gameType("Survival")
            .nintendoLimited(false)
            .version(GameSession.RECOMMENDED_VERSION)
            .protocolVersion(Bedrock_v2259.CODEC.protocolVersion)
    }
}