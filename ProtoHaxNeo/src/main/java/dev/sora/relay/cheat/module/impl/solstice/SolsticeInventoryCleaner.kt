package dev.sora.relay.cheat.module.impl.solstice

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.value.Choice
import dev.sora.relay.game.event.EventPacketInbound
import dev.sora.relay.game.event.EventPacketOutbound
import dev.sora.relay.game.event.EventTick
import dev.sora.relay.game.inventory.PlayerInventory
import dev.sora.relay.game.registry.ItemDefinition
import dev.sora.relay.game.registry.isBlock
import dev.sora.relay.game.registry.itemDefinition
import dev.sora.relay.game.utils.constants.Enchantment
import dev.sora.relay.game.utils.getEnchant
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerType
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.packet.ContainerClosePacket
import org.cloudburstmc.protocol.bedrock.packet.ContainerOpenPacket

class SolsticeInventoryCleaner : CheatModule("Solstice InventoryCleaner", "Solstice 背包整理", CheatCategory.SOLSTICE) {
    override val displayName: String get() = "InventoryCleaner"

    private val modeValue by choiceValue("Mode", arrayOf(ModeInstant, ModeDelayed), ModeInstant)
    private val delayValue by intValue("Delay", 50, 0..500)
    private val managementValue by choiceValue("Management", arrayOf(
        ManageAlways, ManageContainerOnly, ManageInvOnly
    ), ManageAlways)
    private val preferredSlotsValue by boolValue("Preferred Slots", true)
    private val preferredSwordValue by choiceValue("Sword Slot", slotChoices(), Slot1)
    private val preferredPickaxeValue by choiceValue("Pickaxe Slot", slotChoices(), Slot2)
    private val preferredAxeValue by choiceValue("Axe Slot", slotChoices(), Slot3)
    private val preferredShovelValue by choiceValue("Shovel Slot", slotChoices(), Slot4)
    private val preferredFireSwordValue by choiceValue("Fire Sword Slot", slotChoices(), Slot5)
    private val preferredBlocksValue by choiceValue("Blocks Slot", slotChoices(), Slot6)
    private val dropExtraBowsValue by boolValue("Drop Extra Bows", false)
    private val ignoreFireSwordValue by boolValue("Ignore Fire Sword", false)
    private val stealFireProtectionValue by boolValue("Steal Fire Protection", false)

    private var hasOpenContainer = false
    private var lastAction = 0L

    private fun slotChoices() = arrayOf(SlotNone, Slot1, Slot2, Slot3, Slot4, Slot5, Slot6, Slot7, Slot8, Slot9)
    private fun prefIndex(choice: Choice): Int = choice.choiceName.toIntOrNull() ?: 0

    override fun onEnable() {
        super.onEnable()
        hasOpenContainer = false
        lastAction = 0L
    }

    private val inbound = handle<EventPacketInbound> { e ->
        val p = e.packet
        if (p is ContainerOpenPacket) {
            if (managementValue.choiceName == "Container Only" || (managementValue.choiceName == "Inventory Only" && p.type == ContainerType.INVENTORY)) hasOpenContainer = true
        } else if (p is ContainerClosePacket) {
            hasOpenContainer = false
        }
    }

    private val outbound = handle<EventPacketOutbound> { e ->
        val p = e.packet
        if (p is ContainerClosePacket) hasOpenContainer = false
        else if (p is ContainerOpenPacket) {
            if (managementValue.choiceName == "Container Only" || (managementValue.choiceName == "Inventory Only" && p.type == ContainerType.INVENTORY)) hasOpenContainer = true
        }
    }

    private fun typeOf(item: ItemData): String? {
        if (item == ItemData.AIR) return null
        val id = item.itemDefinition.identifier.lowercase()
        return when {
            id.contains("helmet") -> "helmet"
            id.contains("chestplate") -> "chestplate"
            id.contains("leggings") -> "leggings"
            id.contains("boots") -> "boots"
            id.contains("bow") -> "bow"
            id.contains("sword") -> "sword"
            id.contains("pickaxe") -> "pickaxe"
            id.contains("axe") -> "axe"
            id.contains("shovel") -> "shovel"
            else -> null
        }
    }

    private fun material(id: String): String = when {
        id.contains("netherite") -> "netherite"
        id.contains("diamond") -> "diamond"
        id.contains("iron") -> "iron"
        id.contains("gold") -> "gold"
        id.contains("chainmail") -> "chainmail"
        id.contains("stone") -> "stone"
        id.contains("wood") -> "wood"
        id.contains("leather") -> "leather"
        else -> ""
    }

    private fun value(item: ItemData): Int {
        if (item == ItemData.AIR) return 0
        var score = when (material(item.itemDefinition.identifier.lowercase())) {
            "netherite" -> 600
            "diamond" -> 500
            "iron" -> 400
            "gold" -> 360
            "chainmail" -> 320
            "stone" -> 300
            "wood" -> 200
            "leather" -> 180
            else -> 100
        }
        score += (item.getEnchant(Enchantment.PROTECTION_ALL) ?: 0) * 50
        score += (item.getEnchant(Enchantment.PROTECTION_FIRE) ?: 0) * 30
        score += (item.getEnchant(Enchantment.DAMAGE_ALL) ?: 0) * 50
        score += (item.getEnchant(Enchantment.EFFICIENCY) ?: 0) * 20
        score += (item.getEnchant(Enchantment.DURABILITY) ?: 0) * 15
        score -= item.damage
        return score
    }

