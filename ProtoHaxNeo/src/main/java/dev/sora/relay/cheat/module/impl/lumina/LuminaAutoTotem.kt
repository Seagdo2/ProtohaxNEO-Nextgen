package dev.sora.relay.cheat.module.impl.lumina

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.game.event.EventPacketOutbound
import dev.sora.relay.game.inventory.PlayerInventory
import dev.sora.relay.game.registry.itemDefinition
import dev.sora.relay.game.utils.constants.Attribute
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

class LuminaAutoTotem : CheatModule("AutoTotem", "自动图腾", CheatCategory.LUMINA) {
    private val delayValue by intValue("Delay", 100, 0..1000)
    private val onlyLowHealthValue by boolValue("Only When Low Health", false)
    private val healthThresholdValue by intValue("Health Threshold", 10, 1..20)
    private val replaceOffhandValue by boolValue("Replace Offhand", true)
    private var lastTotemTime = 0L

    private fun isTotem(item: ItemData): Boolean =
        item != ItemData.AIR && item.itemDefinition.identifier == "minecraft:totem_of_undying"

    private val handleOutbound = handle<EventPacketOutbound> { event ->
        if (event.packet !is PlayerAuthInputPacket) return@handle
        val now = System.currentTimeMillis()
        if (now - lastTotemTime < delayValue) return@handle
        if (onlyLowHealthValue) {
            val health = session.thePlayer.attributes[Attribute.HEALTH]?.value ?: 20f
            if (health > healthThresholdValue) return@handle
        }
        val inv = session.thePlayer.inventory
        if (isTotem(inv.offhand)) return@handle
        if (!replaceOffhandValue && inv.offhand != ItemData.AIR) return@handle
        for (i in 0 until 36) {
            if (isTotem(inv.content[i])) {
                inv.moveItem(i, PlayerInventory.SLOT_OFFHAND, inv, session)
                lastTotemTime = now
                return@handle
            }
        }
    }
}
