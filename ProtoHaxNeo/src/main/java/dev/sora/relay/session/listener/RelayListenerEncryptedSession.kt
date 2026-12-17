package dev.sora.relay.session.listener

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.sora.relay.cheat.config.AbstractConfigManager
import dev.sora.relay.session.MinecraftRelayPacketListener
import dev.sora.relay.session.MinecraftRelaySession
import dev.sora.relay.utils.base64Decode
import dev.sora.relay.utils.jwtPayload
import dev.sora.relay.utils.jwtPayloadString
import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import dev.sora.relay.utils.signJWT
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm
import org.cloudburstmc.protocol.bedrock.data.auth.AuthType
import org.cloudburstmc.protocol.bedrock.data.auth.CertificateChainPayload
import org.cloudburstmc.protocol.bedrock.data.auth.TokenPayload
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.ClientToServerHandshakePacket
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket
import org.cloudburstmc.protocol.bedrock.packet.ServerToClientHandshakePacket
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils
import java.time.Instant
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Lumina EncryptedLoginPacketListener 同款登录/加密协商：
 *
 * 1. 收到本地 LoginPacket：用中继自己的 keyPair 重写登录链/皮肤（真实微软账号子类会换成官方链），
 *    暂存 LoginPacket 并触发连接上游；**不立刻把 Login 发给上游**，而是等上游 NetworkSettings。
 * 2. 收到上游 NetworkSettingsPacket：按阈值设置上游侧压缩算法，然后立即把暂存的 Login 发给上游；
 *    消费上游 NetworkSettings，不再转发给本地客户端（本地客户端在 AutoCodec 阶段已拿到本地 NetworkSettings）。
 * 3. 收到上游 ServerToClientHandshakePacket：用中继私钥解出共享密钥，在上游会话启用加密，
 *    立即回 ClientToServerHandshake；消费该包，本地客户端保持明文，由中继透明转发。
 */
open class RelayListenerEncryptedSession() : MinecraftRelayPacketListener {

    constructor(session: MinecraftRelaySession) : this() {
        this.session = session
    }

    protected val keyPair = EncryptionUtils.createKeyPair()

    /** 供 MinecraftRelay 写入 session.loginKeyPair，保证 v1.4.9 模块（如 DeviceSpoof）重签 clientJwt 时密钥一致 */
    val loginKeyPair get() = keyPair

    lateinit var session: MinecraftRelaySession

    protected var loginPacket: LoginPacket? = null

    open override fun onPacketInbound(packet: BedrockPacket): Boolean {
        when (packet) {
            is NetworkSettingsPacket -> {
                val threshold = packet.compressionThreshold
                val algorithm = if (threshold > 0) {
                    packet.compressionAlgorithm
                } else {
                    PacketCompressionAlgorithm.NONE
                }
                val pendingLogin = loginPacket
                if (pendingLogin == null) {
                    logError("upstream NetworkSettings arrived before LoginPacket")
                    session.sendDisconnectAndClose("登录流程异常：未保存 LoginPacket")
                    return false
                }
                // NetherNet 1.26.50+ 登录信封使用 Token 字段（与 WebRTC offer 的 a=identity token 相同）；
                // CertificateChainPayload 序列化时 Token 恒为空，因此 NetherNet 上游改用 TokenPayload。
                val mpToken = session.netherNetToken
                if (session.upstreamViaNetherNet && !mpToken.isNullOrBlank()) {
                    val authType = when (pendingLogin.authPayload?.authType) {
                        AuthType.SELF_SIGNED -> AuthType.SELF_SIGNED
                        AuthType.GUEST -> AuthType.GUEST
                        else -> AuthType.FULL
                    }
                    pendingLogin.authPayload = TokenPayload(mpToken, authType)
                    logInfo("NetherNet upstream login uses multiplayer TokenPayload (${authType.name})")
                }
                val sent = try {
                    session.runOnClientEventLoop { c ->
                        c.setCompression(algorithm)
                        c.sendPacketImmediately(pendingLogin)
                    }
                } catch (t: Throwable) {
                    logError("apply upstream NetworkSettings", t)
                    false
                }
                if (sent) {
                    loginPacket = null
                    logInfo("upstream compression=${algorithm} (threshold=$threshold), sent LoginPacket")
                } else {
                    session.sendDisconnectAndClose("上游服务器连接已断开")
                }
                return false
            }

            is ServerToClientHandshakePacket -> {
                try {
                    val jwtSplit = packet.jwt.split(".")
                    val headerObject = JsonParser.parseString(base64Decode(jwtSplit[0]).toString(Charsets.UTF_8)).asJsonObject
                    val payloadObject = JsonParser.parseString(base64Decode(jwtSplit[1]).toString(Charsets.UTF_8)).asJsonObject
                    val serverKey = EncryptionUtils.parseKey(headerObject.get("x5u").asString)
                    val key = EncryptionUtils.getSecretKey(
                        keyPair.private,
                        serverKey,
                        base64Decode(payloadObject.get("salt").asString)
                    )
                    val enabled = session.runOnClientEventLoop { c ->
                        c.enableEncryption(key)
                        c.sendPacketImmediately(ClientToServerHandshakePacket())
                    }
                    if (!enabled) {
                        logError("cannot enable encryption: upstream session missing")
                        session.sendDisconnectAndClose("上游服务器连接已断开")
                    } else {
                        logInfo("upstream encryption handshake completed")
                    }
                } catch (t: Throwable) {
                    logError("encryption handshake failed", t)
                    session.sendDisconnectAndClose("加密握手失败: ${t.message ?: t}")
                }
                return false
            }
        }
        return true
    }

