package dev.sora.relay.session.listener.xbox

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.sora.relay.utils.logInfo
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 完整的 Xbox Live / Xbox Title / Bedrock 认证链。
 *
 * 基岩版（尤其是多人服务器）不仅校验 MSA → Xbox UserToken，还会校验 XSTS 中是否带有
 * "设备令牌 + 标题令牌(TitleToken)"。只发 user.auth.xboxlive.com + 裸 XSTS 虽然部分接口能过，
 * 但进入服务器会在 multiplayer.minecraft.net/authentication 或后续握手被拒绝，因此这里按
 * LuminaClient / 原 ProtoHax 的流程恢复完整链路：
 *
 *   MSA access_token
 *     ├─ user.auth.xboxlive.com/user/authenticate   → UserToken
 *     ├─ device.auth.xboxlive.com/device/authenticate → DeviceToken（P-256 设备密钥 + Signature）
 *     ├─ sisu.xboxlive.com/authenticate + /authorize → TitleToken（Android/iOS）
 *     │   或 title.auth.xboxlive.com/title/authenticate → TitleToken（Nintendo）
 *     └─ xsts.auth.xboxlive.com/xsts/authorize       → XSTS（带 User/Device/TitleToken）
 *
 * 设备密钥 / SISU 代码等价于原工程使用的 coelho msftauth，避免旧依赖已从仓库下线的问题。
 */
object XboxLiveAuth {

    private const val USER_AUTH_URL = "https://user.auth.xboxlive.com/user/authenticate"
    private const val DEVICE_AUTH_URL = "https://device.auth.xboxlive.com/device/authenticate"
    private const val SISU_AUTH_URL = "https://sisu.xboxlive.com/authenticate"
    private const val SISU_AUTHORIZE_URL = "https://sisu.xboxlive.com/authorize"
    private const val TITLE_AUTH_URL = "https://title.auth.xboxlive.com/title/authenticate"
    private const val XSTS_URL = "https://xsts.auth.xboxlive.com/xsts/authorize"
    private const val MSA_SCOPE = "service::user.auth.xboxlive.com::MBI_SSL"
    const val BEDROCK_RELYING_PARTY = "https://multiplayer.minecraft.net/"
    const val PLAYFAB_RELYING_PARTY = "https://b980a380.minecraft.playfabapi.com/"
    private const val PLAYFAB_LOGIN_URL = "https://20ca2.playfabapi.com/Client/LoginWithXbox"
    private const val BEDROCK_SESSION_START_URL = "https://authorization.franchise.minecraft-services.net/api/v1.0/session/start"
    private const val MULTIPLAYER_SESSION_START_URL = "https://authorization.franchise.minecraft-services.net/api/v1.0/multiplayer/session/start"

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val JSON = "application/json; charset=utf-8".toMediaType()

    private data class HttpResult(val code: Int, val text: String, val headers: Headers)

    private class SisuSession(val sessionId: String, val state: String)

    data class UserToken(val token: String, val userHash: String)

    data class DeviceToken(val token: String, val did: String)

    data class TitleToken(val token: String)

    data class XstsToken(val token: String, val userHash: String, val xuid: String, val notAfter: String) {
        /** 基岩版 Authorization 头固定格式 */
        fun authorizationHeader(): String = "XBL3.0 x=$userHash;$token"
        val expiresAt: Long get() = runCatching { Instant.parse(notAfter).epochSecond }.getOrDefault(0L)
    }

    class XboxAuthException(val xerr: Long?, message: String) : IllegalStateException(message)

    /**
     * Xbox 设备证明密钥（P-256 / ES256）。与 coelho XboxDeviceKey 的签名格式保持一致：
     * [4字节版本=1][8字节 Windows FILETIME][64字节 raw r||s(ECDSA)] → Base64。
     */
    private class EcDeviceKey {
        private val keyPair: KeyPair
        val id: String = UUID.randomUUID().toString()

        init {
            val gen = KeyPairGenerator.getInstance("EC")
            gen.initialize(ECGenParameterSpec("secp256r1"))
            keyPair = gen.generateKeyPair()
        }

        fun proofKeyJson(): JsonObject {
            val publicKey = keyPair.public as ECPublicKey
            return JsonObject().apply {
                addProperty("alg", "ES256")
                addProperty("crv", "P-256")
                addProperty("kty", "EC")
                addProperty("use", "sig")
                addProperty("x", base64Url(fixed32(publicKey.w.affineX)))
                addProperty("y", base64Url(fixed32(publicKey.w.affineY)))
            }
        }

