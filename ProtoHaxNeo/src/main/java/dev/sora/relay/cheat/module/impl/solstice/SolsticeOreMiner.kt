package dev.sora.relay.cheat.module.impl.solstice

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.value.Choice
import dev.sora.relay.game.GameSession
import dev.sora.relay.game.event.EventTick
import dev.sora.relay.game.registry.isBlock
import dev.sora.relay.game.registry.isAir
import dev.sora.relay.game.utils.MineUtils
import dev.sora.relay.game.utils.constants.EnumFacing
import dev.sora.relay.game.utils.distance
import dev.sora.relay.game.utils.toRotation
import dev.sora.relay.game.utils.toVector3f
import dev.sora.relay.game.utils.toVector3iFloor
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.math.vector.Vector3i
import org.cloudburstmc.protocol.bedrock.data.PlayerActionType
import org.cloudburstmc.protocol.bedrock.data.PlayerBlockActionData
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerId
import org.cloudburstmc.protocol.bedrock.packet.AnimatePacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerHotbarPacket

class SolsticeOreMiner : CheatModule("Solstice OreMiner", "Solstice 自动挖矿", CheatCategory.SOLSTICE) {
    override val displayName: String get() = "Miner"

    private val uncoverModeValue by choiceValue("Uncover Mode", arrayOf(UncoverNone, UncoverPathFind), UncoverNone)
    private val calcModeValue by choiceValue("Calc Mode", arrayOf(CalcNormal, CalcDynamic), CalcNormal)
    private val onGroundOnlyValue by boolValue("OnGround Only", false)
    private val rangeValue by floatValue("Range", 5f, 0f..10f)
    private val uncoverRangeValue by intValue("Uncover Range", 3, 1..8)
    private val destroySpeedValue by floatValue("Destroy Speed", 1f, 0.01f..1f)
    private val emeraldValue by boolValue("Emerald", false)
    private val emeraldPriorityValue by choiceValue("Emerald Priority", priorities(), PriorityMedium)
    private val diamondValue by boolValue("Diamond", false)
    private val diamondPriorityValue by choiceValue("Diamond Priority", priorities(), PriorityMedium)
    private val goldValue by boolValue("Gold", false)
    private val goldPriorityValue by choiceValue("Gold Priority", priorities(), PriorityMedium)
    private val ironValue by boolValue("Iron", false)
    private val ironPriorityValue by choiceValue("Iron Priority", priorities(), PriorityMedium)
    private val coalValue by boolValue("Coal", false)
    private val coalPriorityValue by choiceValue("Coal Priority", priorities(), PriorityMedium)
    private val redstoneValue by boolValue("Redstone", false)
    private val redstonePriorityValue by choiceValue("Redstone Priority", priorities(), PriorityMedium)
    private val lapisValue by boolValue("Lapis", false)
    private val lapisPriorityValue by choiceValue("Lapis Priority", priorities(), PriorityMedium)
    private val swingValue by boolValue("Swing", false)
    private val hotbarOnlyValue by boolValue("Hotbar Only", false)
    private val infiniteDurabilityValue by boolValue("Infinite Durability", false)
    private val flareonV2Value by boolValue("FlareonV2", false)
    private val rotationModeValue by choiceValue("Rotation Mode", arrayOf(RotationNormal), RotationNormal)
    private val headYawValue by boolValue("Head Yaw", false)
    private val swingModeValue by choiceValue("Swing Mode", arrayOf(SwingNormal, SwingSilent), SwingNormal)
    private val onGroundValue by boolValue("OnGround", false)
    private val firstRotationValue by boolValue("First Rotation", true)
    private val renderBlockValue by boolValue("Render Block", true)

    private var currentPos: Vector3i? = null
    private var currentFace = 1
    private var progress = 0f
    private var breakTime = 0f
    private var mining = false
    private var lastSwing = 0L

    private fun priorities() = arrayOf(PriorityHigh, PriorityMedium, PriorityLow)

    private fun isSelectedOre(identifier: String): Boolean {
        if (emeraldValue && identifier.contains("emerald_ore")) return true
        if (diamondValue && identifier.contains("diamond_ore")) return true
        if (goldValue && identifier.contains("gold_ore")) return true
        if (ironValue && identifier.contains("iron_ore")) return true
        if (coalValue && identifier.contains("coal_ore")) return true
        if (redstoneValue && identifier.contains("redstone_ore")) return true
        if (lapisValue && identifier.contains("lapis_ore")) return true
        return false
    }

