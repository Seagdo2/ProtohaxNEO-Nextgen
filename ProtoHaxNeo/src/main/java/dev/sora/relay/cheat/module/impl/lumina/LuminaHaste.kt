package dev.sora.relay.cheat.module.impl.lumina

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.game.entity.data.Effect
import dev.sora.relay.game.event.EventTick
import org.cloudburstmc.protocol.bedrock.packet.MobEffectPacket

class LuminaHaste : CheatModule("Haste", "急迫效果", CheatCategory.LUMINA) {
    private val amplifierValue by floatValue("Amplifier", 1f, 1f..5f)

    private val onTick = handle<EventTick> { event ->
        if (event.session.thePlayer.tickExists % 20 != 0L) return@handle
        event.session.netSession.inboundPacket(MobEffectPacket().apply {
            runtimeEntityId = event.session.thePlayer.runtimeEntityId
            this.event = MobEffectPacket.Event.ADD
            effectId = Effect.HASTE
            amplifier = amplifierValue.toInt() - 1
            isParticles = false
            duration = 360000
        })
    }

    override fun onDisable() {
        super.onDisable()
        if (session.netSessionInitialized) {
            session.netSession.inboundPacket(MobEffectPacket().apply {
                runtimeEntityId = session.thePlayer.runtimeEntityId
                this.event = MobEffectPacket.Event.REMOVE
                effectId = Effect.HASTE
            })
        }
    }
}
