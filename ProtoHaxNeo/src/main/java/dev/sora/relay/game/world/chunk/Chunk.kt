package dev.sora.relay.game.world.chunk

import dev.sora.relay.game.registry.BlockMapping
import dev.sora.relay.game.registry.LegacyBlockMapping
import io.netty.buffer.ByteBuf
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.abs

class Chunk(val x: Int, val z: Int, val dimension: Int, val is384World: Boolean,
            private val blockMapping: BlockMapping, private val legacyBlockMapping: Lazy<LegacyBlockMapping>) {

    val hash: Long
        get() = hash(x, z)

    private val sectionStorage = AtomicReferenceArray<ChunkSection>(if (is384World) 24 else 16).apply {
        for (i in 0 until length()) set(i, ChunkSection(blockMapping, legacyBlockMapping))
    }
    val sectionCount = sectionStorage.length()
    val maximumHeight = sectionCount * 16
    /** 384 格 Overworld 的最低 section Y 为 -4（-64 格），其余维度为 0。 */
    val minSectionY = if (is384World) -4 else 0

    fun getSection(index: Int): ChunkSection = sectionStorage.get(index)

    fun forEachSection(action: (Int, ChunkSection) -> Unit) {
        for (i in 0 until sectionCount) action(i, sectionStorage.get(i))
    }

    fun isInRadius(playerChunkX: Int, playerChunkZ: Int, radius: Int): Boolean {
        return abs(x - playerChunkX) <= radius && abs(z - playerChunkZ) <= radius
    }

    fun sectionIndexFromSectionY(sectionY: Int): Int = sectionY - minSectionY

    fun read(buf: ByteBuf, subChunks: Int) {
        repeat(subChunks) { fallbackIndex ->
            val section = ChunkSection(blockMapping, legacyBlockMapping)
            val yIndex = section.read(buf)
            val target = if (yIndex != ChunkSection.NO_SECTION_Y) {
                sectionIndexFromSectionY(yIndex).takeIf { it in 0 until sectionCount } ?: fallbackIndex
            } else {
                fallbackIndex
            }
            if (target in 0 until sectionCount) {
                sectionStorage.set(target, section)
            }
        }
    }

    fun readSubChunk(index: Int, buf: ByteBuf) {
        if (index in 0 until sectionCount) {
            sectionStorage.get(index).read(buf)
        }
    }

    /** 解析单个子区块并按 v9 Y-Index 自动放到正确 section；没有 Y-Index 时回退到 [fallbackIndex]。 */
    fun readSubChunkAuto(fallbackIndex: Int, buf: ByteBuf): Int {
        val section = ChunkSection(blockMapping, legacyBlockMapping)
        val yIndex = section.read(buf)
        val target = if (yIndex != ChunkSection.NO_SECTION_Y) {
            sectionIndexFromSectionY(yIndex).takeIf { it in 0 until sectionCount } ?: fallbackIndex
        } else {
            fallbackIndex
        }
        if (target in 0 until sectionCount) {
            sectionStorage.set(target, section)
        }
        return target
    }

    /** SubChunkPacket 中 offset 的 Y 是绝对 section Y，需要减去维度最低 section Y 映射到数组下标。 */
    fun readSubChunkAtSectionY(sectionY: Int, buf: ByteBuf) {
        val index = sectionIndexFromSectionY(sectionY)
        if (index in 0 until sectionCount) {
            sectionStorage.get(index).read(buf)
        }
    }

    fun clearSectionAtSectionY(sectionY: Int) {
        val index = sectionIndexFromSectionY(sectionY)
        if (index in 0 until sectionCount) {
            sectionStorage.set(index, ChunkSection(blockMapping, legacyBlockMapping))
        }
    }

    fun getBlockAt(x: Int, yIn: Int, z: Int): Int {
        val y = if(is384World) yIn + 64 else yIn
        if (y !in 0 until maximumHeight) {
			return blockMapping.airId
		}

        return sectionStorage.get(y shr 4).getBlockAt(x, y and 0x0f, z)
    }

    fun setBlockAt(x: Int, yIn: Int, z: Int, runtimeId: Int) {
        val y = if(is384World) yIn + 64 else yIn
        if (y !in 0 until maximumHeight) {
			return
		}

        sectionStorage.get(y shr 4).setBlockAt(x, y and 0x0f, z, runtimeId)
    }

    companion object {
        fun hash(x: Int, z: Int): Long {
            return x.toLong() shl 32 or (z.toLong() and 0xffffffffL)
        }
    }
}
