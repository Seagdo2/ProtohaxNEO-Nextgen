package dev.sora.relay.cheat.module.impl.solstice

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.value.Choice
import dev.sora.relay.game.event.EventPacketOutbound
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

class SolsticeNoFall : CheatModule("Solstice NoFall", "Solstice 无摔落", CheatCategory.SOLSTICE) {
    override val displayName: String get() = "NoFall"

    private val modeValue by choiceValue("Mode", arrayOf(Sentinel, BDS, OnGround, Lifeboat), Sentinel)
    private var alt = false
    private var lastY = 0f

    private val handleOutbound = handle<EventPacketOutbound> { event ->
        val packet = event.packet
        if (packet is PlayerAuthInputPacket) {
            when (modeValue.choiceName) {
                "Sentinel" -> {
                    alt = !alt
                    if (!alt) {
                        packet.delta = Vector3f.from(packet.delta.x, -0.0784000015258789f, packet.delta.z)
                    }
                }
                "BDS" -> {
                    packet.inputData.add(PlayerAuthInputData.START_GLIDING)
                    packet.inputData.remove(PlayerAuthInputData.STOP_GLIDING)
                    packet.delta = Vector3f.ZERO
                }
                "Lifeboat" -> {
                    alt = !alt
                    if (alt) {
                        lastY = packet.position.y
                    } else {
                        packet.position = Vector3f.from(packet.position.x, lastY + 0.1f, packet.position.z)
                        packet.delta = Vector3f.ZERO
                        packet.inputData.remove(PlayerAuthInputData.WANT_UP)
                        packet.inputData.remove(PlayerAuthInputData.WANT_DOWN)
                    }
                }
            }
        } else if (packet is MovePlayerPacket && modeValue.choiceName == "OnGround") {
            packet.isOnGround = true
        }
    }

    override fun getSettingDisplay(): String = modeValue.choiceName

    private object Sentinel : Choice("Sentinel")
    private object BDS : Choice("BDS")
    private object OnGround : Choice("OnGround")
    private object Lifeboat : Choice("Lifeboat")
}
