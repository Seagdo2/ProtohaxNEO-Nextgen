package dev.sora.relay

import dev.sora.relay.game.inventory.AbstractInventory
import dev.sora.relay.game.registry.ItemDefinition
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerSlotType
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.DropAction
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.PlaceAction
import org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.SwapAction
import org.cloudburstmc.protocol.bedrock.packet.ItemStackRequestPacket

private class TestInventory(containerId: Int) : AbstractInventory(containerId) {
    override val capacity: Int get() = 41
}

private fun item(id: Int, netId: Int, count: Int = 1): ItemData =
    ItemData.builder()
        .definition(ItemDefinition(id, "minecraft:test_$id", emptyArray()))
        .count(count)
        .usingNetId(true)
        .netId(netId)
        .build()

fun main() {
    val inv = TestInventory(0)
    inv.content[0] = item(1, 10)
    inv.content[1] = item(2, 20)

    // 目标槽被占用：必须使用 SwapAction；玩家背包 static container 的 dynamicId 为空。
    val swapPacket = inv.moveItem(0, 1, inv, 1) as ItemStackRequestPacket
    val swap = swapPacket.requests[0].actions[0] as SwapAction
    check(swap.source.container == ContainerSlotType.INVENTORY)
    check(swap.destination.container == ContainerSlotType.INVENTORY)
    check(swap.source.containerName.container == ContainerSlotType.INVENTORY)
    check(swap.source.containerName.dynamicId == null) { "static INVENTORY dynamicId must be null" }
    check(swap.source.slot == 0 && swap.destination.slot == 1)
    check(swap.source.stackNetworkId == 10 && swap.destination.stackNetworkId == 20)

    // 目标槽为空：PlaceAction，数量与物品数量一致。
    inv.content[2] = ItemData.AIR
    val placePacket = inv.moveItem(1, 2, inv, 1) as ItemStackRequestPacket
    val place = placePacket.requests[0].actions[0] as PlaceAction
    check(place.count == 1)
    check(place.source.containerName.dynamicId == null)
    check(place.destination.slot == 2)

    // 打开的容器 LEVEL_ENTITY 必须携带 dynamicId = containerId。
    val container = TestInventory(7)
    container.content[0] = item(3, 30)
    inv.content[5] = ItemData.AIR
    val containerMove = container.moveItem(0, 5, inv, 1) as ItemStackRequestPacket
    val containerPlace = containerMove.requests[0].actions[0] as PlaceAction
    check(containerPlace.source.container == ContainerSlotType.LEVEL_ENTITY)
    check(containerPlace.source.containerName.dynamicId == 7) { "LEVEL_ENTITY dynamicId must be container id" }
    check(containerPlace.destination.container == ContainerSlotType.INVENTORY)
    check(containerPlace.destination.containerName.dynamicId == null)

    // DropAction 必须携带完整堆叠数量（不是固定 1）。
    inv.content[3] = item(4, 40, count = 12)
    val drop = (inv.dropItem(3, 1) as ItemStackRequestPacket).requests[0].actions[0] as DropAction
    check(drop.count == 12)

    // 26.70 协议字段全为空时也应保持合法（不抛异常）。
    check(swapPacket.requests[0].requestId == 1)
    println("InventoryProtocolSelfTest OK")
}
