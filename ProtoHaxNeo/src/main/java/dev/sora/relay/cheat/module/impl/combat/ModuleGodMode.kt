package dev.sora.relay.cheat.module.impl.combat

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.value.NamedChoice
import dev.sora.relay.game.entity.EntityPlayerSP
import dev.sora.relay.game.event.EventPacketOutbound
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

class ModuleGodMode:CheatModule("GodMode","上帝模式", CheatCategory.COMBAT) {
	private var modeValue by listValue("Mode",ModuleGodMode.Mode.values(),Mode.POS)

	private enum class Mode(override val choiceName: String) : NamedChoice {
		POS("AddPos"),
		ATTACK("Attack")
	}

	private var handling = false
	private var lastTick = -1L

	private var onPacketOutbound = handle<EventPacketOutbound> { event ->
		val packet = event.packet
		// 1.26.70 主移动包是 PlayerAuthInputPacket：每个 tick 只处理一次，避免对每个出站包都刷包。
		if (handling || packet !is PlayerAuthInputPacket) return@handle
		if (packet.tick == lastTick) return@handle
		lastTick = packet.tick
		handling = true
		try {
			when(modeValue) {
				Mode.POS -> {
					event.session.netSession.outboundPacket(MovePlayerPacket().apply {
						runtimeEntityId = session.thePlayer.runtimeEntityId
						position = session.thePlayer.vec3Position.add(1000.0,1000.0,1000.0)
						rotation = session.thePlayer.vec3Rotation
						mode = MovePlayerPacket.Mode.NORMAL
						isOnGround = false
						tick = event.session.thePlayer.tickExists
					})
				}
				Mode.ATTACK -> {
					// 重入保护：attackEntity 内部的 session.sendPacket 会再次触发 EventPacketOutbound。
					session.thePlayer.attackEntity(session.thePlayer, EntityPlayerSP.SwingMode.NONE,false,false)
				}
			}
		} finally {
			handling = false
		}
	}
}
