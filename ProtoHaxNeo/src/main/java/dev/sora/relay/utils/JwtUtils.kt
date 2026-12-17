package dev.sora.relay.utils

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.jose4j.jws.EcdsaUsingShaAlgorithm
import java.security.KeyPair
import java.security.Signature
import java.util.Base64

/**
 * 基岩版登录链/皮肤 JWT 的最小工具集。
 *
 * Cloudburst Protocol 3.0 删掉了 EncryptionUtils.signJwt，这里按 ES384 自己签：
 * 头部固定 {"alg":"ES384","x5u":<公钥>}，签名是 R||S 各 48 字节的拼接（JWS 规范要求，不是 DER）。
 */
fun jwtPayloadString(jwt: String): String? {
    val parts = jwt.split('.')
    if (parts.size != 3) return null
    return runCatching { base64Decode(parts[1]).toString(Charsets.UTF_8) }.getOrNull()
}

fun jwtPayload(jwt: String): JsonObject? {
    val text = jwtPayloadString(jwt) ?: return null
    return runCatching {
        val node = JsonParser.parseString(text)
        if (node.isJsonObject) node.asJsonObject else null
    }.getOrNull()
}

fun signJWT(payload: String, keyPair: KeyPair): String {
    val headerJson = JsonObject().apply {
        addProperty("alg", "ES384")
        addProperty("x5u", Base64.getEncoder().encodeToString(keyPair.public.encoded))
    }
    val header = Base64.getUrlEncoder().withoutPadding().encodeToString(headerJson.toString().toByteArray(Charsets.UTF_8))
    val encodedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray(Charsets.UTF_8))

    val signature = Signature.getInstance("SHA384withECDSA")
    signature.initSign(keyPair.private)
    signature.update("$header.$encodedPayload".toByteArray(Charsets.UTF_8))
    val signatureBytes = EcdsaUsingShaAlgorithm.convertDerToConcatenated(signature.sign(), 48)

    return "$header.$encodedPayload." + Base64.getUrlEncoder().withoutPadding().encodeToString(signatureBytes)
}