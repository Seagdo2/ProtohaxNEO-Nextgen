package dev.sora.relay.game.world

import dev.sora.relay.game.GameSession
import dev.sora.relay.game.event.*
import dev.sora.relay.game.registry.BlockDefinition
import dev.sora.relay.game.registry.BlockMapping
import dev.sora.relay.game.utils.constants.Dimension
import dev.sora.relay.game.world.chunk.Chunk
import dev.sora.relay.utils.logError
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import org.cloudburstmc.math.vector.Vector3i
import org.cloudburstmc.protocol.bedrock.data.SubChunkRequestResult
import org.cloudburstmc.protocol.bedrock.packet.*
import kotlin.math.floor

abstract class WorldwideBlockStorage(protected val session: GameSession, override val eventManager: EventManager) : Listenable {

	val chunks = ConcurrentHashMap<Long, Chunk>()

	@Volatile
	var dimension = Dimension.OVERWORLD
		protected set

	@Volatile
	var viewDistance = -1
		protected set

	private fun cleanUp() {
		chunks.forEach { (_, chunk) ->
			session.eventManager.emit(EventChunkUnload(session, chunk))
		}
		chunks.clear()
	}

	private val handleDisconnect = handle<EventDisconnect> {
		cleanUp()
	}

	private val handlePacketInbound = handle<EventPacketInbound> { event ->
		val packet = event.packet

		if (packet is LevelChunkPacket) {
			// 1.26.x 的生物群系按需响应：复用 LevelChunkPacket 但 data 不是子区块数据，不能覆盖/清空已有区块。
			if (packet.isClientBiomeUpdate) return@handle
			chunkOutOfRangeCheck()
			val chunk = Chunk(packet.chunkX, packet.chunkZ, dimension,
				dimension == Dimension.OVERWORLD && (!session.netSessionInitialized || session.netSession.codec.protocolVersion >= 440),
				session.blockMapping, session.legacyBlockMapping)
			if (!packet.isCachingEnabled && !packet.isRequestSubChunks) {
				val buf = packet.data.retainedDuplicate()
				session.scope.launch {
					try {
						chunk.read(buf, packet.subChunksLength)
					} catch (t: Throwable) {
						logError("exception thrown whilst read chunk", t)
					} finally {
					    buf.release()
					}
				}
			} else if (packet.isCachingEnabled && !packet.isRequestSubChunks) {
				packet.blobIds.forEachIndexed { index, blobId ->
					if (index >= packet.subChunksLength) return@forEachIndexed
					session.cacheManager.registerCacheCallback(blobId) {
						try {
							chunk.readSubChunkAuto(index, it)
						} catch (t: Throwable) {
							logError("exception thrown whilst read cached chunk (${chunk.x}, ${chunk.z}, index=$index)", t)
						}
					}
				}
			} // we handle SubChunkPackets for isCachingEnabled && isRequestSubChunks cases
			chunks[chunk.hash] = chunk
			session.eventManager.emit(EventChunkLoad(session, chunk))
		} else if (packet is ChunkRadiusUpdatedPacket) {
			viewDistance = packet.radius
			chunkOutOfRangeCheck()
		} else if (packet is ChangeDimensionPacket) {
			cleanUp()
			session.eventManager.emit(EventDimensionChange(session, dimension))
		} else if (packet is UpdateBlockPacket && packet.dataLayer == 0) {
			setBlockIdAt(packet.blockPosition.x, packet.blockPosition.y, packet.blockPosition.z, packet.definition.runtimeId)
		} else if (packet is SubChunkPacket && packet.dimension == dimension) {
			// SubChunkPacket: centerPosition = (chunkX, sectionY, chunkZ)，offset 也是相对 (chunk, sectionY, chunk)；
			// sectionY 是绝对子区块 Y（Overworld 384 格世界为 -4..19），不能对 Nether/End 硬编码 +4。
			val centerPos = packet.centerPosition
			packet.subChunks.forEach { sub ->
				val chunkX = centerPos.x + sub.position.x
				val chunkZ = centerPos.z + sub.position.z
				val sectionY = centerPos.y + sub.position.y
				val chunk = getChunk(chunkX, chunkZ) ?: return@forEach
				when (sub.result) {
					SubChunkRequestResult.SUCCESS -> {
						if (sub.data.readableBytes() == 0) {
							// 命中客户端缓存但中继需要数据：向客户端请求缺失 blob，收到 ClientCacheMissResponse 后解析。
							sub.blobId?.let { blobId ->
								session.cacheManager.registerCacheCallback(blobId) {
									try {
										chunk.readSubChunkAtSectionY(sectionY, it)
									} catch (t: Throwable) {
										logError("exception thrown whilst read cached subchunk ($chunkX, $sectionY, $chunkZ)", t)
									}
								}
							}
						} else {
							val buf = sub.data.retainedDuplicate()
							session.scope.launch {
								try {
									chunk.readSubChunkAtSectionY(sectionY, buf)
								} catch (t: Throwable) {
									logError("exception thrown whilst read subchunk ($chunkX, $sectionY, $chunkZ)", t)
								} finally {
									buf.release()
								}
							}
						}
					}
					SubChunkRequestResult.SUCCESS_ALL_AIR -> {
						chunk.clearSectionAtSectionY(sectionY)
					}
					else -> {}
				}
			}
		}
	}

	protected fun chunkOutOfRangeCheck() {
		if (viewDistance <= 0) return
		val playerChunkX = floor(session.thePlayer.posX).toInt() shr 4
		val playerChunkZ = floor(session.thePlayer.posZ).toInt() shr 4
		chunks.entries.removeIf { (_, chunk) ->
			val bl = !chunk.isInRadius(playerChunkX, playerChunkZ, viewDistance+1)
			if (bl) {
				val event = EventChunkUnload(session, chunk)
				session.eventManager.emit(event)
			}
			bl
		}
	}

	fun getBlockIdAt(x: Int, y: Int, z: Int): Int {
		val chunk = getChunkAt(x, z) ?: return session.blockMapping.airId
		return chunk.getBlockAt(x and 0x0f, y, z and 0x0f)
	}

	fun getBlockAt(x: Int, y: Int, z: Int): BlockDefinition {
		// v1.4.2: 直接从 StartGame 建立的 BlockMapping 查询，避免 hashed runtime id 与 codecHelper 不一致/强转失败。
		return session.blockMapping.getDefinition(getBlockIdAt(x, y, z))
	}

	fun getBlockAt(vec: Vector3i)
		= getBlockAt(vec.x, vec.y, vec.z)

	fun getBlockIdAt(vec: Vector3i)
		= getBlockIdAt(vec.x, vec.y, vec.z)

	fun setBlockIdAt(x: Int, y: Int, z: Int, id: Int) {
		val chunk = getChunkAt(x, z) ?: return
		chunk.setBlockAt(x and 0x0f, y, z and 0x0f, id)
	}

//	fun setBlockAt(x: Int, y: Int, z: Int, name: String) {
//		setBlockIdAt(x, y, z, session.blockMapping.getRuntimeByIdentifier(name))
//	}

	fun setBlockAt(x: Int, y: Int, z: Int, block: BlockDefinition) {
		setBlockIdAt(x, y, z, block.runtimeId)
	}

	/**
	 * get chunk by chunk position
	 */
	fun getChunk(chunkX: Int, chunkZ: Int): Chunk? {
		return chunks[Chunk.hash(chunkX, chunkZ)]
	}

	/**
	 * get chunk by actual position
	 */
	fun getChunkAt(x: Int, z: Int): Chunk? {
		return getChunk(x shr 4, z shr 4)
	}
}
