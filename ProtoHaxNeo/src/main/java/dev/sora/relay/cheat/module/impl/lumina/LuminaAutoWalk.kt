package dev.sora.relay.cheat.module.impl.lumina

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.game.event.EventPacketOutbound
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.SetEntityMotionPacket
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.launch

class LuminaAutoWalk : CheatModule("AutoWalk", "自动行走", CheatCategory.LUMINA) {
    private val speedValue by floatValue("Speed", 0.5f, 0.1f..2f)
    private val jumpValue by boolValue("Jump", true)
    private var lastJump = System.currentTimeMillis()
    private var jumping = false
    private var disableYAxis = false

    private val handleOutbound = handle<EventPacketOutbound> { event ->
        val packet = event.packet
        if (packet !is PlayerAuthInputPacket) return@handle
        val yaw = Math.toRadians(packet.rotation.y.toDouble()).toFloat()
        val pitch = Math.toRadians(packet.rotation.x.toDouble()).toFloat()
        val mx = -sin(yaw) * cos(pitch) * speedValue
        val mz = cos(yaw) * cos(pitch) * speedValue
        session.netSession.inboundPacket(SetEntityMotionPacket().apply {
            runtimeEntityId = session.thePlayer.runtimeEntityId
            motion = Vector3f.from(mx, 0f, mz)
        })
        if (jumpValue && !disableYAxis) {
            val now = System.currentTimeMillis()
            if (now - lastJump >= 2000) {
                lastJump = now
                jumping = true
                disableYAxis = true
                session.netSession.inboundPacket(SetEntityMotionPacket().apply {
                    runtimeEntityId = session.thePlayer.runtimeEntityId
                    motion = Vector3f.from(0f, 1.5f, 0f)
                })
                session.scope.launch {
                    kotlinx.coroutines.delay(1000)
                    disableYAxis = false
                    jumping = false
                }
            }
        }
    }
}