    private fun priorityOf(identifier: String): Int {
        val p = when {
            emeraldValue && identifier.contains("emerald_ore") -> emeraldPriorityValue.choiceName
            diamondValue && identifier.contains("diamond_ore") -> diamondPriorityValue.choiceName
            goldValue && identifier.contains("gold_ore") -> goldPriorityValue.choiceName
            ironValue && identifier.contains("iron_ore") -> ironPriorityValue.choiceName
            coalValue && identifier.contains("coal_ore") -> coalPriorityValue.choiceName
            redstoneValue && identifier.contains("redstone_ore") -> redstonePriorityValue.choiceName
            lapisValue && identifier.contains("lapis_ore") -> lapisPriorityValue.choiceName
            else -> "Medium"
        }
        return when (p) { "High" -> 0; "Low" -> 2; else -> 1 }
    }

    private fun exposedFace(world: GameSession, pos: Vector3i): EnumFacing? {
        val air = world.blockMapping.airId
        for (f in EnumFacing.values()) {
            if (world.theWorld.getBlockIdAt(pos.add(f.unitVector)) == air) return f
        }
        return null
    }

    private fun findTarget(session: GameSession): Vector3i? {
        val player = session.thePlayer
        val pos = player.vec3Position
        val center = pos.toVector3iFloor()
        val r = rangeValue.toInt().coerceAtLeast(1) + 1
        var best: Vector3i? = null
        var bestScore = Float.MAX_VALUE
        for (x in -r..r) for (y in -r..r) for (z in -r..r) {
            val p = Vector3i.from(center.x + x, center.y + y, center.z + z)
            val block = session.theWorld.getBlockAt(p)
            if (block.isAir() || block.identifier == "minecraft:unknown") continue
            val isExposed = exposedFace(session, p) != null
            val targetValid = if (isExposed) isSelectedOre(block.identifier) else false
            if (!targetValid) continue
            val dist = pos.distance(p.x + 0.5f, p.y + 0.5f, p.z + 0.5f)
            if (dist > rangeValue) continue
            val prio = priorityOf(block.identifier)
            val score = prio * 1000f + dist
            if (score < bestScore) {
                bestScore = score
                best = p
            }
        }
        if (best != null) return best

        // Solstice "Uncover Mode: Path Find": mine the nearest exposed block next to an unexposed ore first
        if (uncoverModeValue.choiceName == "Path Find") {
            var ore: Vector3i? = null
            var oreDist = Float.MAX_VALUE
            for (x in -r..r) for (y in -r..r) for (z in -r..r) {
                val p = Vector3i.from(center.x + x, center.y + y, center.z + z)
                val id = session.theWorld.getBlockAt(p).identifier
                if (!isSelectedOre(id)) continue
                val d = pos.distance(p.x + 0.5f, p.y + 0.5f, p.z + 0.5f)
                if (d <= rangeValue && d < oreDist) { oreDist = d; ore = p }
            }
            val orePos = ore ?: return null
            val ur = uncoverRangeValue
            var bestUncover: Vector3i? = null
            var bestDist = Float.MAX_VALUE
            for (x in -ur..ur) for (y in -ur..ur) for (z in -ur..ur) {
                val p = orePos.add(x, y, z)
                if (p == orePos) continue
                val id = session.theWorld.getBlockAt(p).identifier
                if (id == "minecraft:air" || id == "minecraft:unknown") continue
                if (exposedFace(session, p) == null) continue
                val d = pos.distance(p.x + 0.5f, p.y + 0.5f, p.z + 0.5f) + orePos.distance(p)
                if (d < bestDist) { bestDist = d; bestUncover = p }
            }
            return bestUncover
        }
        return null
    }

