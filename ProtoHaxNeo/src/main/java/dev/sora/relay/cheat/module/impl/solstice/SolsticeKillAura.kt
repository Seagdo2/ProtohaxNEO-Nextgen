package dev.sora.relay.cheat.module.impl.solstice

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.module.impl.combat.ModuleAntiBot.isBot
import dev.sora.relay.cheat.module.impl.combat.ModuleTeams.isTeammate
import dev.sora.relay.cheat.value.Choice
import dev.sora.relay.game.entity.Entity
import dev.sora.relay.game.entity.EntityPlayer
import dev.sora.relay.game.entity.EntityPlayerSP
import dev.sora.relay.game.event.EventPacketOutbound
import dev.sora.relay.game.event.EventTick
import dev.sora.relay.game.inventory.PlayerInventory
import dev.sora.relay.game.registry.itemDefinition
import dev.sora.relay.game.utils.Rotation
import dev.sora.relay.game.utils.constants.Attribute
import dev.sora.relay.game.utils.toRotation
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerId
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerHotbarPacket

/**
 * Solstice Combat/Aura 移植版（v1.4.0）。
 *
 * 逻辑参考 refs/Solstice-Source/.../Combat/Aura.cpp：
 *  - Single / Multi / Switch 目标模式
 *  - Earliest / Synched 攻击模式；Synched 会把攻击对齐到下一帧 PlayerAuthInput 发送
 *  - Normal / Flick 静默旋转；通过 ProtoHax 的 silentRotation / PlayerAuthInput 发包链路
 *  - SwitchMode None / Full / Spoof 快捷栏切换
 *  - BypassMode None / FlareonV2 / Raycast（1.26.70 服务端权威移动下的视线/遮挡适配）
 *  - APS / 随机 APS / 动态范围 / 穿墙 / 挥臂 / 挥臂延迟 / 快捷栏武器
 */
class SolsticeKillAura : CheatModule("Solstice KillAura", "Solstice 杀戮光环", CheatCategory.SOLSTICE) {

    override val displayName: String get() = "KillAura"

    private val modeValue by choiceValue("Mode", arrayOf(Single, Multi, Switch), Switch)
    private val attackModeValue by choiceValue("Attack Mode", arrayOf(Earliest, Synched), Earliest)
    private val rotateModeValue by choiceValue("Rotate Mode", arrayOf(NoRotate, NormalRotate, FlickRotate), NormalRotate)
    private val headYawValue by boolValue("Head Yaw", false)
    private val switchModeValue by choiceValue("Switch Mode", arrayOf(SwitchNone, SwitchFull, SwitchSpoof), SwitchNone)
    private val bypassModeValue by choiceValue("Bypass Mode", arrayOf(BypassNone, BypassFlareonV2, BypassRaycast), BypassRaycast)
    private val hotbarOnlyValue by boolValue("Hotbar Only", false)
    private val fistFriendsValue by boolValue("Fist Friends", false)
    private val rangeValue by floatValue("Range", 5f, 0f..10f)
    private val dynamicRangeValue by boolValue("Dynamic Range", false)
    private val dynamicValue by floatValue("Dynamic Value", 3f, 0f..10f)
    private val randomizeApsValue by boolValue("Randomize APS", false)
    private val apsValue by floatValue("APS", 10f, 1f..30f)
    private val apsMinValue by floatValue("APS Min", 10f, 1f..30f)
    private val apsMaxValue by floatValue("APS Max", 20f, 1f..30f)
    private val attackThroughWallsValue by boolValue("Attack Through Walls", true)
    private val swingValue by boolValue("Swing", true)
    private val swingDelayValue by boolValue("Swing Delay", false)
    private val swingDelayValueValue by floatValue("Swing Delay Value", 0.5f, 0.05f..2f)

    private val lastAttacks = HashMap<Long, Long>()
    @Volatile private var lastAttackTime = 0L
    @Volatile private var lastSwingTime = 0L
    @Volatile private var lastTarget: Entity? = null
    @Volatile private var pendingSynchedTarget: Entity? = null
    @Volatile private var flickTarget: Entity? = null
    @Volatile private var flickPending = false

    override fun onEnable() {
        super.onEnable()
        lastAttacks.clear()
        lastAttackTime = 0L
        lastSwingTime = 0L
        lastTarget = null
        pendingSynchedTarget = null
        flickTarget = null
        session.targetName = "None"
    }

    override fun onDisable() {
        super.onDisable()
        session.thePlayer.silentRotation = null
        pendingSynchedTarget = null
        flickTarget = null
        lastTarget = null
        session.targetName = "None"
    }

