package dev.sora.relay.cheat.module.impl.lumina

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.module.impl.solstice.SolsticeChestStealer
import dev.sora.relay.game.event.EventPacketOutbound
import dev.sora.relay.game.inventory.PlayerInventory
import dev.sora.relay.game.registry.itemDefinition
import dev.sora.relay.game.utils.getEnchant
import dev.sora.relay.game.utils.constants.Enchantment
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

class LuminaAutoArmor : CheatModule("AutoArmor", "自动装备护甲", CheatCategory.LUMINA) {
    private val delayValue by intValue("Delay", 50, 1..1000)
    private val preferProtectionValue by boolValue("Prefer Protection", true)
    private val dropReplacedValue by boolValue("Drop replaced armor", false)
    private var lastEquipTime = 0L

    private val armorSlots = listOf(
        PlayerInventory.SLOT_HELMET to "helmet",
        PlayerInventory.SLOT_CHESTPLATE to "chestplate",
        PlayerInventory.SLOT_LEGGINGS to "leggings",
        PlayerInventory.SLOT_BOOTS to "boots"
    )
    private val baseProtection = mapOf(
        "helmet" to mapOf("leather" to 1, "chainmail" to 2, "iron" to 2, "gold" to 2, "diamond" to 3, "netherite" to 3),
        "chestplate" to mapOf("leather" to 3, "chainmail" to 5, "iron" to 6, "gold" to 5, "diamond" to 8, "netherite" to 8),
        "leggings" to mapOf("leather" to 2, "chainmail" to 4, "iron" to 5, "gold" to 3, "diamond" to 6, "netherite" to 6),
        "boots" to mapOf("leather" to 1, "chainmail" to 1, "iron" to 2, "gold" to 1, "diamond" to 3, "netherite" to 3)
    )
    private val maxDurability = mapOf(
        "leather" to mapOf("helmet" to 55, "chestplate" to 80, "leggings" to 75, "boots" to 65),
        "chainmail" to mapOf("helmet" to 165, "chestplate" to 240, "leggings" to 225, "boots" to 195),
        "iron" to mapOf("helmet" to 165, "chestplate" to 240, "leggings" to 225, "boots" to 195),
        "gold" to mapOf("helmet" to 77, "chestplate" to 112, "leggings" to 105, "boots" to 91),
        "diamond" to mapOf("helmet" to 363, "chestplate" to 528, "leggings" to 495, "boots" to 429),
        "netherite" to mapOf("helmet" to 407, "chestplate" to 592, "leggings" to 555, "boots" to 481)
    )

    private fun material(identifier: String): String? = when {
        identifier.contains("leather") -> "leather"
        identifier.contains("chainmail") -> "chainmail"
        identifier.contains("iron") -> "iron"
        identifier.contains("gold") -> "gold"
        identifier.contains("diamond") -> "diamond"
        identifier.contains("netherite") -> "netherite"
        else -> null
    }

    private fun isArmorOfType(item: ItemData, type: String): Boolean {
        if (item == ItemData.AIR) return false
        val id = item.itemDefinition.identifier.lowercase()
        return id.contains(type) && (id.contains("helmet") || id.contains("chestplate") || id.contains("leggings") || id.contains("boots"))
    }

    private fun enchantLevel(item: ItemData, id: Short): Int = item.getEnchant(id)?.toInt() ?: 0

    private fun score(item: ItemData, type: String): Float {
        if (item == ItemData.AIR) return 0f
        val id = item.itemDefinition.identifier.lowercase()
        val mat = material(id) ?: return 0f
        var s = (baseProtection[type]?.get(mat) ?: 0) * 10f
        if (preferProtectionValue) {
            s += enchantLevel(item, Enchantment.PROTECTION_ALL) * 5f
            s += enchantLevel(item, Enchantment.PROTECTION_FIRE) * 3f
            s += enchantLevel(item, Enchantment.PROTECTION_EXPLOSION) * 3f
            s += enchantLevel(item, Enchantment.PROTECTION_PROJECTILE) * 3f
        }
        s += enchantLevel(item, Enchantment.DURABILITY) * 2f
        s += enchantLevel(item, Enchantment.THORNS) * 1f
        val max = maxDurability[mat]?.get(type) ?: 0
        s += if (item.damage > 0 && max > 0) ((max - item.damage).toFloat() / max) * 5f else 5f
        return s
    }

    private val handleOutbound = handle<EventPacketOutbound> { event ->
        if (event.packet !is PlayerAuthInputPacket) return@handle
        if (SolsticeChestStealer.isStealing) return@handle
        val now = System.currentTimeMillis()
        if (now - lastEquipTime < delayValue) return@handle
        val inv = session.thePlayer.inventory
        var acted = false
        for ((slot, type) in armorSlots) {
            val bestSlot = (0 until 36).filter { isArmorOfType(inv.content[it], type) }
                .maxByOrNull { score(inv.content[it], type) } ?: continue
            val best = inv.content[bestSlot]
            if (best != ItemData.AIR && score(best, type) > score(inv.content[slot], type)) {
                inv.moveItem(bestSlot, slot, inv, session)
                acted = true
            }
        }
        if (dropReplacedValue) {
            val equipped = armorSlots.associate { (slot, type) -> type to score(inv.content[slot], type) }
            for (i in 0 until 36) {
                val item = inv.content[i]
                if (item == ItemData.AIR) continue
                val type = armorSlots.firstOrNull { isArmorOfType(item, it.second) }?.second ?: continue
                if (score(item, type) <= (equipped[type] ?: 0f)) {
                    inv.dropItem(i, session)
                    acted = true
                    break
                }
            }
        }
        if (acted) lastEquipTime = now
    }
}