    private fun isFireSword(item: ItemData): Boolean =
        item.itemDefinition.identifier.lowercase().contains("sword") &&
            (item.getEnchant(Enchantment.FIRE_ASPECT) ?: 0) > 0

    private fun matchesType(item: ItemData, type: String): Boolean = typeOf(item) == type

    private val handleTick = handle<EventTick> { event ->
        val session = event.session
        val player = session.thePlayer
        val inv = player.inventory
        if (managementValue.choiceName == "Container Only" && !hasOpenContainer) return@handle
        if (managementValue.choiceName == "Inventory Only" && hasOpenContainer) return@handle
        val now = System.currentTimeMillis()
        if (now - lastAction < (if (modeValue.choiceName == "Instant") 0 else delayValue)) return@handle
        val instant = modeValue.choiceName == "Instant"

        val protectedSlots = setOf(player.inventory.heldItemSlot, 9 + player.inventory.heldItemSlot, 27 + player.inventory.heldItemSlot)
        val best = mutableMapOf<String, Int>()
        val types = listOf("helmet", "chestplate", "leggings", "boots", "sword", "pickaxe", "axe", "shovel")
        for (type in types) {
            val candidate = (0 until 36).filter { i ->
                i !in protectedSlots && matchesType(inv.content[i], type) &&
                    !(ignoreFireSwordValue && isFireSword(inv.content[i]))
            }.maxByOrNull { value(inv.content[it]) }
            if (candidate != null) best[type] = candidate
        }

        // drop useless / duplicate items
        for (i in 0 until 36) {
            if (i in protectedSlots) continue
            val item = inv.content[i]
            if (item == ItemData.AIR) continue
            if (ignoreFireSwordValue && isFireSword(item)) continue
            if (stealFireProtectionValue && (item.getEnchant(Enchantment.PROTECTION_FIRE) ?: 0) > 0) continue
            val type = typeOf(item) ?: continue
            if (type == "bow") {
                if (dropExtraBowsValue && i != ((0 until 36).firstOrNull { matchesType(inv.content[it], "bow") } ?: i)) {
                    inv.dropItem(i, session); lastAction = now; if (!instant) return@handle
                }
                continue
            }
            if (type in types && best[type] != i) {
                inv.dropItem(i, session); lastAction = now; if (!instant) return@handle
            }
        }

        // equip best armor
        val armorTargets = mapOf("helmet" to PlayerInventory.SLOT_HELMET, "chestplate" to PlayerInventory.SLOT_CHESTPLATE,
            "leggings" to PlayerInventory.SLOT_LEGGINGS, "boots" to PlayerInventory.SLOT_BOOTS)
        for ((type, slot) in armorTargets) {
            val bestSlot = best[type] ?: continue
            if (bestSlot < 36 && value(inv.content[bestSlot]) > value(inv.content[slot])) {
                inv.moveItem(bestSlot, slot, inv, session); lastAction = now; if (!instant) return@handle
            }
        }

        // preferred hotbar slots
        if (preferredSlotsValue) {
            val prefs = mapOf(
                "sword" to prefIndex(preferredSwordValue),
                "pickaxe" to prefIndex(preferredPickaxeValue),
                "axe" to prefIndex(preferredAxeValue),
                "shovel" to prefIndex(preferredShovelValue)
            )
            for ((type, pref) in prefs) {
                if (pref <= 0) continue
                val from = best[type] ?: continue
                val to = pref - 1
                if (from in 0 until 36 && to in 0..8 && from != to && to !in protectedSlots) {
                    inv.moveItem(from, to, inv, session); lastAction = now; if (!instant) return@handle
                }
            }
            val firePref = prefIndex(preferredFireSwordValue)
            if (firePref > 0) {
                val fireSlot = (0 until 36).firstOrNull { isFireSword(inv.content[it]) } ?: -1
                val to = firePref - 1
                if (fireSlot in 0 until 36 && fireSlot != to && to !in protectedSlots) {
                    inv.moveItem(fireSlot, to, inv, session); lastAction = now; if (!instant) return@handle
                }
            }
            val blockPref = prefIndex(preferredBlocksValue)
            if (blockPref > 0) {
                val blockSlot = (0 until 36).firstOrNull { inv.content[it].isBlock() } ?: -1
                val to = blockPref - 1
                if (blockSlot in 0 until 36 && blockSlot != to && to !in protectedSlots) {
                    inv.moveItem(blockSlot, to, inv, session); lastAction = now; if (!instant) return@handle
                }
            }
        }
    }

    override fun getSettingDisplay(): String =
        if (modeValue.choiceName == "Instant") "Instant" else delayValue.toString()

    private object ModeInstant : Choice("Instant")
    private object ModeDelayed : Choice("Delayed")
    private object ManageAlways : Choice("Always")
    private object ManageContainerOnly : Choice("Container Only")
    private object ManageInvOnly : Choice("Inventory Only")
    private object SlotNone : Choice("None")
    private object Slot1 : Choice("1")
    private object Slot2 : Choice("2")
    private object Slot3 : Choice("3")
    private object Slot4 : Choice("4")
    private object Slot5 : Choice("5")
    private object Slot6 : Choice("6")
    private object Slot7 : Choice("7")
    private object Slot8 : Choice("8")
    private object Slot9 : Choice("9")
}