    private val handleTick = handle<EventTick> { event ->
        val session = event.session
        val player = session.thePlayer
        if (!player.isAliveEntity()) return@handle

        val moving = player.isHorizontallyMove()
        val range = if (dynamicRangeValue && !moving) dynamicValue else rangeValue
        val rangeSq = range * range

        val candidates = session.theWorld.entityMap.values
            .filterIsInstance<EntityPlayer>()
            .filter { it !== player && it.isAliveEntity() }
            .filter { it.distanceSq(player) <= rangeSq }
            .filter { entity ->
                if (attackThroughWallsValue) true else hasLineOfSight(player, entity)
            }
            .filter { entity ->
                if (!entity.isBot() && !entity.isTeammate()) true
                else fistFriendsValue && !entity.isBot()
            }
            .toMutableList()

        if (candidates.isEmpty()) {
            lastTarget = null
            session.targetName = "None"
            return@handle
        }

        if (modeValue.choiceName == "Switch") {
            candidates.sortBy { lastAttacks[it.runtimeEntityId] ?: 0L }
        } else if (modeValue.choiceName == "Multi") {
            candidates.sortBy { it.distanceSq(player) }
        } else {
            candidates.sortBy { it.distanceSq(player) }
        }

        val attackTarget = if (bypassModeValue.choiceName == "Raycast") {
            candidates.firstOrNull { hasLineOfSight(player, it) } ?: candidates.first()
        } else candidates.first()

        lastTarget = attackTarget
        session.targetName = attackTarget.metadata[org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes.NAME]?.toString() ?: "Target"

        if (rotateModeValue.choiceName == "Normal") {
            applySilentRotation(player, attackTarget)
        }

        val now = System.currentTimeMillis()
        val aps = if (randomizeApsValue) {
            val lo = apsMinValue.coerceAtLeast(0.1f)
            val hi = apsMaxValue.coerceAtLeast(lo + 0.1f)
            lo + (hi - lo) * Math.random().toFloat()
        } else apsValue.coerceAtLeast(0.1f)
        val delay = (1000f / aps).toLong()

        if (now - lastAttackTime < delay) return@handle

        if (attackModeValue.choiceName == "Synched") {
            // 下一次 PlayerAuthInput 发包时与旋转一起发送（适配 1.26.70 客户端输入包）
            pendingSynchedTarget = attackTarget
            flickTarget = attackTarget
            flickPending = rotateModeValue.choiceName == "Flick"
            return@handle
        }

        val targets = if (modeValue.choiceName == "Multi") candidates else listOf(attackTarget)
        for (target in targets) {
            if (now - lastAttackTime < delay) break
            if (rotateModeValue.choiceName == "Flick") {
                flickTarget = target
                flickPending = true
            }
            performAttack(player, target)
            lastAttackTime = System.currentTimeMillis()
            lastAttacks[target.runtimeEntityId] = lastAttackTime
            if (modeValue.choiceName != "Multi") break
        }
    }

    private val handleOutbound = handle<EventPacketOutbound> { event ->
        val packet = event.packet
        val player = session.thePlayer
        val currentTarget = pendingSynchedTarget ?: lastTarget

        if (packet is PlayerAuthInputPacket) {
            if (currentTarget != null && rotateModeValue.choiceName != "None" && player.isAliveEntity()) {
                val rot = computeRotation(player, currentTarget)
                val yaw = if (headYawValue) rot.yaw + 90f else rot.yaw
                val headYaw = if (headYawValue) packet.rotation.z + 90f else packet.rotation.z
                if (rotateModeValue.choiceName == "Flick" && flickPending || rotateModeValue.choiceName == "Normal" || pendingSynchedTarget != null) {
                    packet.rotation = Vector3f.from(rot.pitch, yaw, headYaw)
                    if (rotateModeValue.choiceName == "Flick") flickPending = false
                }
            }
            val pending = pendingSynchedTarget
            if (pending != null) {
                pendingSynchedTarget = null
                if (pending.isAliveEntity()) {
                    performAttack(player, pending)
                    lastAttackTime = System.currentTimeMillis()
                    lastAttacks[pending.runtimeEntityId] = lastAttackTime
                }
            }
        } else if (packet is MovePlayerPacket) {
            if (currentTarget != null && rotateModeValue.choiceName == "Flick" && flickPending && player.isAliveEntity()) {
                val rot = computeRotation(player, currentTarget)
                packet.rotation = Vector3f.from(rot.pitch, rot.yaw, packet.rotation.z)
                flickPending = false
            }
        }
    }

    private fun Entity.isAliveEntity(): Boolean = (attributes[Attribute.HEALTH]?.value ?: 20f) > 0f

    private fun applySilentRotation(player: EntityPlayerSP, target: Entity) {
        val rot = computeRotation(player, target)
        player.silentRotation = Rotation(rot.yaw, rot.pitch)
    }

