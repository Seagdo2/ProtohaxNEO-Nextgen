package dev.sora.relay.game.inventory

import dev.sora.relay.game.GameSession
import dev.sora.relay.game.entity.EntityPlayerSP
import dev.sora.relay.game.registry.itemDefinition
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerId
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerSlotType
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.ItemStackRequest
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.DropAction
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.PlaceAction
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.SwapAction
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.response.ItemStackResponse
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryActionData
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventorySource
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType
import org.cloudburstmc.protocol.bedrock.packet.*
import java.util.*

class PlayerInventory(private val player: EntityPlayerSP) : EntityInventory(player) {

    var heldItemSlot = 0
        private set

    override val capacity: Int
        get() = 41 // 36 (inventory) + 4 (armor) + 1 (off-hand)

    private var requestId = -1
    private val requestIdMap = mutableMapOf<Int, Int>()
    private val pendingRequests = LinkedList<ItemStackRequest>()

    /** Solstice KillAura 适配：切换快捷栏后同步本地缓存的选中槽位。 */
    fun syncHeldItemSlot(slot: Int) {
        heldItemSlot = slot.coerceIn(0, 8)
    }

    /**
     * 同时向服务端和本地客户端发送快捷栏切换，并立即更新本地选中槽位。
     * 1.26.70 服务端权威移动下，若只发服务端包，后续 useItem/attack 仍会携带旧 hotbarSlot/物品。
     */
    fun selectHotbarSlot(session: GameSession, slot: Int) {
        val target = slot.coerceIn(0, 8)
        heldItemSlot = target
        session.sendPacket(PlayerHotbarPacket().apply {
            selectedHotbarSlot = target
            isSelectHotbarSlot = true
            containerId = ContainerId.INVENTORY
        })
        session.sendPacketToClient(PlayerHotbarPacket().apply {
            selectedHotbarSlot = target
            isSelectHotbarSlot = true
            containerId = ContainerId.INVENTORY
        })
    }

    fun getRequestId(): Int {
        return requestId.also {
            requestId -= 2
        }
    }

    fun handleClientPacket(packet: BedrockPacket) {
        if (packet is PlayerHotbarPacket) {
            heldItemSlot = packet.selectedHotbarSlot
        } else if (packet is MobEquipmentPacket) {
            heldItemSlot = packet.hotbarSlot
        } else if (packet is InventoryTransactionPacket && packet.transactionType == InventoryTransactionType.NORMAL) {
            packet.actions.filter { it is InventoryActionData && it.source.type == InventorySource.Type.CONTAINER }.forEach {
                val containerId = getOffsetByContainerId(it.source.containerId) ?: return@forEach
                content[it.slot+containerId] = it.toItem
            }
        } else if (packet is ItemStackRequestPacket) {
            val newRequests = packet.requests.map {
                val newId = requestId
                requestIdMap[newId] = it.requestId
                ItemStackRequest(newId, it.actions, it.filterStrings, it.textProcessingEventOrigin)
            }
            packet.requests.clear()
            packet.requests.addAll(newRequests)

            processItemStackPacket(packet)
        } else if (packet is PlayerAuthInputPacket) {
            if (packet.inputData.contains(PlayerAuthInputData.PERFORM_ITEM_STACK_REQUEST)) {
                val original = packet.itemStackRequest
                if (original != null) {
                    val newId = requestId
                    requestIdMap[newId] = original.requestId
                    packet.itemStackRequest = ItemStackRequest(newId, original.actions, original.filterStrings, original.textProcessingEventOrigin)
                } else {
                    // 防止 inputData 带有 PERFORM_ITEM_STACK_REQUEST 但 itemStackRequest 为空时触发 NPE/空包。
                    packet.inputData.remove(PlayerAuthInputData.PERFORM_ITEM_STACK_REQUEST)
                }
            } else if (pendingRequests.isNotEmpty()) {
                packet.itemStackRequest = pendingRequests.pop()
                packet.inputData.add(PlayerAuthInputData.PERFORM_ITEM_STACK_REQUEST)
            }
        }
    }