    open override fun onPacketOutbound(packet: BedrockPacket): Boolean {
        if (packet is LoginPacket) {
            try {
                session.netherNetKeyPair = keyPair
                rewriteSelfSignedLogin(packet)
                session.netherNetToken = buildOfflineMultiplayerToken(packet)
                loginPacket = packet
                session.connectUpstreamOnce()
            } catch (t: Throwable) {
                logError("offline login preprocessing failed", t)
                session.sendDisconnectAndClose("登录失败: ${t.message ?: t}")
            }
            // Lumina：登录包先被登录监听器消费，待上游 NetworkSettings 到达后再立即发送
            return false
        }
        return true
    }

    /**
     * NetherNet 离线/自签名场景使用的 multiplayer token（cpk 与 LoginPacket 的 keyPair 一致）：
     * 结构按 bedrock-protocol 的 OIDC offline token 构造，供 WebRTC offer 的 a=identity 断言使用。
     */
    protected fun buildOfflineMultiplayerToken(packet: LoginPacket): String {
        val extraData = extractExtraData(packet)
        val publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded)
        val now = Instant.now().epochSecond
        val payload = JsonObject().apply {
            addProperty("cpk", publicKey)
            addProperty("xid", extraData.get("XUID")?.takeIf { it.isJsonPrimitive }?.asString ?: "0")
            addProperty("xname", extraData.get("displayName")?.takeIf { it.isJsonPrimitive }?.asString ?: "ProtoHaxUser")
            val identity = extraData.get("identity")?.takeIf { it.isJsonPrimitive }?.asString
                ?: "00000000-0000-0000-0000-000000000000"
            addProperty("identity", identity)
            addProperty("leguuid", identity)
            addProperty("mid", "")
            addProperty("nbf", now - 60)
            addProperty("exp", now + TimeUnit.HOURS.toSeconds(1))
            addProperty("iat", now)
            addProperty("iss", "self")
            addProperty("aud", "api://auth-minecraft-services/multiplayer")
        }
        return signJWT(AbstractConfigManager.DEFAULT_GSON.toJson(payload), keyPair)
    }

    /**
     * 离线/自签名登录链：按 Lumina forgeAuthData 生成带 nbf/exp/iat/iss/certificateAuthority 的自签名链，
     * 皮肤 JWT 用中继 keyPair 重签，这样上游发来的加密握手可由中继自己解开。
     */
    protected fun rewriteSelfSignedLogin(packet: LoginPacket) {
        val extraData = extractExtraData(packet)

        val publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded)
        val now = Instant.now().epochSecond
        val payload = JsonObject().apply {
            addProperty("nbf", (now - 1).toInt())
            addProperty("exp", (now + TimeUnit.DAYS.toSeconds(1)).toInt())
            addProperty("iat", now.toInt())
            addProperty("iss", "self")
            addProperty("certificateAuthority", true)
            addProperty("identityPublicKey", publicKey)
            add("extraData", extraData)
        }
        packet.authPayload = CertificateChainPayload(
            listOf(signJWT(AbstractConfigManager.DEFAULT_GSON.toJson(payload), keyPair)),
            AuthType.SELF_SIGNED
        )

        val skinPayload = jwtPayloadString(packet.clientJwt ?: "")
            ?: AbstractConfigManager.DEFAULT_GSON.toJson(JsonObject().apply {
                addProperty("SkinId", "")
                addProperty("SkinData", "")
            })
        packet.clientJwt = signJWT(skinPayload, keyPair)
    }

    /**
     * 1.26.70 客户端登录信封同时带 Certificate 与 Token 时，Cloudburst 优先解析成 TokenPayload
     * （会丢失 Certificate 里的 extraData）。这里从 TokenPayload 的 JWT 声明或传统链的 extraData
     * 两种来源提取玩家名称/XUID/UUID，避免本地客户端登录后变成默认的 ProtoHaxUser。
     */
    private fun extractExtraData(packet: LoginPacket): JsonObject {
        val auth = packet.authPayload
        if (auth is CertificateChainPayload) {
            val chainPayload = auth.chain.firstNotNullOfOrNull { jwt ->
                jwtPayload(jwt)?.takeIf { it.has("extraData") }
            }
            chainPayload?.getAsJsonObject("extraData")?.let { return it }
        }
        if (auth is TokenPayload) {
            jwtPayload(auth.token)?.let { claims ->
                val displayName = claims.get("xname")?.takeIf { it.isJsonPrimitive }?.asString
                    ?: claims.get("displayName")?.takeIf { it.isJsonPrimitive }?.asString
                val xuid = claims.get("xid")?.takeIf { it.isJsonPrimitive }?.asString
                    ?: claims.get("XUID")?.takeIf { it.isJsonPrimitive }?.asString
                val identity = claims.get("leguuid")?.takeIf { it.isJsonPrimitive }?.asString
                    ?: claims.get("identity")?.takeIf { it.isJsonPrimitive }?.asString
                if (!displayName.isNullOrBlank() || !xuid.isNullOrBlank() || !identity.isNullOrBlank()) {
                    return JsonObject().apply {
                        addProperty("displayName", displayName ?: "ProtoHaxUser")
                        addProperty("XUID", xuid ?: "0")
                        addProperty("identity", identity ?: "00000000-0000-0000-0000-000000000000")
                    }
                }
            }
        }
        return JsonObject().apply {
            addProperty("displayName", "ProtoHaxUser")
            addProperty("XUID", "0")
            addProperty("identity", "00000000-0000-0000-0000-000000000000")
        }
    }
}