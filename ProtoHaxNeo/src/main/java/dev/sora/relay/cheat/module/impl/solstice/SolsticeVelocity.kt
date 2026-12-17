package dev.sora.relay.cheat.module.impl.solstice

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.value.Choice
import dev.sora.relay.game.event.EventPacketInbound
import org.cloudburstmc.protocol.bedrock.packet.SetEntityMotionPacket

/**
 * 从 Solstice-Source (src/Features/Modules/Movement/Velocity.cpp/.hpp) 移植的 Velocity：
 * - Full：拦截本地玩家的 SetActorMotionPacket（SetEntityMotion），等价于 Solstice 的 event.setCancelled(true)。
 * - Percent：按 Horizontal (-2..2, 默认 0) 与 Vertical (-2..2, 默认 0) 缩放本地玩家 motion（x/z 用 Horizontal，y 用 Vertical）。
 * 设置显示与 Solstice 保持一致：Full 或 "N% M%"（乘以 100 后取整）。
 */
class SolsticeVelocity : CheatModule("Solstice Velocity", "Solstice 击退修改", CheatCategory.SOLSTICE) {
    override val displayName: String get() = "Velocity"

    private val modeValue by choiceValue("Mode", arrayOf(Full, Percent), Full)
    private var horizontalValue by floatValue("Horizontal", 0f, -2f..2f)
    private var verticalValue by floatValue("Vertical", 0f, -2f..2f)

    private val handlePacketInbound = handle<EventPacketInbound> { event ->
        val packet = event.packet
        if (packet !is SetEntityMotionPacket) return@handle
        if (packet.runtimeEntityId != event.session.thePlayer.runtimeEntityId) return@handle

        if (modeValue == Full) {
            event.cancel()
        } else {
            packet.motion = packet.motion.mul(horizontalValue, verticalValue, horizontalValue)
        }
    }

    override fun getSettingDisplay(): String {
        return if (modeValue == Full) {
            "Full"
        } else {
            "${(horizontalValue * 100).toInt()}% ${(verticalValue * 100).toInt()}%"
        }
    }

    private object Full : Choice("Full")
    private object Percent : Choice("Percent")
}
