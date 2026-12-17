package dev.sora.relay.game.world.chunk

import dev.sora.relay.game.registry.BlockMapping
import dev.sora.relay.game.registry.LegacyBlockMapping
import io.netty.buffer.ByteBuf

class ChunkSection(private val blockMapping: BlockMapping, private val legacyBlockMapping: Lazy<LegacyBlockMapping>) {

    @Volatile
    var storage = BlockStorage(blockMapping.airId)
        private set

	@Volatile
	var populated = false
		private set

    /**
     * deserialize chunk into blocks
     * credit:
     * https://github.com/CloudburstMC/Nukkit/blob/b391d4ddd0a6db7eb1c830f5a5477f5a6d3ea459/src/main/java/cn/nukkit/level/format/generic/serializer/NetworkChunkSerializer.java
     * https://github.com/DavyCraft648/Barrel/blob/ebd52e4a7b7fa17e2d3f206690e4516088eff71c/src/main/java/org/barrelmc/barrel/network/translator/bedrock/LevelChunkPacket.java
     */
    /**
     * @return 子区块头里携带的 Y-Index（version 9+，带符号，Overworld 从 -4 开始）；没有该字段时返回 [NO_SECTION_Y]。
     */
    fun read(buf: ByteBuf): Int {
		populated = true

        val version = buf.readUnsignedByte().toInt()
        return if (version == 0) {
            // PocketMine-MP still using this format
            readLegacy(buf)
            NO_SECTION_Y
        } else if (version == 1 || version in 8..10) {
            readModern(buf, version)
        } else {
            throw UnsupportedOperationException("chunk version not supported: $version")
        }
    }

    private fun readModern(buf: ByteBuf, version: Int): Int {
        val layers = if (version == 1) 1 else buf.readUnsignedByte().toInt()
        // v9/v10: version, layer count, then a signed Y-Index byte (absolute section Y, e.g. -4..19 in 384-high overworld).
        val yIndex = if (version >= 9) buf.readByte().toInt() else NO_SECTION_Y
        if (layers <= 0) {
            storage = BlockStorage(blockMapping.airId)
            return yIndex
        }
        if (layers > 32) {
            throw IllegalArgumentException("Invalid chunk layer count: $layers")
        }
        storage = BlockStorage(buf, blockMapping, true)

        // consume other layers that we don't need (waterlogged blocks etc.)
        repeat(layers - 1) {
            BlockStorage(buf, blockMapping, true)
        }
        return yIndex
    }

    private fun readLegacy(buf: ByteBuf) {
        val blockIds = ByteArray(4096)
        buf.readBytes(blockIds)

        val metaIds = ByteArray(2048)
        buf.readBytes(metaIds)

        var index = 0
		val legacyMapping = legacyBlockMapping.value
        for (x in 0..15) {
            for (z in 0..15) {
                for (y in 0..15) {
                    val idx = (x shl 8) + (z shl 4) + y
                    val id = blockIds[idx].toInt()
                    val meta = metaIds[idx shr 1].toInt() shr (idx and 1) * 4 and 15
                    storage.setBlock(index, legacyMapping.toRuntime(id, meta))
                    index++
                }
            }
        }
    }

	companion object {
		const val NO_SECTION_Y = Int.MIN_VALUE
	}

	/**
	 * write the chunk to version 8 chunk
	 */
	fun write(buf: ByteBuf, useRuntime: Boolean, network: Boolean) {
		// version
		buf.writeByte(8)

//		if (!populated) {
//			// no layer available because of this chunk hasen't got populated yet
//			buf.writeByte(0)
//			return
//		}

		// we only support one layer currently
		buf.writeByte(1)

		storage.write(buf, if (useRuntime) null else blockMapping, network)
	}

    fun getBlockAt(x: Int, y: Int, z: Int): Int {
        assert(x in 0..15 && y in 0..15 && z in 0..15) { "query out of range (x=$x, y=$y, z=$z)" }
        return storage.getBlock(x, y, z)
    }

    fun setBlockAt(x: Int, y: Int, z: Int, runtimeId: Int) {
        assert(x in 0..15 && y in 0..15 && z in 0..15) { "query out of range (x=$x, y=$y, z=$z)" }
        storage.setBlock(x, y, z, runtimeId)
    }
}