        fun sign(path: String, authHeader: String?, method: String, body: ByteArray?): String {
            val time = (Instant.now().epochSecond + 11644473600L) * 10000000L
            val bodyLength = body?.size ?: 0
            val buffer = ByteBuffer.allocate(96 + bodyLength + path.length + method.length + (authHeader?.length ?: 0))
            buffer.order(ByteOrder.BIG_ENDIAN)
            buffer.put(byteArrayOf(0, 0, 0, 1, 0))
            buffer.putLong(time)
            buffer.put(0)
            buffer.put(method.toByteArray(StandardCharsets.US_ASCII))
            buffer.put(0)
            buffer.put(path.toByteArray(StandardCharsets.US_ASCII))
            buffer.put(0)
            if (!authHeader.isNullOrEmpty()) {
                buffer.put(authHeader.toByteArray(StandardCharsets.US_ASCII))
            }
            buffer.put(0)
            if (body != null) buffer.put(body)
            buffer.put(0)

            val signer = Signature.getInstance("SHA256withECDSA")
            signer.initSign(keyPair.private as ECPrivateKey)
            signer.update(buffer.array(), 0, buffer.position())
            val (r, s) = parseDerEcdsa(signer.sign())

            val out = ByteBuffer.allocate(12 + 64).order(ByteOrder.BIG_ENDIAN)
            out.putInt(1)
            out.putLong(time)
            out.put(fixed32(r))
            out.put(fixed32(s))
            return Base64.getEncoder().encodeToString(out.array())
        }

        private fun parseDerEcdsa(der: ByteArray): Pair<BigInteger, BigInteger> {
            var index = 0
            require((der[index++].toInt() and 0xff) == 0x30) { "invalid DER sequence" }
            var seqLen = der[index++].toInt() and 0xff
            if ((seqLen and 0x80) != 0) {
                val count = seqLen and 0x7f
                seqLen = 0
                repeat(count) { seqLen = (seqLen shl 8) or (der[index++].toInt() and 0xff) }
            }
            fun readInteger(): BigInteger {
                require((der[index++].toInt() and 0xff) == 0x02) { "invalid DER integer" }
                val len = der[index++].toInt() and 0xff
                val value = BigInteger(1, der.copyOfRange(index, index + len))
                index += len
                return value
            }
            return readInteger() to readInteger()
        }
    }

    private val deviceKey = EcDeviceKey()

    fun authenticateUser(msaAccessToken: String): UserToken {
        // v1 Live Connect / XAL token 用 t=；少数新 token 需要 d=，400/401 时自动重试一次
        var result = postUserAuth("t=$msaAccessToken")
        if (result.code == 400 || result.code == 401) {
            result = postUserAuth("d=$msaAccessToken")
        }

        val body = parseObject(result.text)
        if (result.code != 200 || body == null) {
            val xerr = readXErr(body)
            throw XboxAuthException(
                xerr,
                describeXerr(xerr) ?: "Xbox 用户认证失败 (${result.code}): ${result.text.take(400)}"
            )
        }
        val claims = body.get("DisplayClaims")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("xui")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.takeIf { it.size() > 0 }?.get(0)?.takeIf { it.isJsonObject }?.asJsonObject
        val token = body.get("Token")?.takeIf { it.isJsonPrimitive }?.asString
        val uhs = claims?.get("uhs")?.takeIf { it.isJsonPrimitive }?.asString
        if (token.isNullOrEmpty() || uhs.isNullOrEmpty()) {
            throw XboxAuthException(null, "Xbox 用户认证响应缺少 Token/uhs: ${result.text.take(300)}")
        }
        return UserToken(token, uhs)
    }

    private fun postUserAuth(rpsTicket: String): HttpResult {
        val payload = JsonObject().apply {
            addProperty("RelyingParty", "http://auth.xboxlive.com")
            addProperty("TokenType", "JWT")
            add("Properties", JsonObject().apply {
                addProperty("AuthMethod", "RPS")
                addProperty("SiteName", "user.auth.xboxlive.com")
                addProperty("RpsTicket", rpsTicket)
            })
        }
        return postJson(USER_AUTH_URL, payload, contractVersion = "2")
    }

    data class BedrockAuthBundle(val xsts: XstsToken, val playfabXsts: XstsToken?)

