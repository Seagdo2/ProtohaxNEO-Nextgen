package dev.sora.relay.session

import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper
import org.cloudburstmc.protocol.bedrock.data.EncodingSettings

/**
 * Lumina 局域网中继同款编码设置：服务端下发的 StartGame / 物品定义 / 区块数据体积
 * 经常超过协议库默认的 512KB / 1MB 上限，不放开会在解码时直接抛异常断线。
 */
fun relayEncodingSettings(): EncodingSettings = EncodingSettings.builder()
    .maxListSize(Int.MAX_VALUE)
    .maxByteArraySize(Int.MAX_VALUE)
    .maxNetworkNBTSize(Int.MAX_VALUE)
    .maxItemNBTSize(Int.MAX_VALUE)
    .maxStringLength(Int.MAX_VALUE)
    .build()

fun BedrockCodecHelper.applyRelaySettings() {
    encodingSettings = relayEncodingSettings()
}
