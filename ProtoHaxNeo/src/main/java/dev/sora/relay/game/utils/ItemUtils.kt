package dev.sora.relay.game.utils

import dev.sora.relay.game.GameSession
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.math.vector.Vector3i
import org.cloudburstmc.nbt.NbtType
import org.cloudburstmc.protocol.bedrock.data.inventory.HandSlot
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.ItemUseTransaction
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket

fun ItemData.removeNetInfo(): ItemData {
	return toBuilder()
		.usingNetId(false)
		.netId(0)
		.build()
}

fun ItemData.getEnchant(id: Short): Short? {
	val enchantments = tag?.getList("ench", NbtType.COMPOUND) ?: return null

	enchantments.forEach { enchant ->
		if (enchant.getShort("id") == id) {
			return enchant.getShort("lvl")
		}
	}

	return null
}

fun ItemData.hasEnchant(id: Short): Boolean {
	val enchantments = tag?.getList("ench", NbtType.COMPOUND) ?: return false

	enchantments.forEach { enchant ->
		if (enchant.getShort("id") == id) {
			return true
		}
	}

	return false
}


/**
 * 1.26.70 / Cloudburst 3.0 的 ItemUseTransaction 使用 Java 平台类型，
 * triggerType / clientInteractPrediction / blockDefinition 等字段在构造器中不会初始化。
 * 序列化器直接调用 getTriggerType().ordinal() / getClientInteractPrediction().ordinal()
 * / getBlockDefinition().getRuntimeId()，不补齐会在发包时 NPE（Scaffold/CrystalAura/Miner 都依赖这里）。
 */
fun ItemUseTransaction.ensureValidUseDefaults(session: GameSession): ItemUseTransaction {
	if (hand == null) hand = HandSlot.MAINHAND
	if (triggerType == null) triggerType = ItemUseTransaction.TriggerType.PLAYER_INPUT
	if (clientInteractPrediction == null) clientInteractPrediction = ItemUseTransaction.PredictedResult.SUCCESS
	if (blockPosition == null) blockPosition = Vector3i.ZERO
	if (playerPosition == null) playerPosition = session.thePlayer.vec3Position
	if (clickPosition == null) clickPosition = Vector3f.ZERO
	if (itemInHand == null) itemInHand = ItemData.AIR
	if (blockDefinition == null) blockDefinition = session.blockMapping.getDefinition(session.blockMapping.airId)
	return this
}

/**
 * 直接发送 InventoryTransactionPacket(ITEM_USE) 时同样必须补齐上述字段，
 * 否则 Cloudburst InventoryTransactionSerializer_v1001 写包时会 NPE。
 */
fun InventoryTransactionPacket.ensureValidItemUseDefaults(session: GameSession): InventoryTransactionPacket {
	if (transactionType == null) transactionType = InventoryTransactionType.ITEM_USE
	if (hand == null) hand = HandSlot.MAINHAND
	if (triggerType == null) triggerType = ItemUseTransaction.TriggerType.PLAYER_INPUT
	if (clientInteractPrediction == null) clientInteractPrediction = ItemUseTransaction.PredictedResult.SUCCESS
	if (blockPosition == null) blockPosition = Vector3i.ZERO
	if (playerPosition == null) playerPosition = session.thePlayer.vec3Position
	if (clickPosition == null) clickPosition = Vector3f.ZERO
	if (itemInHand == null) itemInHand = ItemData.AIR
	if (blockDefinition == null) blockDefinition = session.blockMapping.getDefinition(session.blockMapping.airId)
	return this
}
