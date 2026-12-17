package dev.sora.relay

import dev.sora.relay.cheat.module.impl.solstice.SolsticeVelocity
import dev.sora.relay.cheat.value.ChoiceValue
import dev.sora.relay.game.GameSession
import dev.sora.relay.game.event.EventPacketInbound
import dev.sora.relay.game.registry.ItemMapping
import dev.sora.relay.game.utils.ensureValidItemUseDefaults
import dev.sora.relay.game.utils.ensureValidUseDefaults
import io.netty.buffer.Unpooled
import org.cloudburstmc.math.vector.Vector2f
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.math.vector.Vector3i
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper
import org.cloudburstmc.protocol.bedrock.codec.v2259.Bedrock_v2259
import org.cloudburstmc.protocol.bedrock.data.ClientPlayMode
import org.cloudburstmc.protocol.bedrock.data.InputInteractionModel
import org.cloudburstmc.protocol.bedrock.data.InputMode
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerType
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction
import org.cloudburstmc.protocol.bedrock.packet.ContainerClosePacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.SetEntityMotionPacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket

private fun encode(helper: BedrockCodecHelper, packet: org.cloudburstmc.protocol.bedrock.packet.BedrockPacket) {
    val buf = Unpooled.buffer()
    try {
        Bedrock_v2259.CODEC.tryEncode(helper, buf, packet)
        check(buf.readableBytes() > 0) { "${packet.javaClass.simpleName} encoded empty" }
    } finally {
        buf.release()
    }
}

fun main() {
    val codec = Bedrock_v2259.CODEC
    val helper = codec.createHelper()
    val session = GameSession()

    // 1.26.70 ItemUseTransaction 默认字段本来是 null；补齐后必须能完整通过 Cloudburst v2259 序列化。
    val tx = ItemUseTransaction().apply {
        actionType = 0
        blockPosition = Vector3i.ZERO
        blockFace = 1
        hotbarSlot = 0
        itemInHand = ItemData.AIR
        playerPosition = Vector3f.ZERO
        clickPosition = Vector3f.ZERO
    }.ensureValidUseDefaults(session)
    check(tx.hand != null && tx.triggerType == ItemUseTransaction.TriggerType.PLAYER_INPUT)
    check(tx.clientInteractPrediction == ItemUseTransaction.PredictedResult.SUCCESS)
    check(tx.blockDefinition != null)

    // 独立 InventoryTransactionPacket(ITEM_USE) 路径（Scaffold/CrystalAura/Miner/ClickTP 的低版本兜底）
    val direct = InventoryTransactionPacket().apply {
        transactionType = InventoryTransactionType.ITEM_USE
        actionType = 0
        blockPosition = Vector3i.ZERO
        blockFace = 1
        hotbarSlot = 0
        itemInHand = ItemData.AIR
        playerPosition = Vector3f.ZERO
        clickPosition = Vector3f.ZERO
    }.ensureValidItemUseDefaults(session)
    encode(helper, direct)

    // PlayerAuthInputPacket.itemUseTransaction 路径（1.26.70 服务端权威移动/背包）
    val pai = PlayerAuthInputPacket().apply {
        rotation = Vector3f.ZERO
        position = Vector3f.ZERO
        motion = Vector2f.ZERO
        inputMode = InputMode.TOUCH
        playMode = ClientPlayMode.NORMAL
        vrGazeDirection = Vector3f.ZERO
        tick = 1L
        delta = Vector3f.ZERO
        itemUseTransaction = tx
        inputData.add(PlayerAuthInputData.PERFORM_ITEM_INTERACTION)
        inputInteractionModel = InputInteractionModel.CLASSIC
        interactRotation = Vector2f.ZERO
        analogMoveVector = Vector2f.ZERO
        vehicleRotation = Vector2f.ZERO
        cameraOrientation = Vector3f.ZERO
        rawMoveVector = Vector2f.ZERO
    }
    encode(helper, pai)

    // ContainerClosePacket.type 在 v685+ 序列化器直接 getType().getId()，不能为 null。
    encode(helper, ContainerClosePacket().apply {
        id = 0
        type = ContainerType.INVENTORY
        isServerInitiated = false
    })

    // TextPacket.platformChatId / xuid 在 v924+ 序列化器直接 writeString，必须非空。
    encode(helper, TextPacket().apply {
        type = TextPacket.Type.RAW
        isNeedsTranslation = false
        setMessage("test")
        xuid = ""
        sourceName = ""
        platformChatId = ""
    })
    // ModuleHUD / 命令提示使用的 TIP 类型同样必须补齐字段
    encode(helper, TextPacket().apply {
        type = TextPacket.Type.TIP
        isNeedsTranslation = false
        setMessage("hud")
        xuid = ""
        sourceName = ""
        platformChatId = ""
    })
    // ModuleSpammer 的 CHAT 类型
    encode(helper, TextPacket().apply {
        type = TextPacket.Type.CHAT
        isNeedsTranslation = false
        setMessage("chat")
        xuid = ""
        sourceName = "player"
        platformChatId = ""
    })

    // ItemComponentPacket 合并自定义物品后，不能破坏静态 2259 映射。
    val base = ItemMapping.Provider.craftMapping(2259)
    val merged = base.withDefinitions(listOf(SimpleItemDefinition("custom:test_item", 99999, false)))
    check(merged.getDefinition(99999).identifier == "custom:test_item")
    check(merged.getDefinition(-158).identifier == "minecraft:air")

    // SolsticeVelocity：Full 取消本地 SetEntityMotion，非本地实体不受影响；Percent 按 x/z=Horizontal、y=Vertical 缩放。
    val velocity = SolsticeVelocity()
    velocity.session = session
    velocity.state = true
    velocity.register(session.eventManager)

    val localMotion = SetEntityMotionPacket().apply { runtimeEntityId = 0L; motion = Vector3f.from(1f, 2f, 3f) }
    val localEvent = EventPacketInbound(session, localMotion)
    session.eventManager.emit(localEvent)
    check(localEvent.isCanceled()) { "Full mode must cancel local SetEntityMotion" }

    val remoteMotion = SetEntityMotionPacket().apply { runtimeEntityId = 123L; motion = Vector3f.from(1f, 2f, 3f) }
    val remoteEvent = EventPacketInbound(session, remoteMotion)
    session.eventManager.emit(remoteEvent)
    check(!remoteEvent.isCanceled()) { "remote entity motion must not be cancelled" }

    val mode = velocity.getValue("Mode") as ChoiceValue
    mode.value = mode.values.find { it.choiceName == "Percent" }!!
    (velocity.getValue("Horizontal") as dev.sora.relay.cheat.value.FloatValue).value = 0.5f
    (velocity.getValue("Vertical") as dev.sora.relay.cheat.value.FloatValue).value = -0.25f
    val percentMotion = SetEntityMotionPacket().apply { runtimeEntityId = 0L; motion = Vector3f.from(1f, 2f, 3f) }
    val percentEvent = EventPacketInbound(session, percentMotion)
    session.eventManager.emit(percentEvent)
    check(!percentEvent.isCanceled())
    check(percentMotion.motion == Vector3f.from(0.5f, -0.5f, 1.5f))
    check(velocity.getSettingDisplay() == "50% -25%") { "unexpected display: ${velocity.getSettingDisplay()}" }

    println("PacketEncodingSelfTest OK")
}