    /**
     * only call this if player.inventoriesServerAuthoritative == true
     */
    fun itemStackRequest(request: ItemStackRequest, session: GameSession) {
        assert(player.inventoriesServerAuthoritative) { "inventory action is not server authoritative" }
        if (player.movementServerAuthoritative) {
            // 1.26.70 服务端权威移动下，ItemStackRequest 会随下一次 PlayerAuthInput 发出；
            // 请求入队时先做本地同步应用，避免模块在同一 tick/后续 tick 依据旧槽位重复生成请求。
            processItemStackPacket(ItemStackRequestPacket().also { it.requests.add(request) })
            pendingRequests.add(request)
        } else {
            session.sendPacket(ItemStackRequestPacket().also {
                it.requests.add(request)
            })
        }
    }

    private fun processItemStackPacket(packet: ItemStackRequestPacket) {
        packet.requests.forEach requestLoop@{ request ->
            val openContainer = player.openContainer
            fun resolve(container: ContainerSlotType, slot: Int): Pair<ItemData, (ItemData) -> Unit>? {
                if (container == ContainerSlotType.LEVEL_ENTITY && openContainer is ContainerInventory) {
                    if (slot !in openContainer.content.indices) return null
                    return openContainer.content[slot] to { openContainer.content[slot] = it }
                }
                val normalizedSlot = if (container == ContainerSlotType.HOTBAR && slot >= 36) slot - 36 else slot
                val offset = getOffsetByContainerType(container) ?: return null
                val index = normalizedSlot + offset
                if (index !in content.indices) return null
                return content[index] to { content[index] = it }
            }

            request.actions.forEach actionLoop@{ action ->
                when (action) {
                    is PlaceAction -> {
                        val srcRef = resolve(action.source.containerName.container, action.source.slot) ?: return@actionLoop
                        val dstRef = resolve(action.destination.containerName.container, action.destination.slot) ?: return@actionLoop
                        val srcItem = srcRef.first
                        if (srcItem == ItemData.AIR) return@actionLoop
                        val dstItem = dstRef.first
                        val sameItem = dstItem != ItemData.AIR &&
                            dstItem.itemDefinition.identifier == srcItem.itemDefinition.identifier
                        if (dstItem == ItemData.AIR || sameItem) {
                            val moveCount = action.count.coerceAtLeast(1).coerceAtMost(srcItem.count)
                            if (moveCount >= srcItem.count) {
                                dstRef.second(srcItem)
                                srcRef.second(ItemData.AIR)
                            } else {
                                val newDstCount = (if (dstItem == ItemData.AIR) 0 else dstItem.count) + moveCount
                                dstRef.second(srcItem.toBuilder().count(newDstCount).build())
                                srcRef.second(srcItem.toBuilder().count(srcItem.count - moveCount).build())
                            }
                        } else {
                            // 目标槽被其他物品占用时按交换处理，避免本地缓存与 SwapAction 服务端结果不一致。
                            dstRef.second(srcItem)
                            srcRef.second(dstItem)
                        }
                    }
                    is SwapAction -> {
                        val srcRef = resolve(action.source.containerName.container, action.source.slot) ?: return@actionLoop
                        val dstRef = resolve(action.destination.containerName.container, action.destination.slot) ?: return@actionLoop
                        val srcItem = srcRef.first
                        val dstItem = dstRef.first
                        srcRef.second(dstItem)
                        dstRef.second(srcItem)
                    }
                    is DropAction -> {
                        val srcRef = resolve(action.source.containerName.container, action.source.slot) ?: return@actionLoop
                        val item = srcRef.first
                        if (item == ItemData.AIR) return@actionLoop
                        val dropCount = action.count.coerceAtLeast(1).coerceAtMost(item.count)
                        if (dropCount >= item.count) {
                            srcRef.second(ItemData.AIR)
                        } else {
                            srcRef.second(item.toBuilder().count(item.count - dropCount).build())
                        }
                    }
                    else -> {}
                }
            }
        }
    }

