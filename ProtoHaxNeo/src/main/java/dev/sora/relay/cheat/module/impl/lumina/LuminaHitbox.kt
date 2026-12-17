package dev.sora.relay.cheat.module.impl.lumina

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.game.entity.Entity
import dev.sora.relay.game.entity.EntityPlayer
import dev.sora.relay.game.entity.EntityPlayerSP
import dev.sora.relay.game.entity.EntityUnknown
import dev.sora.relay.game.event.EventPacketOutbound
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.SetEntityDataPacket

class LuminaHitbox : CheatModule("Hitbox", "碰撞箱放大", CheatCategory.LUMINA) {
    private val widthValue by floatValue("Width", 1.5f, 0.5f..8f)
    private val heightValue by floatValue("Height", 1.5f, 0.5f..8f)
    private val playersValue by boolValue("Players", true)
    private val mobsValue by boolValue("Mobs", false)

    private fun isTarget(entity: Entity): Boolean = when (entity) {
        is EntityPlayerSP -> false
        is EntityPlayer -> if (playersValue) entity.username.isNotBlank() else false
        is EntityUnknown -> if (mobsValue) {
            val id = entity.identifier
            !id.contains("item") && !id.contains("xp_orb") && !id.contains("arrow") && !id.contains("player")
        } else false
        else -> false
    }

    private fun send(entity: Entity, w: Float, h: Float) {
        val metadata = EntityDataMap()
        metadata.put(EntityDataTypes.WIDTH, w)
        metadata.put(EntityDataTypes.HEIGHT, h)
        metadata.put(EntityDataTypes.SCALE, 1.0f)
        session.netSession.inboundPacket(SetEntityDataPacket().apply {
            runtimeEntityId = entity.runtimeEntityId
            this.metadata = metadata
        })
    }

    private val handleOutbound = handle<EventPacketOutbound> { event ->
        if (event.packet !is PlayerAuthInputPacket) return@handle
        if (session.thePlayer.tickExists % 40 != 0L) return@handle
        session.theWorld.entityMap.values.forEach { entity ->
            if (isTarget(entity)) send(entity, widthValue, heightValue)
        }
    }

    override fun onDisable() {
        super.onDisable()
        if (session.netSessionInitialized) {
            session.theWorld.entityMap.values.forEach { entity ->
                if (isTarget(entity)) send(entity, 0.6f, 1.8f)
            }
        }
    }
}
