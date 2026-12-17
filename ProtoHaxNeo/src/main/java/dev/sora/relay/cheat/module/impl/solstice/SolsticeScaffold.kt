package dev.sora.relay.cheat.module.impl.solstice

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.value.Choice
import dev.sora.relay.game.event.EventPacketOutbound
import dev.sora.relay.game.event.EventTick
import dev.sora.relay.game.registry.blockIdentifier
import dev.sora.relay.game.registry.isAir as isAirBlock
import dev.sora.relay.game.registry.isBlock
import dev.sora.relay.game.utils.Rotation
import dev.sora.relay.game.utils.constants.EnumFacing
import dev.sora.relay.game.utils.toRotation
import dev.sora.relay.game.utils.toVector3f
import dev.sora.relay.game.utils.toVector3iFloor
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.math.vector.Vector3i
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerId
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerHotbarPacket
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.PI

class SolsticeScaffold : CheatModule("Solstice Scaffold", "Solstice 自动搭路", CheatCategory.SOLSTICE) {
    override val displayName: String get() = "Scaffold"

    private val placesValue by floatValue("Places", 1f, 0f..20f)
    private val rangeValue by floatValue("Range", 5f, 0f..10f)
    private val extendValue by intValue("Extend", 3, 0..10)
    private val rotateModeValue by choiceValue("Rotate Mode", arrayOf(
        RotateNone, RotateNormal, RotateDown, RotateBackwards
    ), RotateNormal)
    private val flickModeValue by choiceValue("Flick Mode", arrayOf(FlickNone, FlickCombat, FlickAlways), FlickCombat)
    private val placementValue by choiceValue("Placement", arrayOf(PlacementNormal, PlacementFlareon), PlacementNormal)
    private val switchModeValue by choiceValue("Switch Mode", arrayOf(SwitchNone, SwitchFull, SwitchFake, SwitchSpoof), SwitchFull)
    private val switchPriorityValue by choiceValue("Switch Prio", arrayOf(PriorityFirst, PriorityHighest), PriorityFirst)
    private val hotbarOnlyValue by boolValue("Hotbar Only", false)
    private val towerModeValue by choiceValue("Tower Mode", arrayOf(
        TowerVanilla, TowerVelocity, TowerClip, TowerTimer
    ), TowerVanilla)
    private val towerSpeedValue by floatValue("Tower Speed", 8.5f, 0f..20f)
    private val timerSpeedValue by floatValue("Timer Speed", 20f, 20f..80f)
    private val fallDistanceCheckValue by boolValue("Fall Distance Check", false)
    private val allowMovementValue by boolValue("Allow Movement", false)
    private val hudStyleValue by choiceValue("HUD Style", arrayOf(HudNone, HudSolstice), HudSolstice)
    private val avoidUnderplaceValue by boolValue("Avoid Underplace", false)
    private val fastClutchValue by boolValue("Fast Clutch", false)
    private val clutchFallDistValue by floatValue("Clutch Fall Dist", 3f, 0f..20f)
    private val clutchPlacesValue by floatValue("Clutch Places", 1f, 0f..20f)
    private val lockYValue by boolValue("Lock Y", false)
    private val swingValue by boolValue("Swing", false)
    private val diagonalValue by boolValue("Diagonal bypass", false)
    private val firstEventValue by boolValue("First Event", false)
    private val clickPositionValue by choiceValue("Click Position", arrayOf(ClickNormal, ClickBedrock), ClickNormal)

    private var launchY = 0f
    private var lastSlot = -1
    private var lastSwitchTime = 0L

    override fun onEnable() {
        super.onEnable()
        launchY = floor(session.thePlayer.vec3PositionFeet.y).toFloat()
        lastSlot = session.thePlayer.inventory.heldItemSlot
    }

    override fun onDisable() {
        super.onDisable()
        lastSlot = -1
        lastSwitchTime = 0L
    }

    private fun findBlockSlot(hotbarOnly: Boolean): Int? {
        val inv = session.thePlayer.inventory
        val range = if (hotbarOnly) 0..8 else 0..35
        return range.firstOrNull { i -> inv.content[i].isBlock() }
    }

    private fun ensureBlockInHand(): Boolean {
        val inv = session.thePlayer.inventory
        if (inv.hand.isBlock()) return true
        val slot = findBlockSlot(hotbarOnlyValue) ?: return false
        if (slot <= 8) {
            inv.selectHotbarSlot(session, slot)
            return inv.hand.isBlock()
        } else {
            // 背包槽位需先通过服务器授权的物品移动请求移到当前快捷栏；下个 tick 再判断结果，避免重复请求。
            inv.moveItem(slot, inv.heldItemSlot, inv, session)
            return inv.hand.isBlock()
        }
    }

