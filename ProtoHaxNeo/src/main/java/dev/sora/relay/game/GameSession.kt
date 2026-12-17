package dev.sora.relay.game

import dev.sora.relay.game.entity.EntityPlayerSP
import dev.sora.relay.game.event.*
import dev.sora.relay.game.management.BlobCacheManager
import dev.sora.relay.game.registry.BlockMapping
import dev.sora.relay.game.registry.ItemMapping
import dev.sora.relay.game.utils.ensureValidItemUseDefaults
import dev.sora.relay.game.registry.LegacyBlockMapping
import dev.sora.relay.game.world.WorldClient
import dev.sora.relay.session.MinecraftRelayPacketListener
import dev.sora.relay.session.MinecraftRelaySession
import dev.sora.relay.utils.logInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.math.vector.Vector3i
import org.cloudburstmc.protocol.bedrock.data.AuthoritativeMovementMode
import org.cloudburstmc.protocol.bedrock.data.PlayerActionType
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType
import org.cloudburstmc.protocol.bedrock.packet.*
import org.cloudburstmc.protocol.common.SimpleDefinitionRegistry
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class GameSession : MinecraftRelayPacketListener {

	val eventManager = EventManager()

	var chineseMode = false

    val thePlayer = EntityPlayerSP(this, eventManager)
    val theWorld = WorldClient(this, eventManager)

	var movementMode : AuthoritativeMovementMode? = null

	var targetName = "None"

    val cacheManager = BlobCacheManager(eventManager)

    lateinit var netSession: MinecraftRelaySession

    var blockMapping = BlockMapping(emptyMap(), 0)
        private set
    var legacyBlockMapping: Lazy<LegacyBlockMapping> = lazy { LegacyBlockMapping(emptyMap()) }
        private set

    val netSessionInitialized: Boolean
        get() = this::netSession.isInitialized

	private var lastStopBreak = false

	val scope = CoroutineScope(Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors()).asCoroutineDispatcher() + SupervisorJob())

    override fun onPacketInbound(packet: BedrockPacket): Boolean {
        if (packet is StartGamePacket) {
            if (packet.blockPalette.isNotEmpty()) {
                // Lumina 的 GamingPacketHandler 做法：直接用服务端下发的方块调色板建定义表，
                // 不再依赖只到 589 的静态 runtime_block_states 文件
                try {
                    val mapping = BlockMapping.fromPalette(packet.blockPalette, packet.isBlockNetworkIdsHashed)
                    blockMapping = mapping
                    netSession.peer.codecHelper.blockDefinitions = mapping
                    netSession.client?.peer?.codecHelper?.blockDefinitions = mapping
                    logInfo("loaded block palette: ${packet.blockPalette.size} states, hashed=${packet.isBlockNetworkIdsHashed}")
                } catch (t: Throwable) {
                    logInfo("failed to load block palette: $t")
                }
            }
            if (packet.itemDefinitions.isNotEmpty()) {
                try {
                    // 保留 ProtoHax 的 ItemDefinition 类型（带 ItemTags），不能替换成 SimpleItemDefinition 注册表，
                    // 否则所有 ItemData.itemDefinition 访问都会退化成 minecraft:air，导致图腾/装备/水晶等判断全部失效。
                    val mapping = HashMap<Int, dev.sora.relay.game.registry.ItemDefinition>()
                    packet.itemDefinitions.forEach { def ->
                        mapping[def.runtimeId] = dev.sora.relay.game.registry.ItemDefinition(
                            def.runtimeId, def.identifier, dev.sora.relay.game.utils.constants.ItemTags.tags(def.identifier).toTypedArray()
                        )
                    }
                    val registry = ItemMapping(mapping)
                    netSession.peer.codecHelper.itemDefinitions = registry
                    netSession.client?.peer?.codecHelper?.itemDefinitions = registry
                } catch (t: Throwable) {
                    logInfo("failed to load item definitions from StartGame: $t")
                }
            }
        }
        if (packet is ItemComponentPacket && packet.items.isNotEmpty()) {
            try {
                // 1.26.70 服务端在 StartGame 后下发 ItemComponentPacket（包含完整物品运行时定义，可能含自定义物品）。
                // 合并到当前静态 2259 映射中，避免自定义/重排物品被解码成 minecraft:unknown 或回退成 air。
                val current = netSession.peer.codecHelper.itemDefinitions as? ItemMapping
                    ?: runCatching { ItemMapping.Provider.craftMapping(netSession.codec.protocolVersion) }.getOrNull()
                if (current != null) {
                    val merged = current.withDefinitions(packet.items)
                    netSession.peer.codecHelper.itemDefinitions = merged
                    netSession.client?.peer?.codecHelper?.itemDefinitions = merged
                    logInfo("merged ${packet.items.size} item definitions from ItemComponentPacket")
                }
            } catch (t: Throwable) {
                logInfo("failed to merge ItemComponentPacket item definitions: $t")
            }
        }
        val event = EventPacketInbound(this, packet)
        eventManager.emit(event)
        if (event.isCanceled()) {
            return false
        }

        return true
    }

    override fun onPacketOutbound(packet: BedrockPacket): Boolean {
        val event = EventPacketOutbound(this, packet)
        eventManager.emit(event)
        if (event.isCanceled()) {
            return false
        }

        if (packet is LoginPacket) {
			val protocolVersion = if (packet.protocolVersion > 0) packet.protocolVersion else netSession.codec.protocolVersion

			// Lumina 式延迟连接：此时上游 client 可能还没建立，先在服务端 peer 上准备定义表；
			// MinecraftRelaySession.client 的 setter 会把定义表和放开后的 encodingSettings 复制给上游会话。
			runCatching { BlockMapping.Provider.craftMapping(protocolVersion) }.getOrNull()?.let { blockDefinitions ->
				netSession.peer.codecHelper.blockDefinitions = blockDefinitions
				netSession.client?.peer?.codecHelper?.blockDefinitions = blockDefinitions
				blockMapping = blockDefinitions
			}

			runCatching { ItemMapping.Provider.craftMapping(protocolVersion) }.getOrNull()?.let { itemDefinitions ->
				netSession.peer.codecHelper.itemDefinitions = itemDefinitions
				netSession.client?.peer?.codecHelper?.itemDefinitions = itemDefinitions
			}

			legacyBlockMapping = lazy { LegacyBlockMapping.Provider.craftMapping(protocolVersion) }
        } else if (!thePlayer.movementServerAuthoritative && packet is PlayerAuthInputPacket) {
			convertAuthInput(packet)?.also { netSession.outboundPacket(it) }
			return false
		}

        return true
    }

    override fun onDisconnect(client: Boolean, reason: String) {
        eventManager.emit(EventDisconnect(this, client, reason))
    }

    fun onTick() {
        eventManager.emit(EventTick(this))
    }

	fun setChineseMode(){
		chineseMode = true
	}

	fun setEnglishMode(){
		chineseMode = false
	}

    fun sendPacket(packet: BedrockPacket) {
        val event = EventPacketOutbound(this, packet)
        eventManager.emit(event)
        if (event.isCanceled()) {
            return
        }

        netSession.outboundPacket(packet)
    }

    fun sendPacketToClient(packet: BedrockPacket) {
        val event = EventPacketInbound(this, packet)
        eventManager.emit(event)
        if (event.isCanceled()) {
            return
        }
        netSession.inboundPacket(packet)
    }

	fun chat(msg: String) {
		logInfo("chat >> $msg")
		if (!netSessionInitialized) return
		sendPacketToClient(TextPacket().apply {
			type = TextPacket.Type.RAW
			isNeedsTranslation = false
			setMessage("§我[§bProtoHaxNeo§r] >> $msg")
			xuid = ""
			sourceName = ""
			platformChatId = ""
		})
	}

	private val inputDataConversionMap by lazy { mapOf(
		PlayerAuthInputData.START_SPRINTING to PlayerActionType.START_SPRINT, PlayerAuthInputData.STOP_SPRINTING to PlayerActionType.STOP_SPRINT,
		PlayerAuthInputData.START_SNEAKING to PlayerActionType.START_SNEAK, PlayerAuthInputData.STOP_SNEAKING to PlayerActionType.STOP_SNEAK,
		PlayerAuthInputData.START_SWIMMING to PlayerActionType.START_SWIMMING, PlayerAuthInputData.STOP_SWIMMING to PlayerActionType.STOP_SWIMMING,
		PlayerAuthInputData.START_GLIDING to PlayerActionType.START_GLIDE, PlayerAuthInputData.STOP_GLIDING to PlayerActionType.STOP_GLIDE,
		PlayerAuthInputData.START_JUMPING to PlayerActionType.JUMP) }

	private fun convertAuthInput(packet: PlayerAuthInputPacket): MovePlayerPacket? {
		packet.playerActions.forEach { action ->
			netSession.outboundPacket(PlayerActionPacket().apply {
				runtimeEntityId = thePlayer.runtimeEntityId
				this.action = action.action
				blockPosition = action.blockPosition ?: Vector3i.ZERO
				resultPosition = Vector3i.ZERO
				face = action.face
			})
			if (action.action == PlayerActionType.STOP_BREAK) {
				lastStopBreak = true
			} else if (lastStopBreak && action.action == PlayerActionType.CONTINUE_BREAK) {
				netSession.outboundPacket(InventoryTransactionPacket().apply {
					transactionType = InventoryTransactionType.ITEM_USE
					actionType = 2
					blockPosition = action.blockPosition
					blockFace = action.face
					hotbarSlot = thePlayer.inventory.heldItemSlot
					hand = org.cloudburstmc.protocol.bedrock.data.inventory.HandSlot.MAINHAND
					itemInHand = ItemData.AIR
					playerPosition = thePlayer.vec3Position
					clickPosition = Vector3f.ZERO
					blockDefinition = blockMapping.getDefinition(blockMapping.airId)
					triggerType = org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction.TriggerType.PLAYER_INPUT
					clientInteractPrediction = org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction.PredictedResult.SUCCESS
				}.ensureValidItemUseDefaults(this))
				lastStopBreak = false
			}
		}

		inputDataConversionMap.forEach { (k, v) ->
			if (packet.inputData.contains(k)) {
				netSession.outboundPacket(PlayerActionPacket().apply {
					runtimeEntityId = thePlayer.runtimeEntityId
					action = v
					blockPosition = Vector3i.ZERO
					resultPosition = Vector3i.ZERO
				})
			}
		}

		var mode = MovePlayerPacket.Mode.NORMAL
		if (packet.position.x == thePlayer.prevPosX && packet.position.y == thePlayer.prevPosY && packet.position.z == thePlayer.prevPosZ) {
			if (packet.rotation.x == thePlayer.prevRotationPitch && packet.rotation.y == thePlayer.prevRotationYaw) {
				return null
			} else {
				mode = MovePlayerPacket.Mode.HEAD_ROTATION
			}
		}

		return MovePlayerPacket().apply {
			runtimeEntityId = thePlayer.runtimeEntityId
			thePlayer.rideEntity?.also { ride -> ridingRuntimeEntityId = ride; println(ride) }
			this.mode = mode
			isOnGround = thePlayer.onGround
			tick = packet.tick
			rotation = packet.rotation
			position = packet.position
		}
	}

    companion object {
        const val RECOMMENDED_VERSION = "1.26.70"
		const val COLORED_NAME = "§9§lProtoHaxNeo§r"
		const val CORE = "ProtoHaxNeo - Release [Based on ProtoHax]"
		const val CORE_VERSION = "Release 1.0.0"
    }
}