    /**
     * 基岩版完整认证：UserToken + DeviceToken + TitleToken → 带设备签名的 XSTS。
     * 同时尝试为 PlayFab 申请 XSTS（用于换取 NetherNet 的 multiplayer token），失败不影响登录链。
     */
    fun authenticateBedrockFull(accessToken: String, deviceInfo: XboxDeviceInfo): BedrockAuthBundle {
        val key = deviceKey
        val userToken = authenticateUser(accessToken)
        val deviceToken = authenticateDevice(key, deviceInfo)
        val titleToken = if (deviceInfo.allowDirectTitleTokenFetch) {
            authenticateTitleDirect(key, accessToken, deviceToken)
        } else {
            val sisuSession = sisuAuthenticate(key, deviceInfo, deviceToken)
            sisuAuthorizeTitle(key, deviceInfo, accessToken, deviceToken, sisuSession)
        }
        val bedrock = authorizeXsts(userToken, titleToken, deviceToken, key, BEDROCK_RELYING_PARTY)
        val playfab = try {
            authorizeXsts(userToken, titleToken, deviceToken, key, PLAYFAB_RELYING_PARTY)
        } catch (t: Throwable) {
            null
        }
        return BedrockAuthBundle(bedrock, playfab)
    }

    fun authenticateBedrock(accessToken: String, deviceInfo: XboxDeviceInfo): XstsToken {
        return authenticateBedrockFull(accessToken, deviceInfo).xsts
    }

    private fun authenticateDevice(key: EcDeviceKey, deviceInfo: XboxDeviceInfo): DeviceToken {
        val payload = JsonObject().apply {
            addProperty("RelyingParty", "http://auth.xboxlive.com")
            addProperty("TokenType", "JWT")
            add("Properties", JsonObject().apply {
                addProperty("AuthMethod", "ProofOfPossession")
                addProperty("DeviceType", deviceInfo.deviceType)
                addProperty("Id", "{${key.id}}")
                add("ProofKey", key.proofKeyJson())
                addProperty("Version", "0.0.0.0")
            })
        }
        val result = postJson(DEVICE_AUTH_URL, payload, "/device/authenticate", key, "1")
        val body = parseObject(result.text)
        if (result.code != 200 || body == null) {
            throw XboxAuthException(null, "Xbox 设备认证失败 (${result.code}): ${result.text.take(400)}")
        }
        val token = body.get("Token")?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw XboxAuthException(null, "Xbox 设备认证响应缺少 Token: ${result.text.take(300)}")
        val displayClaims = body.get("DisplayClaims")?.takeIf { it.isJsonObject }?.asJsonObject
        val xdi = displayClaims?.get("xdi")
        val did = when {
            xdi == null -> ""
            xdi.isJsonArray -> xdi.asJsonArray.takeIf { it.size() > 0 }?.get(0)
                ?.takeIf { it.isJsonObject }?.asJsonObject?.get("did")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
            xdi.isJsonObject -> xdi.asJsonObject.get("did")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
            else -> ""
        }
        return DeviceToken(token, did)
    }

