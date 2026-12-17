package dev.sora.relay

import dev.sora.relay.game.registry.BlockMapping
import dev.sora.relay.game.registry.LegacyBlockMapping
import dev.sora.relay.game.world.chunk.BlockStorage
import dev.sora.relay.game.world.chunk.Chunk
import io.netty.buffer.Unpooled
import org.cloudburstmc.nbt.NbtMap
import org.cloudburstmc.protocol.common.util.VarInts

private fun paletteBlock(name: String) = NbtMap.builder().putString("name", name).putCompound("states", NbtMap.EMPTY).build()

fun main() {
    val palette = listOf(paletteBlock("minecraft:air"), paletteBlock("minecraft:stone"), paletteBlock("minecraft:dirt"))
    for (hashed in listOf(false, true)) {
        val mapping = BlockMapping.fromPalette(palette, hashed)
        val air = mapping.getRuntimeByIdentifier("minecraft:air")
        val stone = mapping.getRuntimeByIdentifier("minecraft:stone")
        val dirt = mapping.getRuntimeByIdentifier("minecraft:dirt")
        check(mapping.getDefinition(air).identifier == "minecraft:air") { "air mismatch hashed=$hashed runtime=$air id=${mapping.getDefinition(air).identifier}" }
        check(mapping.airId == air)
        check(mapping.getRuntimeByDefinition(mapping.getDefinition(stone)) == stone)
        check(dirt != air && dirt != stone)

        // v9 full chunk: section Y = -4 (air, 0-bit palette) and section Y = 0 (stone/dirt, V2 palette)
        val chunkBuf = Unpooled.buffer()
        chunkBuf.writeByte(9) // version
        chunkBuf.writeByte(1) // layer count
        chunkBuf.writeByte(-4) // signed Y-Index
        chunkBuf.writeByte(1) // 0-bit runtime palette header
        VarInts.writeInt(chunkBuf, air) // single palette value, no palette count / words

        val storage = BlockStorage(air)
        storage.setBlock(0, 0, 0, stone)
        storage.setBlock(1, 0, 0, dirt)
        val storageBuf = Unpooled.buffer()
        storage.write(storageBuf, null, true)
        chunkBuf.writeByte(9)
        chunkBuf.writeByte(1)
        chunkBuf.writeByte(0) // section Y = 0
        chunkBuf.writeBytes(storageBuf)

        val legacy = lazy { LegacyBlockMapping(emptyMap()) }
        val chunk = Chunk(0, 0, 0, true, mapping, legacy)
        chunk.read(chunkBuf, 2)

        check(chunk.getBlockAt(0, -64, 0) == air) { "section -4 should be air" }
        check(chunk.getBlockAt(0, 0, 0) == stone) { "section 0 block 0 should be stone" }
        check(chunk.getBlockAt(1, 0, 0) == dirt) { "section 0 block 1 should be dirt" }
        // editing a 0-bit air section must resize V0 -> V1 correctly
        chunk.setBlockAt(2, -64, 0, stone)
        check(chunk.getBlockAt(2, -64, 0) == stone) { "V0 section must accept new block" }
        check(chunk.getBlockAt(0, -64, 0) == air) { "V0 section resize kept existing air" }
        // out-of-range y must not crash
        check(chunk.getBlockAt(0, 320, 0) == air)
        check(chunk.getBlockAt(0, -65, 0) == air)

        // SubChunkPacket absolute section Y mapping
        val subBuf = Unpooled.buffer()
        subBuf.writeByte(9)
        subBuf.writeByte(1)
        subBuf.writeByte(5) // section Y = 5
        subBuf.writeByte(1)
        VarInts.writeInt(subBuf, dirt)
        chunk.readSubChunkAtSectionY(5, subBuf)
        check(chunk.getBlockAt(0, 80, 0) == dirt) { "SubChunk section Y=5 should map to y=80" }

        // empty layer section resets to air
        val emptyBuf = Unpooled.buffer()
        emptyBuf.writeByte(9); emptyBuf.writeByte(0); emptyBuf.writeByte(0)
        chunk.readSubChunkAtSectionY(0, emptyBuf)
        check(chunk.getBlockAt(0, 0, 0) == air) { "layerCount=0 section should reset to air" }
    }
    println("ChunkParseSelfTest OK")
}
