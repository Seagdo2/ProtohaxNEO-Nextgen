package dev.sora.relay.cheat.module.impl.lumina

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.game.event.EventPacketOutbound
import org.cloudburstmc.protocol.bedrock.data.entity.EntityEventType
import org.cloudburstmc.protocol.bedrock.packet.EntityEventPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

class LuminaAutoXP : CheatModule("AutoXP", "自动经验", CheatCategory.LUMINA) {
    private val intervalValue by intValue("Interval", 1000, 100..5000)
    private val xpAmountValue by intValue("XP Amount", 10, 1..1000)
    private var lastTime = 0L

    private val handleOutbound = handle<EventPacketOutbound> { event ->
        if (event.packet !is PlayerAuthInputPacket) return@handle
        val now = System.currentTimeMillis()
        if (now - lastTime < intervalValue) return@handle
        lastTime = now
        session.sendPacket(EntityEventPacket().apply {
            runtimeEntityId = session.thePlayer.runtimeEntityId
            type = EntityEventType.PLAYER_ADD_XP_LEVELS
            data = xpAmountValue
        })
    }
}
