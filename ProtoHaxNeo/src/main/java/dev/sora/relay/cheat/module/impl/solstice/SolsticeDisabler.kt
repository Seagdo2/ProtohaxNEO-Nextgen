package dev.sora.relay.cheat.module.impl.solstice

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.value.Choice
import dev.sora.relay.game.event.EventPacketOutbound
import dev.sora.relay.game.event.EventTick
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.protocol.bedrock.data.InputMode
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket
import org.cloudburstmc.protocol.bedrock.packet.NetworkStackLatencyPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random

class SolsticeDisabler : CheatModule("Solstice Disabler", "Solstice 反作弊禁用", CheatCategory.SOLSTICE) {
    override val displayName: String get() = "Disabler"

    private val modeValue by choiceValue("Mode", arrayOf(
        Flareon, Sentinel, Lifeboat, Custom, BDSPrediction, SentinelFull
    ), Flareon)
    private val typeValue by choiceValue("Disabler Type", arrayOf(PingSpoof, PingHolder), PingSpoof)
    private val randomizeValue by boolValue("Randomize Delay", true)
    private val delayValue by intValue("Delay", 10000, 0..100000)
    private val minDelayValue by intValue("Min Delay", 6000, 0..100000)
    private val maxDelayValue by intValue("Max Delay", 10000, 0..100000)
    private val interactValue by boolValue("Interact", false)
    private val cancelValue by boolValue("Cancel", false)
    private val glideValue by boolValue("Glide", false)
    private val onGroundSpoofValue by boolValue("On Ground Spoof", false)
    private val inputSpoofValue by boolValue("Input Spoof", false)
    private val clickPosFixValue by boolValue("Click Pos Fix", false)
    private val flushIntervalValue by intValue("Latency Flush Interval", 10, 0..100)

    private data class PendingLatency(val packet: NetworkStackLatencyPacket, val sendAt: Long)
    // 出站线程与 EventTick 线程都会访问，使用并发队列避免并发修改/栈溢出式重入。
    private val pendingLatencies = ConcurrentLinkedQueue<PendingLatency>()
    private val latencyTimestamps = ConcurrentLinkedQueue<Long>()
    private var tickCounter = 0
    private var jumpTicks = 0
    private var clientTicks = 0L
    private var firstAttackedEntity = 0L

    private fun getDelay(): Long = if (randomizeValue) {
        Random.nextLong(minDelayValue.coerceAtLeast(0).toLong(), maxDelayValue.coerceAtLeast(minDelayValue).toLong() + 1)
    } else delayValue.toLong()

    override fun onEnable() {
        super.onEnable()
        pendingLatencies.clear()
        latencyTimestamps.clear()
        tickCounter = 0
        jumpTicks = 0
        clientTicks = 0L
        firstAttackedEntity = 0L
    }

    override fun onDisable() {
        super.onDisable()
        if (session.netSessionInitialized) {
            while (true) {
                val pending = pendingLatencies.poll() ?: break
                // 绕过 EventPacketOutbound，避免 Flareon 处理器再次拦截自己刷出的延迟包。
                session.netSession.outboundPacket(pending.packet)
            }
        } else {
            pendingLatencies.clear()
        }
        latencyTimestamps.clear()
    }

