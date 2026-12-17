package dev.sora.protohax.relay

import android.content.Context
import dev.sora.protohax.MyApplication
import dev.sora.protohax.util.ContextUtils.readStringOrDefault
import dev.sora.protohax.util.ContextUtils.writeString
import java.net.InetSocketAddress

/**
 * Lumina 局域网模式的配置：
 * - 本机以真实的 RakNet UDP 服务端口监听，并向局域网广播 RAK_ADVERTISEMENT；
 * - Minecraft 在“局域网”列表加入本机中继后，中继再连接这里配置的上游服务器。
 */
object RelayConfig {
    const val KEY_HOST = "RELAY_SERVER_HOST"
    const val KEY_PORT = "RELAY_SERVER_PORT"
    const val LAN_PORT = 19132
    const val DEFAULT_UPSTREAM_PORT = 19132

    private fun ctx(context: Context? = null): Context =
        context ?: MyApplication.instance

    fun host(context: Context? = null): String =
        ctx(context).readStringOrDefault(KEY_HOST, "").trim()

    fun port(context: Context? = null): Int =
        ctx(context).readStringOrDefault(KEY_PORT, DEFAULT_UPSTREAM_PORT.toString())
            .toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_UPSTREAM_PORT

    fun setHost(context: Context, value: String) {
        context.writeString(KEY_HOST, value.trim())
    }

    fun setPort(context: Context, value: String) {
        context.writeString(KEY_PORT, value.filter(Char::isDigit).take(5))
    }

    fun isConfigured(context: Context? = null): Boolean = host(context).isNotEmpty()

    fun targetAddress(context: Context? = null): InetSocketAddress {
        val host = host(context)
        require(host.isNotEmpty()) { "Upstream server host is empty" }
        // 返回未解析地址：DNS 解析放到会话的 RakRelay 线程中执行，
        // 避免在 Netty 服务端事件循环上做阻塞解析，也方便“网络优化”优先选择 IPv4。
        return InetSocketAddress.createUnresolved(host, port(context))
    }
}