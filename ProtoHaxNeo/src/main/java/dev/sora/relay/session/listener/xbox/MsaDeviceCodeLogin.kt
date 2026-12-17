package dev.sora.relay.session.listener.xbox

import com.google.gson.JsonParser
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 微软账号登录：OAuth 2.0 设备码流程（跳浏览器输入校验码）。
 *
 * 取代原来"App 内嵌 WebView 打开 login.live.com/oauth20_authorize.srf"的老做法：
 * 微软现在不允许在 WebView 里完成 MSA 登录，老链路在真机上会白屏或随机失败。
 * 新流程里 App 完全不接触密码，只拿到一个 8 位校验码，用户在系统浏览器登录完，App 后台轮询取 token。
 *
 * 端点实测（2026-12）：
 *  - POST login.live.com/oauth20_connect.srf → user_code / device_code / interval=5 / expires_in=900
 *  - POST login.live.com/oauth20_token.srf   → 未完成时 {"error":"authorization_pending"}
 */
object MsaDeviceCodeLogin {

    const val SCOPE = "service::user.auth.xboxlive.com::MBI_SSL"
    private const val DEVICE_CODE_URL = "https://login.live.com/oauth20_connect.srf"
    private const val TOKEN_URL = "https://login.live.com/oauth20_token.srf"

    /**
     * 认证必须用干净的 client：HttpUtils.client 会把 User-Agent 全局改成浏览器 UA，
     * 而 multiplayer.minecraft.net 只认 MCPE/UWP，混用会 401。
     */
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    data class DeviceCode(
        val userCode: String,
        val deviceCode: String,
        val verificationUri: String,
        val intervalSeconds: Int,
        val expiresInSeconds: Int
    ) {
        /** 直接丢给系统浏览器，省得用户自己敲 */
        val browserUrl: String get() = "$verificationUri?otc=$userCode"
    }

    data class Token(val accessToken: String, val refreshToken: String, val expiresInSeconds: Int)

    class MsaException(val error: String, description: String?) :
        IllegalStateException("$error${description?.let { ": $it" } ?: ""}")

    /** 第 1 步：申请校验码 */
    fun requestDeviceCode(deviceInfo: XboxDeviceInfo): DeviceCode {
        val form = FormBody.Builder()
            .add("client_id", deviceInfo.appId)
            .add("scope", SCOPE)
            .add("response_type", "device_code")
            .build()
        client.newCall(Request.Builder().url(DEVICE_CODE_URL).post(form).build()).execute().use { response ->
            val body = JsonParser.parseString(response.body!!.string()).asJsonObject
            if (response.code != 200 || body.has("error")) {
                throw MsaException(
                    body.get("error")?.asString ?: "http_${response.code}",
                    body.get("error_description")?.asString
                )
            }
            return DeviceCode(
                userCode = body.get("user_code").asString,
                deviceCode = body.get("device_code").asString,
                verificationUri = body.get("verification_uri")?.asString ?: "https://www.microsoft.com/link",
                intervalSeconds = body.get("interval")?.asInt ?: 5,
                expiresInSeconds = body.get("expires_in")?.asInt ?: 900
            )
        }
    }

    /** 第 2 步：阻塞轮询（放后台线程），直到用户在浏览器完成登录 */
    fun awaitToken(
        deviceInfo: XboxDeviceInfo,
        code: DeviceCode,
        onPending: (elapsed: Int, remaining: Int) -> Unit = { _, _ -> }
    ): Token {
        val deadline = System.currentTimeMillis() + code.expiresInSeconds * 1000L
        var interval = code.intervalSeconds.coerceAtLeast(1)
        var elapsed = 0

        // 重要：login.live.com 的旧版 Live Connect 设备码端点要求短写法 grant_type=device_code；
        // 如果按 OAuth2 标准发 urn:ietf:params:oauth:grant-type:device_code，浏览器端会先提示授权成功，
        // 随后轮询却返回 invalid_grant（AADSTS70000: user could not be authenticated...）。
        // 这里默认使用 v1 短写法，并保留一次兼容回退，避免微软端点后续变更导致失败。
        var grantType = "device_code"
        var fallbackTried = false

        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(interval * 1000L)
            elapsed += interval

            var result = pollToken(deviceInfo, code.deviceCode, grantType)
            tokenFromBody(result.second)?.let { return it }
            var error = result.second.get("error")?.takeIf { it.isJsonPrimitive }?.asString

            if ((error == "invalid_grant" || error == "unsupported_grant_type") && !fallbackTried) {
                fallbackTried = true
                grantType = "urn:ietf:params:oauth:grant-type:device_code"
                result = pollToken(deviceInfo, code.deviceCode, grantType)
                tokenFromBody(result.second)?.let { return it }
                error = result.second.get("error")?.takeIf { it.isJsonPrimitive }?.asString
            }

            when (error) {
                "authorization_pending" -> onPending(elapsed, ((deadline - System.currentTimeMillis()) / 1000).toInt())
                "slow_down" -> interval += 5
                "expired_token", "code_expired" -> throw MsaException(error, "校验码已过期，请重新获取")
                "authorization_declined", "access_denied" -> throw MsaException(error, "用户拒绝了授权")
                else -> throw MsaException(
                    error ?: "http_${result.first}",
                    result.second.get("error_description")?.takeIf { it.isJsonPrimitive }?.asString
                )
            }
        }
        throw MsaException("expired_token", "校验码已过期，请重新获取")
    }

    private fun pollToken(deviceInfo: XboxDeviceInfo, deviceCode: String, grantType: String): Pair<Int, com.google.gson.JsonObject> {
        val form = FormBody.Builder()
            .add("client_id", deviceInfo.appId)
            .add("grant_type", grantType)
            .add("device_code", deviceCode)
            .build()
        client.newCall(Request.Builder().url(TOKEN_URL).post(form).build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val body = runCatching { JsonParser.parseString(text).asJsonObject }
                .getOrElse { com.google.gson.JsonObject() }
            return response.code to body
        }
    }

    private fun tokenFromBody(body: com.google.gson.JsonObject): Token? {
        val access = body.get("access_token")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
        val refresh = body.get("refresh_token")?.takeIf { it.isJsonPrimitive }?.asString
        if (refresh.isNullOrBlank()) {
            throw MsaException("invalid_response", "微软登录响应缺少 refresh_token，请重试")
        }
        return Token(
            accessToken = access,
            refreshToken = refresh,
            expiresInSeconds = body.get("expires_in")?.takeIf { it.isJsonPrimitive }?.asInt ?: 3600
        )
    }

    /** 已保存账号的续期：设备码流程发出的 refresh_token 与老流程通用 */
    fun refresh(deviceInfo: XboxDeviceInfo, refreshToken: String): Token {
        val form = FormBody.Builder()
            .add("client_id", deviceInfo.appId)
            .add("scope", SCOPE)
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .build()
        client.newCall(Request.Builder().url(TOKEN_URL).post(form).build()).execute().use { response ->
            val body = JsonParser.parseString(response.body!!.string()).asJsonObject
            val access = body.get("access_token")?.asString
                ?: throw MsaException(body.get("error")?.asString ?: "http_${response.code}", body.get("error_description")?.asString)
            return Token(access, body.get("refresh_token")?.asString ?: refreshToken, body.get("expires_in")?.asInt ?: 3600)
        }
    }
}