package dev.sora.relay.cheat.module.impl.lumina

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.game.event.EventPacketOutbound
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.SetEntityMotionPacket
import kotlin.random.Random

class LuminaAntiAFK : CheatModule("AntiAfk", "防挂机踢出", CheatCategory.LUMINA) {
    private val glitchIntervalValue by intValue("Interval", 200, 50..1000)
    private val intensityValue by floatValue("Intensity", 0.5f, 0.1f..2f)
    private var lastGlitch = 0L

    private val handleOutbound = handle<EventPacketOutbound> { event ->
        if (event.packet !is PlayerAuthInputPacket) return@handle
        val now = System.currentTimeMillis()
        if (now - lastGlitch < glitchIntervalValue) return@handle
        lastGlitch = now
        val offset = Vector3f.from(
            (Random.nextFloat() - 0.5f) * intensityValue,
            (Random.nextFloat() - 0.5f) * intensityValue,
            (Random.nextFloat() - 0.5f) * intensityValue
        )
        session.netSession.inboundPacket(SetEntityMotionPacket().apply {
            runtimeEntityId = session.thePlayer.runtimeEntityId
            motion = offset
        })
    }

    override fun onDisable() {
        super.onDisable()
        if (session.netSessionInitialized) {
            session.netSession.inboundPacket(SetEntityMotionPacket().apply {
                runtimeEntityId = session.thePlayer.runtimeEntityId
                motion = Vector3f.ZERO
            })
        }
    }
}
