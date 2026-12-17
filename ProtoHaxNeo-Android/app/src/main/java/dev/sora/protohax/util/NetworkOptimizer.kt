package dev.sora.protohax.util

import android.content.Context
import android.os.Process
import dev.sora.protohax.MyApplication
import dev.sora.protohax.relay.MinecraftRelay
import dev.sora.protohax.util.ContextUtils.readBoolean
import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import java.net.Socket
import java.security.Security
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 网络优化设置（参考 Lumina NetworkOptimizer，但把优化真正落到 RakNet 中继上）：
 *
 * - 核心中继：复用 NioEventLoopGroup、提高事件循环/RakRelay 线程优先级、UDP 收发缓冲区 1MB、
 *   上游域名优先 IPv4 解析、跨国 RakNet 握手超时 30s -> 60s；
 * - JVM/DNS：把 InetAddress 正/负缓存 TTL 调整为 60s/10s，并优先 IPv4；
 * - 额外对普通 Socket 提供 keepAlive/tcpNoDelay/缓冲区优化（供 TCP 辅助连接使用）。
 *
 * 与 Lumina 原版不同，不强制绑定 WiFi：在 5G 比 WiFi 好用或开启 VPN 时强行绑定 WiFi 会适得其反，
 * 系统默认网络选择已经是最佳路由；核心中继的 UDP 优化不依赖任何特殊权限。
 */
object NetworkOptimizer {

    const val KEY_ENABLED = "ENABLE_NETWORK_OPTIMIZATION"

    private val applied = AtomicBoolean(false)

    fun isEnabled(context: Context = MyApplication.instance): Boolean =
        context.readBoolean(KEY_ENABLED, false)

    /** 在 Application.onCreate 尽早调用，让 DNS 缓存参数在网络库初始化前生效 */
    fun applyStartupProperties(context: Context) {
        if (isEnabled(context)) {
            applyDnsProperties()
        }
    }

    fun apply(context: Context, enabled: Boolean): Boolean {
        return try {
            if (enabled) {
                applyDnsProperties()
                applied.set(true)
                MinecraftRelay.updateNetworkOptimization(true)
                logInfo(
                    "network optimization ON: UDP buffers=1MB, event-loop priority=MAX, IPv4 upstream preference, " +
                        "connect timeout=60s, DNS cache TTL=60s"
                )
            } else {
                applied.set(false)
                MinecraftRelay.updateNetworkOptimization(false)
                logInfo("network optimization OFF")
            }
            true
        } catch (t: Throwable) {
            logError("apply network optimization", t)
            false
        }
    }

    private fun applyDnsProperties() {
        runCatching {
            // InetAddress 缓存读取的是 JCA Security 属性，而不是普通 System property
            Security.setProperty("networkaddress.cache.ttl", "60")
            Security.setProperty("networkaddress.cache.negative.ttl", "10")
            System.setProperty("networkaddress.cache.ttl", "60")
            System.setProperty("networkaddress.cache.negative.ttl", "10")
            System.setProperty("java.net.preferIPv4Stack", "true")
        }
    }

    /** 在启动中继的后台线程调用，提高该线程调度优先级（核心 Netty/RakRelay 线程在核心层单独设置） */
    fun applyToCurrentThread() {
        if (!applied.get() && !isEnabled()) {
            return
        }
        runCatching {
            Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
        }
    }

    /** 普通 TCP Socket 优化（供 HTTP/辅助连接调用） */
    fun optimizeSocket(socket: Socket) {
        runCatching {
            socket.keepAlive = true
            socket.tcpNoDelay = true
            socket.soTimeout = 30000
            socket.receiveBufferSize = 65536
            socket.sendBufferSize = 65536
        }
    }

    fun getStatus(): String = if (applied.get()) "已开启" else "已关闭"
}