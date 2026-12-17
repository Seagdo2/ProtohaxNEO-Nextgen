package dev.sora.relay.game.registry

import org.cloudburstmc.nbt.NBTInputStream
import org.cloudburstmc.nbt.NbtList
import org.cloudburstmc.nbt.NbtMap
import org.cloudburstmc.nbt.NbtUtils
import org.cloudburstmc.protocol.common.DefinitionRegistry
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.TreeMap
import java.util.zip.GZIPInputStream

class BlockMapping(private val runtimeToGameMap: Map<Int, BlockDefinition>, val airId: Int)
	: DefinitionRegistry<org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition> {

    private val gameToRuntimeMap = mutableMapOf<BlockDefinition, Int>()

    init {
        runtimeToGameMap.forEach { (k, v) ->
            gameToRuntimeMap[v] = k
        }
    }

    override fun getDefinition(runtimeId: Int): BlockDefinition {
        return runtimeToGameMap[runtimeId] ?: return UnknownBlockDefinition(runtimeId)
    }

    override fun isRegistered(definition: org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition): Boolean {
        return definition is UnknownBlockDefinition || getDefinition(definition.runtimeId) == definition
    }

    fun getRuntimeByIdentifier(identifier: String): Int {
        return gameToRuntimeMap.keys.find { it.identifier == identifier }?.runtimeId ?: 0
    }

	fun getRuntimeByDefinition(definition: BlockDefinition): Int {
		return gameToRuntimeMap[definition] ?: 0.also { println("no block found $definition") }
	}

    companion object {
        /**
         * 从服务端 StartGamePacket.blockPalette 构建映射（Lumina 同款做法）。
         * 1.21.70+ 的 block network id 是 name+states 的 FNV-1a 32 位哈希；
         * 旧服务端未开启哈希时则按调色板顺序从 0 递增。
         */
        fun fromPalette(palette: List<NbtMap>, hashed: Boolean): BlockMapping {
            val runtimeToBlock = mutableMapOf<Int, BlockDefinition>()
            var airId = 0
            var counter = 0
            palette.forEach { tag ->
                val runtime = if (hashed) createPaletteHash(tag) else counter++
                val name = tag.getString("name")
                if (name == "minecraft:air" || name == "air") airId = runtime
                runtimeToBlock[runtime] = BlockDefinition(runtime, name, tag.getCompound("states") ?: NbtMap.EMPTY)
            }
            return BlockMapping(runtimeToBlock, airId)
        }

        fun createPaletteHash(block: NbtMap): Int {
            val name = block.getString("name")
            if (name == "minecraft:unknown") return -2
            val states = TreeMap(block.getCompound("states") ?: NbtMap.EMPTY)
            val statesBuilder = NbtMap.builder()
            statesBuilder.putAll(states)
            val tag = NbtMap.builder()
                .putString("name", name)
                .putCompound("states", statesBuilder.build())
                .build()
            val bytes = ByteArrayOutputStream().use { stream ->
                NbtUtils.createWriterLE(stream).use { it.writeTag(tag) }
                stream.toByteArray()
            }
            var hash = -0x7ee3623b // FNV_1_32_INIT
            for (b in bytes) {
                hash = hash xor (b.toInt() and 0xff)
                hash *= 0x01000193
            }
            return hash
        }
    }

    object Provider : MappingProvider<BlockMapping>() {

        override val resourcePath: String
            get() = "/assets/mcpedata/blocks"

		@Suppress("unchecked_cast")
        override fun readMapping(version: Short): BlockMapping {
            if (!availableVersions.contains(version)) error("Version not available: $version")

            val tag = NBTInputStream(DataInputStream(
                GZIPInputStream(MappingProvider::class.java.getResourceAsStream("${resourcePath}/runtime_block_states_$version.dat"))
            )).readTag() as NbtList<NbtMap>
            val runtimeToBlock = mutableMapOf<Int, BlockDefinition>()
            var airId = 0

            tag.forEach { subtag ->
                val runtime = subtag.getInt("runtimeId")
				val name = subtag.getString("name")
                if (name == "minecraft:air") {
                    airId = runtime
                }

                runtimeToBlock[runtime] = BlockDefinition(runtime, name, subtag.getCompound("states") ?: NbtMap.EMPTY)
            }

            return BlockMapping(runtimeToBlock, airId)
        }
    }
}
