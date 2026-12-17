package dev.sora.relay.game.inventory

import dev.sora.relay.game.GameSession
import dev.sora.relay.game.utils.removeNetInfo
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerId
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerSlotType
import org.cloudburstmc.protocol.bedrock.data.inventory.FullContainerName
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.ItemStackRequest
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.ItemStackRequestSlotData
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.DropAction
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.PlaceAction
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.SwapAction
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryActionData
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventorySource
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType
import org.cloudburstmc.protocol.bedrock.packet.*

abstract class AbstractInventory(val containerId: Int) {

    abstract val capacity: Int
    open val content = Array(capacity) { ItemData.AIR }

    /**
     * @return containerId, slotId
     */
    open fun getNetworkSlotInfo(slot: Int): Pair<Int, Int> {
        return containerId to slot
    }

    private fun getSlotTypeFromInventoryId(id: Int, slot: Int): ContainerSlotType {
        return when(id) {
            ContainerId.INVENTORY -> ContainerSlotType.INVENTORY
            ContainerId.ARMOR -> ContainerSlotType.ARMOR
            ContainerId.OFFHAND -> ContainerSlotType.OFFHAND
            else -> ContainerSlotType.LEVEL_ENTITY
        }
    }

    /**
     * 1.26.70 协议要求：只有动态容器（例如打开的箱子 LEVEL_ENTITY）才填写 dynamicId，
     * 玩家背包/护甲/副手等静态容器的 dynamicId 必须为空，否则严格校验的服务端会拒绝请求。
     */
    private fun fullContainerName(type: ContainerSlotType, containerId: Int): FullContainerName {
        return FullContainerName(type, if (type == ContainerSlotType.LEVEL_ENTITY) containerId else null)
    }

    private fun slotData(info: Pair<Int, Int>, item: ItemData): ItemStackRequestSlotData {
        val type = getSlotTypeFromInventoryId(info.first, info.second)
        return ItemStackRequestSlotData(type, info.second, item.netId, fullContainerName(type, info.first))
    }

    open fun moveItem(sourceSlot: Int, destinationSlot: Int, destinationInventory: AbstractInventory, serverAuthoritative: Int): BedrockPacket {
        val sourceInfo = getNetworkSlotInfo(sourceSlot)
        val destinationInfo = destinationInventory.getNetworkSlotInfo(destinationSlot)
        return if (serverAuthoritative != Int.MAX_VALUE) {
            ItemStackRequestPacket().also {
                val src = content[sourceSlot]
                val dst = destinationInventory.content[destinationSlot]
                val sourceData = slotData(sourceInfo, src)
                val destinationData = slotData(destinationInfo, dst)
                // 目标槽已有物品时必须使用 SwapAction；用 PlaceAction 覆盖已占用槽位会被 1.26.70 服务端拒绝，
                // 导致 AutoArmor/AutoTotem/InventoryHelper 等换装、排序操作静默失效。
                val action = if (dst == ItemData.AIR) {
                    PlaceAction(src.count.coerceAtLeast(1), sourceData, destinationData)
                } else {
                    SwapAction(sourceData, destinationData)
                }
                it.requests.add(ItemStackRequest(serverAuthoritative, arrayOf(action), arrayOf(), null))
            }
        } else {
            InventoryTransactionPacket().apply {
                transactionType = InventoryTransactionType.NORMAL
				val src = content[sourceSlot]
				val dst = destinationInventory.content[destinationSlot].removeNetInfo()
                actions.add(InventoryActionData(InventorySource.fromContainerWindowId(sourceInfo.first), sourceInfo.second,
                    src, dst))
                actions.add(InventoryActionData(InventorySource.fromContainerWindowId(destinationInfo.first), destinationInfo.second,
					dst, src))
            }
        }
    }

