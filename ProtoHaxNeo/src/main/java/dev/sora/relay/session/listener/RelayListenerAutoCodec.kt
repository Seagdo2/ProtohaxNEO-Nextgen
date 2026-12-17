package dev.sora.relay.session.listener

import dev.sora.relay.session.MinecraftRelayPacketListener
import dev.sora.relay.session.MinecraftRelaySession
import dev.sora.relay.session.applyRelaySettings
import dev.sora.relay.utils.logInfo
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket

/**
 * 按客户端上报的 protocol version 选 codec。
 *
 * 与 Lumina AutoCodecPacketListener 对齐的关键点：
 *  - 本地客户端发来的 RequestNetworkSettingsPacket 由中继**直接本地应答**，不再转发给上游；
 *    立即回 NetworkSettingsPacket(threshold=0, ZLIB) 并给本地会话开启 ZLIB 压缩，同时消费该包。
 *  - 选好 codec 后立刻给本会话应用 Lumina 同款编码上限（String/ByteArray/NBT/List 全部放开），
 *    否则 1.26.70 国际服的 StartGame/物品定义/皮肤 JWT 会在解码阶段直接超限断线。
 *  - 上游的 NetworkSettings 协商由登录监听器在连接上游后独立完成。
 */
class RelayListenerAutoCodec(private val session: MinecraftRelaySession) : MinecraftRelayPacketListener {

    override fun onPacketInbound(packet: BedrockPacket): Boolean = true

    override fun onPacketOutbound(packet: BedrockPacket): Boolean {
        when (packet) {
            is RequestNetworkSettingsPacket -> {
                applyCodec(packet.protocolVersion)

                val settings = NetworkSettingsPacket().apply {
                    compressionThreshold = 0
                    compressionAlgorithm = PacketCompressionAlgorithm.ZLIB
                }
                // 在本地连接的事件循环上保证“先明文发出 NetworkSettings，再切换压缩管线”的顺序
                session.runOnServerEventLoop {
                    session.inboundPacketImmediately(settings)
                    session.setCompression(PacketCompressionAlgorithm.ZLIB)
                }
                logInfo("local NetworkSettings answered (ZLIB, threshold=0), client RequestNetworkSettings consumed")
                return false
            }

            is LoginPacket -> {
                val protocol = if (packet.protocolVersion > 0) packet.protocolVersion else session.codec.protocolVersion
                if (session.codec.protocolVersion != pickProtocolCodec(protocol).protocolVersion) {
                    applyCodec(protocol)
                } else {
                    session.peer.codecHelper.applyRelaySettings()
                }
            }
        }
        return true
    }

    private fun applyCodec(clientProtocol: Int) {
        val codec = pickProtocolCodec(clientProtocol)
        // 先放开编码上限，再切 codec（session.setCodec 会把服务端 helper 的 encodingSettings 同步给已存在的上游会话）
        session.peer.codecHelper.applyRelaySettings()
        session.codec = codec
        logInfo("selected codec (clientProtocol=$clientProtocol, protocol=${codec.protocolVersion}, mc=${codec.minecraftVersion})")
    }

    companion object {
        /** 与 Cloudburst Protocol 3.0 的 codec 目录一一对应，升序 */
        private val CODEC_CLASSES = listOf(
            "v291", "v313", "v332", "v340", "v354", "v361", "v388", "v389", "v390",
            "v407", "v408", "v419", "v422", "v428", "v431", "v440", "v448", "v465",
            "v471", "v475", "v486", "v503", "v527", "v534", "v544", "v545", "v554",
            "v557", "v560", "v567", "v568", "v575", "v582", "v589", "v594", "v618",
            "v622", "v630", "v649", "v662", "v671", "v685", "v686", "v712", "v729",
            "v748", "v766", "v776", "v786", "v800", "v818", "v819", "v827", "v844",
            "v859", "v860", "v898", "v924", "v944", "v975", "v1001", "v2168", "v2169",
            "v2193", "v2225", "v2259"
        ).map { "org.cloudburstmc.protocol.bedrock.codec.$it.Bedrock_$it" }

        private val protocols: Map<Int, BedrockCodec> = CODEC_CLASSES.mapNotNull { fqn ->
            runCatching {
                val codec = Class.forName(fqn).getField("CODEC").get(null) as BedrockCodec
                codec.protocolVersion to codec
            }.getOrNull()
        }.sortedBy { it.first }.toMap()

        /** 取不高于客户端版本的最高 codec；老客户端照旧能连 */
        fun pickProtocolCodec(version: Int): BedrockCodec {
            var result = protocols.values.first()
            for ((ver, codec) in protocols) {
                if (ver > version) break
                result = codec
            }
            return result
        }
    }
}