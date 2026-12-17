package dev.sora.relay.game.registry

import org.cloudburstmc.nbt.NbtMap

open class BlockDefinition(private val runtimeId: Int, val identifier: String, val states: NbtMap):
    org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition {

    override fun getRuntimeId() = runtimeId

	override fun toString(): String {
		return identifier
	}

	override fun equals(other: Any?): Boolean {
		if (this === other) return true
		if (javaClass != other?.javaClass) return false

		other as BlockDefinition

		if (identifier != other.identifier) return false
		return states == other.states
	}

	override fun hashCode(): Int {
		var result = identifier.hashCode()
		result = 31 * result + states.hashCode()
		return result
	}
}

class UnknownBlockDefinition(runtimeId: Int): BlockDefinition(runtimeId, "minecraft:unknown", NbtMap.EMPTY)

fun org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition?.blockIdentifier(): String? {
    return when (this) {
        is BlockDefinition -> identifier
        is org.cloudburstmc.protocol.common.NamedDefinition -> identifier
        else -> null
    }
}

/** 1.18+ 世界同时存在 air / cave_air / void_air，占位判断必须统一处理。 */
fun org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition?.isAir(): Boolean {
    val id = blockIdentifier() ?: return true
    return id == "minecraft:air" || id == "minecraft:cave_air" || id == "minecraft:void_air"
}
