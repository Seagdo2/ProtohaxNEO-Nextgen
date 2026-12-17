package dev.sora.relay.cheat.module.impl.solstice

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.value.Choice
import dev.sora.relay.game.event.EventTick
import dev.sora.relay.game.inventory.ContainerInventory
import dev.sora.relay.game.inventory.PlayerInventory
import dev.sora.relay.game.registry.itemDefinition
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.packet.ContainerClosePacket
import kotlin.random.Random

class SolsticeChestStealer : CheatModule("Solstice ChestStealer", "Solstice 自动开箱", CheatCategory.SOLSTICE) {
    override val displayName: String get() = "ChestStealer"

    private val modeValue by choiceValue("Mode", arrayOf(ModeNormal), ModeNormal)
    private val randomizeDelayValue by boolValue("Randomize Delay", false)
    private val delayValue by intValue("Delay", 50, 0..500)
    private val randomizeMinValue by intValue("Randomize Min", 50, 0..500)
    private val randomizeMaxValue by intValue("Randomize Max", 100, 0..500)
    private val ignoreUselessValue by boolValue("Ignore Useless", true)

    private var lastSteal = 0L
    private var lastOpen = 0L
    private var closeRequested = false

    private fun getDelay(): Long = if (randomizeDelayValue) {
        Random.nextLong(randomizeMinValue.coerceAtLeast(0).toLong(), randomizeMaxValue.coerceAtLeast(randomizeMinValue).toLong() + 1)
    } else delayValue.toLong()

    override fun onEnable() {
        super.onEnable()
        lastSteal = 0L
        lastOpen = System.currentTimeMillis()
        closeRequested = false
    }

    override fun onDisable() {
        super.onDisable()
        isStealing = false
        closeRequested = false
    }

    private val handleTick = handle<EventTick> { event ->
        val session = event.session
        val player = session.thePlayer
        val container = player.openContainer as? ContainerInventory ?: run {
            isStealing = false
            closeRequested = false
            return@handle
        }
        val now = System.currentTimeMillis()
        if (lastOpen == 0L) lastOpen = now

        val targetSlot = container.content.indices.firstOrNull { i ->
            val item = container.content[i]
            if (item == ItemData.AIR) return@firstOrNull false
            if (!ignoreUselessValue) return@firstOrNull true
            item.itemDefinition.isNecessaryItem(item)
        }

        if (targetSlot == null) {
            if (now - lastSteal > 200 && !closeRequested) {
                isStealing = false
                closeRequested = true
                session.sendPacket(ContainerClosePacket().apply {
                    id = container.containerId.toByte()
                    type = container.type
                    isServerInitiated = false
                })
            }
            return@handle
        }

        if (now - lastSteal < getDelay()) return@handle
        val emptySlot = player.inventory.findEmptySlot() ?: return@handle
        container.moveItem(targetSlot, emptySlot, player.inventory, session)
        lastSteal = now
        lastOpen = now
        isStealing = true
        closeRequested = false
    }

    override fun getSettingDisplay(): String =
        if (randomizeDelayValue) "${randomizeMinValue}-${randomizeMaxValue}" else delayValue.toString()

    companion object {
        @Volatile
        var isStealing = false
    }

    private object ModeNormal : Choice("Normal")
}
