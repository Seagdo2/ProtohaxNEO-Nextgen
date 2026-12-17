package dev.sora.relay.cheat.module.impl.misc

import com.google.gson.JsonParser
import dev.sora.relay.cheat.config.AbstractConfigManager
import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.game.event.EventPacketOutbound
import dev.sora.relay.game.utils.constants.DeviceOS
import dev.sora.relay.utils.jwtPayload
import dev.sora.relay.utils.logInfo
import dev.sora.relay.utils.signJWT
import dev.sora.relay.utils.toHexString
import org.cloudburstmc.protocol.bedrock.data.InputMode
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import kotlin.random.Random

class ModuleDeviceSpoof : CheatModule("DeviceSpoof","设备伪造", CheatCategory.MISC) {

    private var deviceIdValue by boolValue("DeviceId", true)
    private var platformValue by boolValue("Platform", true)

	private val handlePacketOutbound = handle<EventPacketOutbound> { event ->
		val packet = event.packet

		if (packet is LoginPacket) {
			val body = jwtPayload(packet.clientJwt ?: "") ?: return@handle
			// 关键修复：必须复用登录监听器的 keyPair 重签 clientJwt。
			// 之前这里新建 EncryptionUtils.createKeyPair()，会与 multiplayer token 的 cpk / 链身份不一致；
			// 同时不能改 DeviceOS：BDS 会校验 Login 的 DeviceOS 与 Xbox/PlayStation/Android title 认证平台一致，
			// 把 Android 改成 Nintendo 会被直接拒绝为 Guardian 146（NOT_AUTHENTICATED_FAST_FAIL）。
			val signer = event.session.netSession.loginKeyPair ?: run {
				logInfo("DeviceSpoof skipped LoginPacket rewrite: login key pair not ready")
				return@handle
			}
			if (deviceIdValue) {
				body.addProperty("ClientRandomId", Random.nextLong())
				body.addProperty("DeviceId", Random.nextBytes(ByteArray(16)).toHexString())
			}
			if (platformValue) {
				// 保留原 DeviceOS（认证平台），只伪装设备型号与输入模式
				body.addProperty("DeviceModel", "Nintendo Switch")
				body.addProperty("CurrentInputMode", 2) // Touch
			}

			packet.clientJwt = signJWT(AbstractConfigManager.DEFAULT_GSON.toJson(body), signer)
		} else if (platformValue && packet is PlayerAuthInputPacket) {
			packet.inputMode = InputMode.TOUCH
		}
	}
}
