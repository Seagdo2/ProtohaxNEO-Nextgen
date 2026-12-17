package dev.sora.relay.session.listener

import dev.sora.relay.session.MinecraftRelayPacketListener
import dev.sora.relay.session.MinecraftRelaySession
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket

/**
 * 旧版直接把上游 NetworkSettingsPacket 转发给本地客户端的监听器。
 *
 * 新版采用 Lumina 的分离握手流程：
 *  - 本地 NetworkSettings 由 [RelayListenerAutoCodec] 本地应答；
 *  - 上游 NetworkSettings 由 [RelayListenerEncryptedSession] 消费并用于配置上游压缩，
 *    随后发送暂存的 LoginPacket。
 * 这里保留类名作为兼容占位，不再转发上游的 NetworkSettingsPacket。
 */
@Suppress("unused")
class RelayListenerNetworkSettings(private val session: MinecraftRelaySession) : MinecraftRelayPacketListener {

    override fun onPacketInbound(packet: BedrockPacket): Boolean = true

    override fun onPacketOutbound(packet: BedrockPacket): Boolean = true
}