    open fun moveItem(sourceSlot: Int, destinationSlot: Int, destinationInventory: AbstractInventory, session: GameSession) {
        // send packet to server
        val pk = moveItem(sourceSlot, destinationSlot, destinationInventory,
            if (session.thePlayer.inventoriesServerAuthoritative) session.thePlayer.inventory.getRequestId() else Int.MAX_VALUE)
        sendInventoryPacket(pk, destinationInventory, session)

        // sync with client
        this.updateItem(session, sourceSlot)
		destinationInventory.updateItem(session, destinationSlot)
    }

	protected fun updateItem(session: GameSession, slot: Int) {
		val info = getNetworkSlotInfo(slot)
		if (info.first == ContainerId.OFFHAND) {
			session.sendPacketToClient(InventoryContentPacket().also {
				it.containerId = info.first
				it.contents = arrayListOf(content[slot])
			})
		} else {
			session.sendPacketToClient(InventorySlotPacket().also {
				it.containerId = info.first
				it.slot = info.second
				it.item = content[slot]
			})
		}
	}

    open fun dropItem(slot: Int, serverAuthoritative: Int): BedrockPacket {
        val info = getNetworkSlotInfo(slot)
        return if (serverAuthoritative != Int.MAX_VALUE) {
            ItemStackRequestPacket().also {
                val item = content[slot]
                val data = slotData(info, item)
                it.requests.add(ItemStackRequest(serverAuthoritative,
                    arrayOf(DropAction(item.count.coerceAtLeast(1), data, false)),
                    arrayOf(), null
                ))
            }
        } else {
            InventoryTransactionPacket().apply {
                transactionType = InventoryTransactionType.NORMAL
				val item = content[slot].removeNetInfo()
                actions.add(InventoryActionData(InventorySource.fromWorldInteraction(InventorySource.Flag.DROP_ITEM), 0,
                    ItemData.AIR, item))
                actions.add(InventoryActionData(InventorySource.fromContainerWindowId(info.first), info.second,
                    item, ItemData.AIR))
            }
        }
    }

    open fun dropItem(slot: Int, session: GameSession) {
        // send packet to server
        val pk = dropItem(slot,
            if (session.thePlayer.inventoriesServerAuthoritative) session.thePlayer.inventory.getRequestId() else Int.MAX_VALUE)
        sendInventoryPacket(pk, null, session)

        // sync with client
		this.updateItem(session, slot)
    }

    private fun sendInventoryPacket(pk: BedrockPacket, destinationInventory: AbstractInventory?, session: GameSession) {
        if (pk is ItemStackRequestPacket) {
            if (destinationInventory is PlayerInventory) {
				pk.requests.forEach { request ->
					destinationInventory.itemStackRequest(request, session)
				}
            } else if (this is PlayerInventory) {
				pk.requests.forEach { request ->
					this.itemStackRequest(request, session)
				}
            } else {
                session.sendPacket(pk)
            }
        } else {
            session.sendPacket(pk)
        }
    }

    open fun searchForItem(range: IntRange, condition: (ItemData) -> Boolean): Int? {
        for (i in range) {
            if (condition(content[i])) {
                return i
            }
        }
        return null
    }

    open fun searchForItem(condition: (ItemData) -> Boolean): Int? {
        content.forEachIndexed { i, item ->
            if (condition(item)) {
                return i
            }
        }
        return null
    }

    open fun searchForItemIndexed(condition: (Int, ItemData) -> Boolean): Int? {
        content.forEachIndexed { i, item ->
            if (condition(i, item)) {
                return i
            }
        }
        return null
    }

    open fun findEmptySlot(): Int? {
        content.forEachIndexed { i, item ->
            if (item == ItemData.AIR) {
                return i
            }
        }
        return null
    }

    open fun findBestItem(currentSlot: Int, judge: (ItemData) -> Float): Int? {
		var slot = currentSlot
		var credit = judge(content[currentSlot])
        content.forEachIndexed { i, item ->
            val score = judge(item)
            if (score > credit) {
                credit = score
                slot = i
            }
        }
        return slot
    }
}
