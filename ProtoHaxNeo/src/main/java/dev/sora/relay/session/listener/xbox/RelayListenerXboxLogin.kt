package dev.sora.relay.session.listener.xbox

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.sora.relay.cheat.config.AbstractConfigManager
import dev.sora.relay.session.MinecraftRelaySession
import dev.sora.relay.session.listener.RelayListenerEncryptedSession
import dev.sora.relay.utils.HttpUtils
import dev.sora.relay.utils.base64Decode
import dev.sora.relay.utils.jwtPayload
import dev.sora.relay.utils.jwtPayloadString
import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import dev.sora.relay.utils.signJWT
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.cloudburstmc.protocol.bedrock.data.auth.AuthType
import org.cloudburstmc.protocol.bedrock.data.auth.CertificateChainPayload
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket
import java.io.Reader
import java.security.KeyPair
import java.security.PublicKey
import java.time.Instant
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

class RelayListenerXboxLogin(val accessToken: String, val deviceInfo: XboxDeviceInfo) : RelayListenerEncryptedSession() {

    constructor(accessToken: String, deviceInfo: XboxDeviceInfo, session: MinecraftRelaySession) : this(accessToken, deviceInfo) {
        this.session = session
    }

    private var chainExpires = 0L
    private var playfabXsts: XboxLiveAuth.XstsToken? = null
    private val tokenExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "XboxMultiplayerToken").apply { isDaemon = true }
    }
    private var tokenFuture: Future<String?>? = null
    private var identityToken = ""
        get() {
            if (field.isEmpty()) {
                val bundle = XboxLiveAuth.authenticateBedrockFull(accessToken, deviceInfo)
                playfabXsts = bundle.playfabXsts
                field = bundle.xsts.authorizationHeader()
                // 与拉取 Bedrock 证书链并行获取 multiplayer token，缩短本地客户端等待首包的时间
                val publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded)
                tokenFuture = runCatching {
                    tokenExecutor.submit(Callable {
                        try {
                            XboxLiveAuth.fetchMultiplayerToken(bundle.playfabXsts, publicKey).also {
                                logInfo("NetherNet multiplayer token acquired")
                            }
                        } catch (t: Throwable) {
                            logError("NetherNet multiplayer token unavailable", t)
                            null
                        }
                    })
                }.getOrNull()
            }
            return field
        }
    private var chain: List<String>? = null
        get() {
            if (field == null || chainExpires < Instant.now().epochSecond) {
                val chains = fetchChain(identityToken, keyPair)
                field = chains

                // search for chain expiry
                chainExpires = 0L
                chains.forEach { jwt ->
                    val expires = jwtPayload(jwt)?.get("exp") ?: return@forEach
                    if (expires.isJsonPrimitive && expires.asJsonPrimitive.isNumber && (chainExpires == 0L || expires.asLong < chainExpires)) {
                        chainExpires = expires.asLong
                    }
                }
            }
            return field
        }

    fun forceFetchChain() {
        chain
    }

    override fun onPacketOutbound(packet: BedrockPacket): Boolean {
        if (packet is LoginPacket) {
            try {
                // 3.0：链数据包改为 CertificateChainPayload，皮肤 JWT 单独放在 clientJwt
                packet.authPayload = CertificateChainPayload(chain!!, AuthType.FULL)
                val clientPayload = jwtPayloadString(packet.clientJwt ?: "")
                if (clientPayload != null) {
                    packet.clientJwt = signJWT(clientPayload, keyPair)
                }
                session.netherNetKeyPair = keyPair
                session.netherNetToken = try {
                    val acquired = tokenFuture?.get(28, TimeUnit.SECONDS)
                    if (acquired != null) {
                        acquired
                    } else {
                        val publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded)
                        XboxLiveAuth.fetchMultiplayerToken(playfabXsts, publicKey).also {
                            logInfo("NetherNet multiplayer token acquired (retry)")
                        }
                    }
                } catch (t: Throwable) {
                    logError("NetherNet multiplayer token unavailable, falling back to self-signed multiplayer token (online upstream servers will reject with HTTP 401)", t)
                    runCatching { buildOfflineMultiplayerToken(packet) }.getOrNull()
                } finally {
                    runCatching { tokenExecutor.shutdownNow() }
                }
                loginPacket = packet
                // 与 Lumina XboxLoginPacketListener 一致：登录监听器消费 Login，等上游 NetworkSettings 后再发
                session.connectUpstreamOnce()
                logInfo("login chain prepared (Xbox full auth)")
            } catch (e: Throwable) {
                logError("login failed", e)
                session.sendDisconnectAndClose("微软登录失败: ${e.message ?: e}")
            }
            return false
        }

        return true
    }


    companion object {

        /** 与 codec、RelayListenerAutoCodec 保持一致的客户端版本 */
        const val GAME_VERSION = "1.26.70"

        fun fetchIdentityToken(accessToken: String, deviceInfo: XboxDeviceInfo): String {
            // 恢复完整基岩版认证链：MSA → Xbox UserToken → DeviceToken → SISU TitleToken → XSTS。
            // multiplayer.minecraft.net 与多人服务器会校验 DeviceToken/TitleToken；只发裸 XSTS 会登录失败。
            val xstsToken = XboxLiveAuth.authenticateBedrock(accessToken, deviceInfo)
            return xstsToken.authorizationHeader()
        }

        fun fetchRawChain(identityToken: String, publicKey: PublicKey): Reader {
            // then, we can request the chain
            val data = JsonObject().apply {
                addProperty("identityPublicKey", Base64.getEncoder().withoutPadding().encodeToString(publicKey.encoded))
            }
            val request = Request.Builder()
                .url("https://multiplayer.minecraft.net/authentication")
                .post(AbstractConfigManager.DEFAULT_GSON.toJson(data).toRequestBody("application/json".toMediaType()))
                .header("Client-Version", GAME_VERSION)
                .header("Authorization", identityToken)
                .build()
            val response = HttpUtils.client.newCall(request).execute()
            if (response.code != 200) {
                val errorText = response.use { it.body?.string().orEmpty() }
                throw XboxLiveAuth.XboxAuthException(
                    null,
                    "Minecraft 登录链获取失败 (HTTP ${response.code}): ${errorText.take(300)}"
                )
            }

            return response.body!!.charStream()
        }

        fun fetchChain(identityToken: String, keyPair: KeyPair): List<String> {
            val rawChain = JsonParser.parseReader(fetchRawChain(identityToken, keyPair.public)).asJsonObject
            val chains = rawChain.get("chain")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: throw XboxLiveAuth.XboxAuthException(null, "Minecraft 登录链响应缺少 chain")
            if (chains.size() == 0) {
                throw XboxLiveAuth.XboxAuthException(null, "Minecraft 登录链为空")
            }

            // add the self-signed jwt
            val identityPubKey = JsonParser.parseString(base64Decode(chains.get(0).asString.split(".")[0]).toString(Charsets.UTF_8)).asJsonObject

            val jwt = signJWT(AbstractConfigManager.DEFAULT_GSON.toJson(JsonObject().apply {
                addProperty("certificateAuthority", true)
                addProperty("exp", (Instant.now().epochSecond + TimeUnit.HOURS.toSeconds(6)).toInt())
                addProperty("nbf", (Instant.now().epochSecond - TimeUnit.HOURS.toSeconds(6)).toInt())
                addProperty("identityPublicKey", identityPubKey.get("x5u").asString)
            }), keyPair)

            val list = mutableListOf(jwt)
            list.addAll(chains.map { it.asString })
            return list
        }
    }
}