    private fun selectBestTool() {
        val inv = session.thePlayer.inventory
        val limit = if (hotbarOnlyValue) 8 else 35
        var bestSlot = -1
        var bestTier = -1
        for (i in 0..limit) {
            val id = inv.content[i].definition?.identifier ?: continue
            if (!id.contains("pickaxe")) continue
            val tier = when {
                id.contains("netherite") -> 6
                id.contains("diamond") -> 5
                id.contains("iron") -> 4
                id.contains("gold") -> 3
                id.contains("stone") -> 2
                id.contains("wood") -> 1
                else -> 0
            }
            if (tier > bestTier) { bestTier = tier; bestSlot = i }
        }
        if (bestSlot < 0) return
        if (bestSlot > 8) {
            inv.moveItem(bestSlot, inv.heldItemSlot, inv, session)
            return
        }
        if (inv.heldItemSlot != bestSlot) {
            inv.selectHotbarSlot(session, bestSlot)
        }
    }

    private fun swing() {
        if (!swingValue) return
        if (swingModeValue.choiceName == "Silent") {
            session.sendPacket(AnimatePacket().apply {
                action = AnimatePacket.Action.SWING_ARM
                runtimeEntityId = session.thePlayer.runtimeEntityId
            })
        } else {
            session.thePlayer.swing()
        }
    }

    private fun stopMining() {
        val p = currentPos
        if (mining && p != null) {
            session.thePlayer.blockAction(PlayerBlockActionData().apply {
                action = PlayerActionType.ABORT_BREAK
                blockPosition = p
                face = currentFace
            })
        }
        currentPos = null
        mining = false
        progress = 0f
    }

    override fun onDisable() {
        super.onDisable()
        stopMining()
    }

    private val handleTick = handle<EventTick> { event ->
        val session = event.session
        val player = session.thePlayer
        if (onGroundValue && !player.onGround) return@handle

        val target = currentPos?.takeIf { pos ->
            val b = session.theWorld.getBlockAt(pos)
            !b.isAir() && b.identifier != "minecraft:unknown" &&
                player.vec3Position.distance(pos.x + 0.5f, pos.y + 0.5f, pos.z + 0.5f) <= rangeValue + 1f
        }
        if (target == null) {
            stopMining()
            val found = findTarget(session) ?: return@handle
            currentPos = found
            val block = session.theWorld.getBlockAt(found)
            currentFace = exposedFace(session, found)?.opposite ?: 1
            breakTime = (if (calcModeValue.choiceName == "Dynamic") MineUtils.calculateBreakTime(session, block) else 20).toFloat().coerceAtLeast(1f)
            progress = 0f
            mining = true
            selectBestTool()
            if (flareonV2Value && rotationModeValue.choiceName == "Normal") {
                player.silentRotation = toRotation(player.vec3Position, found.toVector3f())
            }
            player.blockAction(PlayerBlockActionData().apply {
                action = PlayerActionType.START_BREAK
                blockPosition = found
                face = currentFace
            })
            swing()
            return@handle
        }

        progress += destroySpeedValue * (if (calcModeValue.choiceName == "Normal") 1f else 1f)
        if (progress >= breakTime) {
            player.blockAction(PlayerBlockActionData().apply {
                action = PlayerActionType.STOP_BREAK
                blockPosition = target
                face = currentFace
            })
            if (flareonV2Value) player.silentRotation = toRotation(player.vec3Position, target.toVector3f())
            swing()
            session.theWorld.setBlockIdAt(target.x, target.y, target.z, session.blockMapping.airId)
            currentPos = null
            mining = false
            progress = 0f
            return@handle
        }
        player.blockAction(PlayerBlockActionData().apply {
            action = PlayerActionType.CONTINUE_BREAK
            blockPosition = target
            face = currentFace
        })
        if (swingValue && System.currentTimeMillis() - lastSwing >= 200) {
            lastSwing = System.currentTimeMillis()
            swing()
        }
    }

    override fun getSettingDisplay(): String = uncoverModeValue.choiceName

    private object UncoverNone : Choice("None")
    private object UncoverPathFind : Choice("Path Find")
    private object CalcNormal : Choice("Normal")
    private object CalcDynamic : Choice("Dynamic")
    private object PriorityHigh : Choice("High")
    private object PriorityMedium : Choice("Medium")
    private object PriorityLow : Choice("Low")
    private object RotationNormal : Choice("Normal")
    private object SwingNormal : Choice("Normal")
    private object SwingSilent : Choice("Silent")
}