    private fun findPlacePos(): Pair<Vector3i, EnumFacing>? {
        val player = session.thePlayer
        val world = session.theWorld
        val air = session.blockMapping.airId
        val feet = player.vec3PositionFeet.toVector3iFloor()
        val startY = if (lockYValue) launchY.toInt() else floor(player.vec3PositionFeet.y).toInt()
        launchY = if (lockYValue) launchY else startY.toFloat()
        val base = Vector3i.from(floor(player.posX).toInt(), startY - 1, floor(player.posZ).toInt())
        val yaw = Math.toRadians(player.rotationYaw.toDouble())
        val mx = -sin(yaw)
        val mz = cos(yaw)

        val candidates = mutableListOf<Vector3i>()
        candidates.add(base)
        for (i in 1..extendValue) {
            candidates.add(Vector3i.from(base.x + (mx * i).toInt(), base.y, base.z + (mz * i).toInt()))
        }
        for (candidate in candidates) {
            if (!world.getBlockAt(candidate).isAirBlock()) continue
            for (facing in EnumFacing.values()) {
                val support = candidate.sub(facing.unitVector)
                if (!world.getBlockAt(support).isAirBlock()) {
                    return candidate to facing
                }
            }
        }
        return null
    }

    private val handleTick = handle<EventTick> { event ->
        val player = event.session.thePlayer
        if (!ensureBlockInHand()) return@handle

        val jump = player.inputData.contains(PlayerAuthInputData.JUMP_DOWN) ||
            player.inputData.contains(PlayerAuthInputData.WANT_UP) || player.inputData.contains(PlayerAuthInputData.JUMPING)
        val placeCount = if (fastClutchValue && player.motionY < -clutchFallDistValue) clutchPlacesValue.toInt() else placesValue.toInt()

        if (jump && towerModeValue.choiceName != "Vanilla") {
            val spd = towerSpeedValue / 10f
            when (towerModeValue.choiceName) {
                "Velocity", "Clip", "Timer" -> {
                    session.thePlayer.setMotion(0f, spd, 0f)
                }
            }
            if (towerModeValue.choiceName == "Clip" && launchY > 0f) {
                session.thePlayer.teleport(player.posX, player.posY + spd, player.posZ)
            }
        }

        var placed = 0
        while (placed < placeCount.coerceAtLeast(1)) {
            val (target, facing) = findPlacePos() ?: break
            if (avoidUnderplaceValue && facing == EnumFacing.DOWN) break
            val rot = toRotation(player.vec3Position, target.sub(facing.unitVector).toVector3f())
            val rotateName = rotateModeValue.choiceName
            if (rotateName != "None") {
                val pitch = if (rotateName == "Down") 90f else rot.pitch
                val yaw = if (rotateName == "Backwards") rot.yaw + 180f else rot.yaw
                player.silentRotation = Rotation(pitch, yaw)
            }
            player.placeBlock(target, facing)
            lastSwitchTime = System.currentTimeMillis()
            if (swingValue) player.swing()
            placed++
        }
    }

    private val handleOutbound = handle<EventPacketOutbound> { event ->
        if (event.packet is PlayerAuthInputPacket) {
            if (clickPositionValue.choiceName == "Bedrock" && event.packet.itemUseTransaction != null) {
                val t = event.packet.itemUseTransaction
                if (t.actionType == 0) {
                    t.clickPosition = Vector3f.from(0.5f, 0f, 0.5f)
                }
            }
        }
    }

    override fun getSettingDisplay(): String = rotateModeValue.choiceName

    private object RotateNone : Choice("None")
    private object RotateNormal : Choice("Normal")
    private object RotateDown : Choice("Down")
    private object RotateBackwards : Choice("Backwards")
    private object FlickNone : Choice("None")
    private object FlickCombat : Choice("Combat")
    private object FlickAlways : Choice("Always")
    private object PlacementNormal : Choice("Normal")
    private object PlacementFlareon : Choice("Flareon")
    private object SwitchNone : Choice("None")
    private object SwitchFull : Choice("Full")
    private object SwitchFake : Choice("Fake")
    private object SwitchSpoof : Choice("Spoof")
    private object PriorityFirst : Choice("First")
    private object PriorityHighest : Choice("Highest")
    private object TowerVanilla : Choice("Vanilla")
    private object TowerVelocity : Choice("Velocity")
    private object TowerClip : Choice("Clip")
    private object TowerTimer : Choice("Timer")
    private object HudNone : Choice("None")
    private object HudSolstice : Choice("Solstice")
    private object ClickNormal : Choice("Normal")
    private object ClickBedrock : Choice("Bedrock")
}