    override fun handlePacket(packet: BedrockPacket) {
        super.handlePacket(packet)
        if (packet is PlayerHotbarPacket) {
            heldItemSlot = packet.selectedHotbarSlot
        } else if (packet is InventorySlotPacket) {
            val offset = getOffsetByContainerId(packet.containerId) ?: return
            content[packet.slot+offset] = packet.item
        } else if (packet is InventoryContentPacket) {
            val offset = getOffsetByContainerId(packet.containerId) ?: return
            fillContent(packet.contents, offset)
        } else if (packet is ItemStackResponsePacket) {
            val newResponse = packet.entries.map {
                val oldId = requestIdMap[it.requestId]?.also { _ -> requestIdMap.remove(it.requestId) } ?: it.requestId
                ItemStackResponse(it.result, oldId, it.containers)
            }
            packet.entries.clear()
            packet.entries.addAll(newResponse)
        }
    }

    private fun getOffsetByContainerId(container: Int): Int? {
        return when(container) {
            0 -> 0
            ContainerId.ARMOR -> 36
            ContainerId.OFFHAND -> 40
            else -> null
        }
    }

    private fun getOffsetByContainerType(container: ContainerSlotType): Int? {
        return when(container) {
            // HOTBAR 协议槽位 0..8 对应本地 content[0..8]，不能偏移 27（27..35 是背包第三行）。
            ContainerSlotType.INVENTORY -> 0
            ContainerSlotType.HOTBAR -> 0
            ContainerSlotType.HOTBAR_AND_INVENTORY -> 0
            ContainerSlotType.ARMOR -> 36
            ContainerSlotType.OFFHAND -> 40
            else -> null
        }
    }

    private fun fillContent(contents: List<ItemData>, offset: Int) {
        contents.forEachIndexed { i, item ->
            content[offset+i] = item
        }
    }

    fun reset() {
        for (i in content.indices) {
            content[i] = ItemData.AIR
        }
    }

    override fun getNetworkSlotInfo(slot: Int): Pair<Int, Int> {
        return if (slot < 36) 0 to slot
        else if (slot < 40) ContainerId.ARMOR to slot - 36
        else if (slot == 40) ContainerId.OFFHAND to 0
        else error("invalid slot: $slot")
    }

    override fun findEmptySlot(): Int? {
        for (i in 0 until 36) {
            if (content[i] == ItemData.AIR) {
                return i
            }
        }
        return null
    }

	fun searchForItemInHotbar(condition: (ItemData) -> Boolean): Int? {
		for (i in 0 until 9) {
			if (condition(content[i])) {
				return i
			}
		}
		return null
	}

	fun searchForItemIndexedInHotbar(condition: (Int, ItemData) -> Boolean): Int? {
		for (i in 0 until 9) {
			if (condition(i, content[i])) {
				return i
			}
		}
		return null
	}

    override var hand: ItemData
        get() = content[heldItemSlot]
        set(value) { content[heldItemSlot] = value }
    override var offhand: ItemData
        get() = content[40]
        set(value) { content[40] = value }

    override var helmet: ItemData
        get() = content[36]
        set(value) { content[36] = value }
    override var chestplate: ItemData
        get() = content[37]
        set(value) { content[37] = value }
    override var leggings: ItemData
        get() = content[38]
        set(value) { content[38] = value }
    override var boots: ItemData
        get() = content[39]
        set(value) { content[39] = value }

    companion object {
        const val SLOT_HELMET = 36
        const val SLOT_CHESTPLATE = 37
        const val SLOT_LEGGINGS = 38
        const val SLOT_BOOTS = 39
        const val SLOT_OFFHAND = 40
    }
}