    private val handleOutbound = handle<EventPacketOutbound> { event ->
        val packet = event.packet
        when (modeValue.choiceName) {
            "Flareon" -> {
                if (packet is NetworkStackLatencyPacket) {
                    if (typeValue.choiceName == "PingHolder") {
                        event.cancel()
                    } else {
                        val delay = getDelay()
                        packet.timestamp -= delay
                        pendingLatencies.add(PendingLatency(packet, System.currentTimeMillis() + delay))
                        event.cancel()
                    }
                }
            }
            "Sentinel" -> {
                if (packet is PlayerAuthInputPacket) {
                    packet.inputData.addAll(listOf(
                        PlayerAuthInputData.START_GLIDING, PlayerAuthInputData.JUMPING,
                        PlayerAuthInputData.WANT_UP, PlayerAuthInputData.JUMP_DOWN,
                        PlayerAuthInputData.START_JUMPING,
                        PlayerAuthInputData.SPRINT_DOWN, PlayerAuthInputData.SPRINTING,
                        PlayerAuthInputData.START_SPRINTING
                    ))
                    packet.inputData.removeAll(listOf(
                        PlayerAuthInputData.STOP_GLIDING, PlayerAuthInputData.STOP_SPRINTING,
                        PlayerAuthInputData.SNEAK_DOWN, PlayerAuthInputData.SNEAKING,
                        PlayerAuthInputData.START_SNEAKING
                    ))
                    val original = packet.clone()
                    val outlier1 = packet.clone().apply {
                        tick = clientTicks++
                        position = Vector3f.from(Int.MAX_VALUE.toFloat(), Int.MAX_VALUE.toFloat(), Int.MAX_VALUE.toFloat())
                    }
                    val outlier2 = packet.clone().apply {
                        tick = clientTicks++
                        position = Vector3f.from(-Int.MAX_VALUE.toFloat(), -Int.MAX_VALUE.toFloat(), -Int.MAX_VALUE.toFloat())
                    }
                    original.tick = clientTicks++
                    // 直接走 netSession.outboundPacket，必须绕过 EventPacketOutbound；
                    // 否则 session.sendPacket 会递归回到本处理器导致 StackOverflowError。
                    session.netSession.outboundPacket(outlier1)
                    session.netSession.outboundPacket(outlier2)
                    session.netSession.outboundPacket(original)
                    event.cancel()
                } else if (packet is NetworkStackLatencyPacket) {
                    event.cancel()
                } else if (packet is InventoryTransactionPacket && packet.actionType == 1) {
                    if (firstAttackedEntity == 0L) firstAttackedEntity = packet.runtimeEntityId
                    else if (packet.runtimeEntityId != firstAttackedEntity) event.cancel()
                }
            }
            "Lifeboat" -> {
                if (packet is PlayerAuthInputPacket && (!session.thePlayer.onGround || packet.inputData.contains(PlayerAuthInputData.JUMPING))) {
                    packet.inputData.removeAll(setOf(
                        PlayerAuthInputData.JUMPING, PlayerAuthInputData.WANT_UP,
                        PlayerAuthInputData.JUMP_DOWN, PlayerAuthInputData.START_JUMPING
                    ))
                    packet.inputData.addAll(setOf(PlayerAuthInputData.JUMPING, PlayerAuthInputData.WANT_UP, PlayerAuthInputData.JUMP_DOWN))
                    val targetY = packet.position.y - 1f
                    if (jumpTicks < 11) {
                        packet.inputData.add(PlayerAuthInputData.START_JUMPING)
                        jumpTicks++
                    } else {
                        packet.inputData.remove(PlayerAuthInputData.START_JUMPING)
                        jumpTicks = 0
                    }
                    val perc = jumpTicks / 11f
                    packet.position = Vector3f.from(packet.position.x, packet.position.y + (targetY - packet.position.y) * perc, packet.position.z)
                }
            }
            "Custom" -> {
                if (packet is PlayerAuthInputPacket) {
                    if (glideValue) {
                        packet.inputData.add(PlayerAuthInputData.START_GLIDING)
                        packet.inputData.remove(PlayerAuthInputData.STOP_GLIDING)
                    }
                    if (onGroundSpoofValue) {
                        packet.delta = Vector3f.from(packet.delta.x, -0.0784000015258789f, packet.delta.z)
                    }
                    if (inputSpoofValue && packet.inputMode == InputMode.MOUSE) {
                        packet.inputMode = InputMode.TOUCH
                    }
                } else if (packet is NetworkStackLatencyPacket && cancelValue) {
                    event.cancel()
                } else if (packet is InventoryTransactionPacket) {
                    if (clickPosFixValue && packet.actionType == 0) {
                        val cp = packet.clickPosition
                        packet.clickPosition = Vector3f.from(
                            if (cp.x == 0.5f) Random.nextFloat() * 0.98f - 0.49f else cp.x,
                            if (cp.y == 0.5f) Random.nextFloat() * 0.98f - 0.49f else cp.y,
                            if (cp.z == 0.5f) Random.nextFloat() * 0.98f - 0.49f else cp.z
                        )
                    }
                    if (interactValue && packet.actionType == 1) {
                        session.netSession.outboundPacket(org.cloudburstmc.protocol.bedrock.packet.InteractPacket().apply {
                            action = org.cloudburstmc.protocol.bedrock.packet.InteractPacket.Action.INTERACT
                            runtimeEntityId = packet.runtimeEntityId
                        })
                    }
                }
            }
            "BDS Prediction" -> {
                if (packet is PlayerAuthInputPacket) {
                    packet.inputData.add(PlayerAuthInputData.START_SNEAKING)
                    if (!packet.inputData.contains(PlayerAuthInputData.SNEAKING)) {
                        packet.inputData.add(PlayerAuthInputData.STOP_SNEAKING)
                    }
                }
            }
            "Sentinel Full" -> {
                if (packet is NetworkStackLatencyPacket) {
                    latencyTimestamps.add(packet.timestamp)
                    event.cancel()
                }
            }
        }
    }

    private val handleTick = handle<EventTick> { event ->
        val now = System.currentTimeMillis()
        while (true) {
            val pending = pendingLatencies.peek() ?: break
            if (pending.sendAt > now) break
            pendingLatencies.poll()
            if (session.netSessionInitialized) session.netSession.outboundPacket(pending.packet)
        }
        if (modeValue.choiceName == "Sentinel Full") {
            tickCounter++
            if (tickCounter >= flushIntervalValue.coerceAtLeast(1) * 100) {
                tickCounter = 0
                val drained = ArrayList<Long>()
                while (true) drained.add(latencyTimestamps.poll() ?: break)
                drained.forEach { ts ->
                    // 直接出站，避免被本模块再次捕获后重复入队。
                    session.netSession.outboundPacket(NetworkStackLatencyPacket().apply {
                        timestamp = ts
                        isFromServer = false
                    })
                }
            }
        }
    }

    override fun getSettingDisplay(): String = modeValue.choiceName

    private object Flareon : Choice("Flareon")
    private object Sentinel : Choice("Sentinel")
    private object Lifeboat : Choice("Lifeboat")
    private object Custom : Choice("Custom")
    private object BDSPrediction : Choice("BDS Prediction")
    private object SentinelFull : Choice("Sentinel Full")
    private object PingSpoof : Choice("Ping Spoof")
    private object PingHolder : Choice("Ping Holder")
}