    private fun sisuAuthenticate(key: EcDeviceKey, deviceInfo: XboxDeviceInfo, device: DeviceToken): SisuSession {
        val verifier = base64Url(randomBytes(32))
        val challenge = base64Url(MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(StandardCharsets.UTF_8)))
        val state = base64Url(UUID.randomUUID().toString().toByteArray(StandardCharsets.UTF_8))
        val query = JsonObject().apply {
            addProperty("code_challenge", challenge)
            addProperty("code_challenge_method", "S256")
            addProperty("display", "phone")
            addProperty("state", state)
        }
        val payload = JsonObject().apply {
            addProperty("AppId", deviceInfo.appId)
            addProperty("DeviceToken", device.token)
            add("Offers", JsonArray().apply { add(MSA_SCOPE) })
            add("Query", query)
            addProperty("RedirectUri", deviceInfo.xalRedirect)
            addProperty("Sandbox", "RETAIL")
            addProperty("TokenType", "code")
        }
        val result = postJson(SISU_AUTH_URL, payload, "/authenticate", key, "1")
        if (result.code != 200) {
            throw XboxAuthException(null, "Xbox SISU 认证失败 (${result.code}): ${result.text.take(400)}")
        }
        val sessionId = result.headers["X-SessionId"]
            ?: throw XboxAuthException(null, "Xbox SISU 认证响应缺少 X-SessionId")
        return SisuSession(sessionId, state)
    }

    private fun sisuAuthorizeTitle(
        key: EcDeviceKey,
        deviceInfo: XboxDeviceInfo,
        accessToken: String,
        device: DeviceToken,
        session: SisuSession
    ): TitleToken {
        val payload = JsonObject().apply {
            addProperty("AccessToken", "t=$accessToken")
            addProperty("AppId", deviceInfo.appId)
            addProperty("DeviceToken", device.token)
            add("ProofKey", key.proofKeyJson())
            addProperty("RelyingParty", "http://xboxlive.com")
            addProperty("Sandbox", "RETAIL")
            addProperty("SessionId", session.sessionId)
            addProperty("SiteName", "user.auth.xboxlive.com")
            addProperty("UseModernGamertag", true)
        }
        val result = postJson(SISU_AUTHORIZE_URL, payload, "/authorize", key, "1")
        val body = parseObject(result.text)
        val title = body?.get("TitleToken")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("Token")?.takeIf { it.isJsonPrimitive }?.asString
        if (result.code == 200 && !title.isNullOrEmpty()) {
            return TitleToken(title)
        }

        // 账号还没有 Xbox 玩家代号时，SISU 会返回需要补填的 WebPage。
        val webPage = body?.get("WebPage")?.takeIf { it.isJsonPrimitive }?.asString
        if (!webPage.isNullOrBlank()) {
            val sign = key.sign("/proxy?sessionid=${session.sessionId}", null, "POST", null)
                .replace("+", "%2B")
                .replace("=", "%3D")
            val url = webPage.split("#")[0] +
                "&did=0x${device.did}&redirect=${deviceInfo.xalRedirect}" +
                "&sid=${session.sessionId}&sig=$sign&state=${session.state}"
            throw XboxGamerTagException(url)
        }
        throw XboxAuthException(null, "Xbox TitleToken 获取失败 (${result.code}): ${result.text.take(400)}")
    }

    private fun authenticateTitleDirect(key: EcDeviceKey, accessToken: String, device: DeviceToken): TitleToken {
        val payload = JsonObject().apply {
            addProperty("RelyingParty", "http://auth.xboxlive.com")
            addProperty("TokenType", "JWT")
            add("Properties", JsonObject().apply {
                addProperty("AuthMethod", "RPS")
                addProperty("DeviceToken", device.token)
                addProperty("RpsTicket", "t=$accessToken")
                addProperty("SiteName", "user.auth.xboxlive.com")
            })
        }
        val result = postJson(TITLE_AUTH_URL, payload, "/title/authenticate", key, "1")
        val body = parseObject(result.text)
        if (result.code != 200 || body == null) {
            throw XboxAuthException(null, "Xbox Title 认证失败 (${result.code}): ${result.text.take(400)}")
        }
        val token = body.get("Token")?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw XboxAuthException(null, "Xbox Title 认证响应缺少 Token: ${result.text.take(300)}")
        return TitleToken(token)
    }

    fun authorizeXsts(user: UserToken, relyingParty: String = BEDROCK_RELYING_PARTY): XstsToken {
        return authorizeXsts(user, null, null, null, relyingParty)
    }

    private fun authorizeXsts(
        user: UserToken,
        titleToken: TitleToken?,
        device: DeviceToken?,
        key: EcDeviceKey?,
        relyingParty: String
    ): XstsToken {
        val payload = JsonObject().apply {
            addProperty("RelyingParty", relyingParty)
            addProperty("TokenType", "JWT")
            add("Properties", JsonObject().apply {
                add("UserTokens", JsonArray().apply { add(user.token) })
                addProperty("SandboxId", "RETAIL")
                if (!titleToken?.token.isNullOrEmpty()) addProperty("TitleToken", titleToken!!.token)
                if (!device?.token.isNullOrEmpty()) addProperty("DeviceToken", device!!.token)
            })
        }
        val result = postJson(
            XSTS_URL,
            payload,
            signPath = if (key != null) "/xsts/authorize" else null,
            key = key,
            contractVersion = "1"
        )
        val body = parseObject(result.text)
        if (result.code != 200 || body == null) {
            val xerr = readXErr(body)
            throw XboxAuthException(
                xerr,
                describeXerr(xerr) ?: "XSTS 认证失败 (${result.code}): ${result.text.take(400)}"
            )
        }
        val claims = body.get("DisplayClaims")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("xui")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.takeIf { it.size() > 0 }?.get(0)?.takeIf { it.isJsonObject }?.asJsonObject
        val token = body.get("Token")?.takeIf { it.isJsonPrimitive }?.asString
        val uhs = claims?.get("uhs")?.takeIf { it.isJsonPrimitive }?.asString
        if (token.isNullOrEmpty() || uhs.isNullOrEmpty()) {
            throw XboxAuthException(null, "XSTS 响应缺少 Token/uhs: ${result.text.take(300)}")
        }
        return XstsToken(
            token = token,
            userHash = uhs,
            xuid = claims.get("xid")?.takeIf { it.isJsonPrimitive }?.asString ?: "",
            notAfter = body.get("NotAfter")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        )
    }

    /**
     * 获取 Minecraft Bedrock 服务 token 并兑换 NetherNet 客户端身份断言用的 multiplayer token。
     * 流程与 prismarine-auth 一致：PlayFab LoginWithXbox → session/start → multiplayer/session/start。
     */
    fun fetchMultiplayerToken(playfab: XstsToken?, publicKeyBase64: String, gameVersion: String = "1.26.70"): String {
        if (playfab == null) throw XboxAuthException(null, "PlayFab XSTS 不可用，无法获取 NetherNet multiplayer token")
        val loginBody = JsonObject().apply {
            addProperty("CreateAccount", true)
            add("EncryptedRequest", null)
            add("InfoRequestParameters", JsonObject().apply {
                addProperty("GetCharacterInventories", false)
                addProperty("GetCharacterList", false)
                addProperty("GetPlayerProfile", true)
                addProperty("GetPlayerStatistics", false)
                addProperty("GetTitleData", false)
                addProperty("GetUserAccountInfo", true)
                addProperty("GetUserData", false)
                addProperty("GetUserInventory", false)
                addProperty("GetUserReadOnlyData", false)
                addProperty("GetUserVirtualCurrency", false)
            })
            add("PlayerSecret", null)
            addProperty("TitleId", "20CA2")
            addProperty("XboxToken", "XBL3.0 x=${playfab.userHash};${playfab.token}")
        }
        val playfabResponse = postJsonRaw(PLAYFAB_LOGIN_URL, loginBody.toString().toByteArray(StandardCharsets.UTF_8), null)
        val playfabObj = runCatching { JsonParser.parseString(playfabResponse.text).asJsonObject }.getOrNull()
        val sessionTicket = playfabObj?.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("SessionTicket")?.takeIf { it.isJsonPrimitive }?.asString
        if (playfabResponse.code != 200 || sessionTicket.isNullOrEmpty()) {
            throw XboxAuthException(null, "PlayFab LoginWithXbox 失败 (${playfabResponse.code}): ${playfabResponse.text.take(300)}")
        }

        // Minecraft Services Authorization v1.0 的 StorePlatform 枚举值：
        // Android Google Play 必须是 "android.googleplay"（不是 "googleplay"）。
        // 若微软后续调整枚举，再对 storePlatform 校验错误回退到已知有效的 "uwp.store"。
        val storePlatforms = listOf("android.googleplay", "uwp.store")
        var sessionResponse: HttpResult? = null
        var mcToken: String? = null
        for ((idx, storePlatform) in storePlatforms.withIndex()) {
            val sessionBody = JsonObject().apply {
                add("device", JsonObject().apply {
                    addProperty("applicationType", "MinecraftPE")
                    addProperty("gameVersion", gameVersion)
                    addProperty("id", "c1681ad3-415e-30cd-abd3-3b8f51e771d1")
                    addProperty("memory", (8L * 1024 * 1024 * 1024).toString())
                    addProperty("platform", "Android")
                    addProperty("playFabTitleId", "20CA2")
                    addProperty("storePlatform", storePlatform)
                    addProperty("type", "Android")
                })
                add("user", JsonObject().apply {
                    addProperty("token", sessionTicket)
                    addProperty("tokenType", "PlayFab")
                })
            }
            val response = postJsonRaw(BEDROCK_SESSION_START_URL, sessionBody.toString().toByteArray(StandardCharsets.UTF_8), null)
            sessionResponse = response
            val sessionObj = runCatching { JsonParser.parseString(response.text).asJsonObject }.getOrNull()
            mcToken = sessionObj?.get("result")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("authorizationHeader")?.takeIf { it.isJsonPrimitive }?.asString
            if (response.code == 200 && !mcToken.isNullOrEmpty()) {
                if (idx > 0) logInfo("[XboxLiveAuth] session/start storePlatform fallback succeeded: $storePlatform")
                break
            }
            val retryableStorePlatformError = response.code == 400 &&
                (response.text.contains("device.storePlatform", ignoreCase = true) ||
                    response.text.contains("StorePlatform", ignoreCase = true))
            if (!retryableStorePlatformError || idx == storePlatforms.lastIndex) {
                throw XboxAuthException(
                    null,
                    "Minecraft services session/start 失败 (${response.code}, storePlatform=$storePlatform): ${response.text.take(300)}"
                )
            }
            logInfo("[XboxLiveAuth] session/start storePlatform=$storePlatform rejected, retrying with ${storePlatforms[idx + 1]}")
        }
        if (sessionResponse == null || sessionResponse.code != 200 || mcToken.isNullOrEmpty()) {
            throw XboxAuthException(
                null,
                "Minecraft services session/start 失败 (${sessionResponse?.code}): ${sessionResponse?.text?.take(300).orEmpty()}"
            )
        }

        val mpBody = JsonObject().apply { addProperty("publicKey", publicKeyBase64) }
        val mpResponse = postJsonRaw(MULTIPLAYER_SESSION_START_URL, mpBody.toString().toByteArray(StandardCharsets.UTF_8), mcToken)
        val mpObj = runCatching { JsonParser.parseString(mpResponse.text).asJsonObject }.getOrNull()
        val signedToken = mpObj?.get("result")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("signedToken")?.takeIf { it.isJsonPrimitive }?.asString
            ?: mpObj?.get("signedToken")?.takeIf { it.isJsonPrimitive }?.asString
        if (mpResponse.code != 200 || signedToken.isNullOrEmpty()) {
            throw XboxAuthException(null, "multiplayer/session/start 失败 (${mpResponse.code}): ${mpResponse.text.take(300)}")
        }
        return signedToken
    }

    private fun postJsonRaw(url: String, body: ByteArray, bearer: String?): HttpResult {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("User-Agent", "libhttpclient/1.0.0.0")
            .post(body.toRequestBody(JSON))
        if (bearer != null) builder.header("Authorization", bearer)
        client.newCall(builder.build()).execute().use { response ->
            return HttpResult(response.code, response.body?.string().orEmpty(), response.headers)
        }
    }

    private fun postJson(
        url: String,
        payload: JsonObject,
        signPath: String? = null,
        key: EcDeviceKey? = null,
        contractVersion: String? = null
    ): HttpResult {
        val bytes = payload.toString().toByteArray(StandardCharsets.UTF_8)
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store, must-revalidate, no-cache")
        if (contractVersion != null) {
            builder.header("x-xbl-contract-version", contractVersion)
        }
        if (key != null && signPath != null) {
            builder.header("Signature", key.sign(signPath, null, "POST", bytes))
        }
        val request = builder.post(bytes.toRequestBody(JSON)).build()
        client.newCall(request).execute().use { response ->
            return HttpResult(response.code, response.body?.string().orEmpty(), response.headers)
        }
    }

    private fun parseObject(text: String): JsonObject? {
        return runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
    }

    private fun readXErr(body: JsonObject?): Long? {
        return runCatching {
            body?.get("XErr")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong
        }.getOrNull()
    }

    private fun randomBytes(size: Int): ByteArray {
        return ByteArray(size).also { SecureRandom().nextBytes(it) }
    }

    private fun base64Url(bytes: ByteArray): String {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun fixed32(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        var start = 0
        while (start < raw.size - 1 && raw[start] == 0.toByte()) start++
        val length = raw.size - start
        val result = ByteArray(32)
        if (length >= 32) {
            System.arraycopy(raw, raw.size - 32, result, 0, 32)
        } else {
            System.arraycopy(raw, start, result, 32 - length, length)
        }
        return result
    }

    private fun describeXerr(xerr: Long?): String? = when (xerr) {
        2148916227L -> "账号因违反 Xbox 社区规范被封禁"
        2148916229L -> "账号受限，未成年账号需家长在 account.microsoft.com/family 授权"
        2148916233L -> "该账号还没有 Xbox 档案，请先在 xbox.com 创建角色名"
        2148916234L -> "该账号未同意 Xbox 服务条款"
        2148916235L -> "账号所在地区被 Xbox 限制登录"
        2148916236L -> "需要完成年龄验证"
        2148916237L -> "账号游玩时长已达上限"
        2148916238L -> "未成年账号需由成年人加入家庭组后才能登录"
        else -> null
    }
}