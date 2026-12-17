package dev.sora.relay.cheat.module.impl.movement;


import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.game.event.EventPacketOutbound
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData


class ModuleClickTP: CheatModule("ClickTP","点击传送",CheatCategory.MOVEMENT) {

	private var lastBlockX = Int.MIN_VALUE
	private var lastBlockY = Int.MIN_VALUE
	private var lastBlockZ = Int.MIN_VALUE
	private var lastTeleportTime = 0L

	private fun tryTeleport(event: EventPacketOutbound, gp: org.cloudburstmc.math.vector.Vector3i?) {
		if (gp == null) return
		val now = System.currentTimeMillis()
		if (gp.x == lastBlockX && gp.y == lastBlockY && gp.z == lastBlockZ && now - lastTeleportTime < 250L) return
		lastBlockX = gp.x; lastBlockY = gp.y; lastBlockZ = gp.z; lastTeleportTime = now
		event.session.thePlayer.teleport(Vector3f.from(
			gp.x.toDouble() + 0.5,
			gp.y.toDouble() + 2.62,
			gp.z.toDouble() + 0.5
		))
	}

	private val handlePacketOutbound = handle<EventPacketOutbound>{ event->
		val packet = event.packet
		if (packet is InventoryTransactionPacket) {
			if (packet.transactionType == InventoryTransactionType.ITEM_USE && packet.actionType == 0) {
				tryTeleport(event, packet.blockPosition)
			}
		} else if (packet is PlayerAuthInputPacket) {
			// 1.26.70 客户端点击方块的 itemUseTransaction 通过 PlayerAuthInputPacket 发送。
			val trans = packet.itemUseTransaction
			if (trans != null && trans.actionType == 0 && packet.inputData.contains(PlayerAuthInputData.PERFORM_ITEM_INTERACTION)) {
				tryTeleport(event, trans.blockPosition)
			}
		}
	}
}