    private fun aimPoint(target: Entity): Vector3f {
        // EntityPlayer.vec3Position 已是眼睛高度（posY = 脚 + 1.62），不能给视角再叠加 1.62；
        // 玩家瞄准头部/上胸，普通实体按碰撞箱中心做小偏移。
        return if (target is EntityPlayer) {
            target.vec3Position.add(0f, 0.1f, 0f)
        } else {
            target.vec3Position.add(0f, 0.5f, 0f)
        }
    }

    private fun computeRotation(player: EntityPlayerSP, target: Entity): Rotation {
        return toRotation(player.vec3Position, aimPoint(target))
    }

    private fun performAttack(player: EntityPlayerSP, target: Entity) {
        val inv = player.inventory
        val originalSlot = inv.heldItemSlot
        val switchMode = switchModeValue.choiceName
        var swordSlot = if (switchMode == "None") originalSlot else findSwordSlot(inv, 0 until 9)
        if (switchMode != "None" && swordSlot == -1 && !hotbarOnlyValue) {
            // Hotbar Only 未开启时，允许把背包中的最佳剑移到当前快捷栏槽位
            val invSlot = findSwordSlot(inv, 9 until 36)
            if (invSlot != -1) {
                inv.moveItem(invSlot, originalSlot, inv, session)
                swordSlot = originalSlot
            }
        }
        if (switchMode != "None" && swordSlot != -1 && swordSlot != originalSlot) {
            selectHotbarSlot(originalSlot, swordSlot)
        }

        val swingNow = swingValue && (!swingDelayValue || System.currentTimeMillis() - lastSwingTime >= (swingDelayValueValue * 1000f).toLong())
        if (swingNow) {
            player.swing(EntityPlayerSP.SwingMode.BOTH)
            lastSwingTime = System.currentTimeMillis()
        }
        // 统一由上面的 Swing/Swing Delay 控制挥臂，attackEntity 不再重复发送 Animate。
        player.attackEntity(target, EntityPlayerSP.SwingMode.NONE, false, false)

        if (switchMode == "Spoof" && inv.heldItemSlot != originalSlot) {
            selectHotbarSlot(inv.heldItemSlot, originalSlot)
        }
    }

    private fun selectHotbarSlot(from: Int, to: Int) {
        session.thePlayer.inventory.selectHotbarSlot(session, to)
    }

    private fun findSwordSlot(inv: PlayerInventory, range: IntRange): Int {
        var best = -1
        var bestScore = 0
        for (i in range) {
            val item = inv.content[i]
            if (item == ItemData.AIR) continue
            val id = item.itemDefinition?.identifier?.lowercase() ?: continue
            if (!id.contains("sword")) continue
            val score = when {
                id.contains("netherite") -> 6
                id.contains("diamond") -> 5
                id.contains("iron") -> 4
                id.contains("stone") -> 3
                id.contains("golden") -> 2
                id.contains("wooden") -> 1
                else -> 1
            }
            if (score > bestScore) {
                bestScore = score
                best = i
            }
        }
        return best
    }

    private fun hasLineOfSight(player: EntityPlayerSP, target: Entity): Boolean {
        val from = player.vec3Position
        val to = aimPoint(target)
        val dx = to.x - from.x
        val dy = to.y - from.y
        val dz = to.z - from.z
        val steps = kotlin.math.ceil(kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) * 4f).toInt().coerceAtLeast(2)
        for (i in 1 until steps) {
            val t = i.toFloat() / steps
            val x = kotlin.math.floor(from.x + dx * t).toInt()
            val y = kotlin.math.floor(from.y + dy * t).toInt()
            val z = kotlin.math.floor(from.z + dz * t).toInt()
            val id = session.theWorld.getBlockAt(x, y, z).identifier
            if (id != "minecraft:air" && id != "minecraft:unknown" && id != "minecraft:cave_air" && id != "minecraft:void_air" && id != "minecraft:short_grass" && id != "minecraft:tall_grass") {
                return false
            }
        }
        return true
    }

    override fun getSettingDisplay(): String = modeValue.choiceName

    private object Single : Choice("Single")
    private object Multi : Choice("Multi")
    private object Switch : Choice("Switch")
    private object Earliest : Choice("Earliest")
    private object Synched : Choice("Synched")
    private object NoRotate : Choice("None")
    private object NormalRotate : Choice("Normal")
    private object FlickRotate : Choice("Flick")
    private object SwitchNone : Choice("None")
    private object SwitchFull : Choice("Full")
    private object SwitchSpoof : Choice("Spoof")
    private object BypassNone : Choice("None")
    private object BypassFlareonV2 : Choice("FlareonV2")
    private object BypassRaycast : Choice("Raycast")
}
