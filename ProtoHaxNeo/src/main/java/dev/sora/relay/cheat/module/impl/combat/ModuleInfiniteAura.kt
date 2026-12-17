package dev.sora.relay.cheat.module.impl.combat

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.module.impl.combat.ModuleAntiBot.isBot
import dev.sora.relay.cheat.module.impl.combat.ModuleTeams.isTeammate
import dev.sora.relay.game.GameSession
import dev.sora.relay.game.entity.Entity
import dev.sora.relay.game.entity.EntityPlayer
import dev.sora.relay.game.entity.EntityPlayerSP
import dev.sora.relay.game.event.EventTick
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes
import kotlin.math.pow

class ModuleInfiniteAura:CheatModule("InfiniteAura","百米大刀",CheatCategory.COMBAT) {
	private var rangeValue by floatValue("Range", 15f, 7f..80f)
	private var reversePriorityValue by boolValue("ReversePriority", false)
	private var swingValue by listValue("Swing", EntityPlayerSP.SwingMode.values(), EntityPlayerSP.SwingMode.BOTH)
	private val cpsValue = clickValue()

	// 保留原字段兼容已有配置文件读取。
	val POS_Y_MAX = 2.0e9
	val MAX_RANGE = 500
	val ATTACK_COUNT = 3
	val AUTO_INTERVAL = 15
	val COLLISION_X_MIN = 1.3
	val COLLISION_Y_MIN = 1.3

	override fun onEnable() {
		super.onEnable()
		session.targetName = "None"
	}

	override fun onDisable() {
		super.onDisable()
		session.targetName = "None"
	}

	private val handleTick = handle<EventTick> { event ->
		val session = event.session
		if (!session.thePlayer.isAliveEntity()) return@handle
		val range = rangeValue.pow(2)

		val entityList = session.theWorld.entityMap.values.filter {
			it is EntityPlayer
				&& it !== session.thePlayer
				&& it.distanceSq(session.thePlayer) < range
				&& !it.isBot()
				&& !it.isTeammate()
		}

		if (entityList.isEmpty()) {
			session.targetName = "None"
			return@handle
		}

		val aimTarget = selectEntity(session, entityList)
		session.targetName = aimTarget.metadata[EntityDataTypes.NAME]?.toString() ?: aimTarget.toString()

		if (cpsValue.range.first >= 20 || cpsValue.canClick) {
			session.thePlayer.attackEntity(aimTarget, swingValue, true, false)
			cpsValue.click()
		}
	}

	private fun EntityPlayerSP.isAliveEntity(): Boolean =
		(attributes[dev.sora.relay.game.utils.constants.Attribute.HEALTH]?.value ?: 20f) > 0f

	private fun selectEntity(session: GameSession, entityList: List<Entity>): Entity {
		return entityList.sortedBy { it.distanceSq(session.thePlayer) }.let { if (!reversePriorityValue) it.first() else it.last() }
	}
}
