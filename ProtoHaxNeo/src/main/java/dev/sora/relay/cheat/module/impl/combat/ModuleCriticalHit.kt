package dev.sora.relay.cheat.module.impl.combat

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.value.NamedChoice
import dev.sora.relay.game.event.EventPacketOutbound
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

class ModuleCriticalHit:CheatModule("CriticalHit","刀刀暴击", CheatCategory.COMBAT) {
	private var modeValue by listValue("Mode", ModuleCriticalHit.Mode.values(), Mode.EC)

	private var height = 1.2f
	private var lastTick = -1L

	private enum class Mode(override val choiceName: String) : NamedChoice {
		EC("Easecation"),
		VANILLA("Vanilla")
	}

	private var onPacketOutbound = handle<EventPacketOutbound> { event ->
		val packet = event.packet
		// 1.26.70 服务端权威移动下，主移动包是 PlayerAuthInputPacket；旧版 MovePlayerPacket 仅作兼容。
		val tick = when (packet) {
			is PlayerAuthInputPacket -> packet.tick
			is MovePlayerPacket -> packet.tick
			else -> return@handle
		}
		if (tick == lastTick) return@handle
		lastTick = tick
		when(modeValue) {
			Mode.EC -> {
				when (packet) {
					is MovePlayerPacket -> packet.position = Vector3f.from(packet.position.x, packet.position.y + height, packet.position.z)
					is PlayerAuthInputPacket -> packet.position = Vector3f.from(packet.position.x, packet.position.y + height, packet.position.z)
				}
				height -= 0.1f
				if (height <= 0.3f) height = 1.2f
			}
			Mode.VANILLA -> {
				when (packet) {
					is MovePlayerPacket -> {
						packet.position = packet.position.add(0.2f, 0.2f, 0.2f)
						packet.isOnGround = false
					}
					is PlayerAuthInputPacket -> {
						packet.position = packet.position.add(0.2f, 0.2f, 0.2f)
						packet.delta = Vector3f.from(packet.delta.x, -0.0784000015258789f, packet.delta.z)
					}
				}
			}
		}
	}
}
