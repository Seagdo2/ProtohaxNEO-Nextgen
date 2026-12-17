package dev.sora.protohax.nethernet

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * NetherNet 身份与 SDP `a=identity` 断言的全部密码学细节。
 *
 * 格式对照 go-nethernet / nethernet npm：
 *  - `a=identity:<base64(JSON{"assertion":"<json string>","idp":{"domain":"...","protocol":"default"}})>`
 *  - assertion 内 `fingerprints` 是对 offer/answer 的 DTLS fingerprint 规范化 JSON
 *    做 ES384 分离式 JWS（`header..signature`；签名是 r||s 96 字节，不是 DER）
 *  - 服务端身份 JWT 用同一 EC P-384 密钥自签；`cpk` 为 JWK（P-384 x/y）
 *  - 客户端身份 JWT 使用微软签发的 multiplayer token（离线模式用 keyPair 自签）
 */
object NetherNetCrypto {
    private val urlEncoder = Base64.getUrlEncoder().withoutPadding()
    private val urlDecoder = Base64.getUrlDecoder()
    private val stdEncoder = Base64.getEncoder()

    fun b64Url(bytes: ByteArray): String = urlEncoder.encodeToString(bytes)
    fun b64Std(bytes: ByteArray): String = stdEncoder.encodeToString(bytes)

    fun generateP384KeyPair(): KeyPair {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp384r1"))
        return generator.generateKeyPair()
    }

    data class Fingerprint(val algorithm: String, val digest: String)

    fun extractFingerprints(sdp: String): List<Fingerprint> {
        val result = ArrayList<Fingerprint>()
        val regex = Regex("^a=fingerprint:(\\S+)\\s+(\\S+)\\s*$")
        for (raw in sdp.split(Regex("\\r?\\n"))) {
            val m = regex.find(raw) ?: continue
            result.add(Fingerprint(m.groupValues[1], m.groupValues[2]))
        }
        return result
    }

    /** 与 go-nethernet generateFingerprints 字节一致的规范化 JSON（无空格） */
    fun canonicalFingerprints(fps: List<Fingerprint>): String {
        val array = JsonArray()
        for (fp in fps) {
            array.add(JsonObject().apply {
                addProperty("algorithm", fp.algorithm)
                addProperty("digest", fp.digest)
            })
        }
        return JsonObject().apply { add("fingerprint", array) }.toString()
    }

    fun detachEs384(payload: ByteArray, privateKey: PrivateKey): String {
        val header = b64Url("{\"alg\":\"ES384\"}".toByteArray(Charsets.UTF_8))
        val encodedPayload = b64Url(payload)
        val signature = Signature.getInstance("SHA384withECDSA")
        signature.initSign(privateKey)
        signature.update("$header.$encodedPayload".toByteArray(Charsets.UTF_8))
        val raw = derToConcat(signature.sign(), 48)
        return "$header..${b64Url(raw)}"
    }

    fun signJwt(claims: JsonObject, keyPair: KeyPair): String {
        val headerJson = JsonObject().apply {
            addProperty("alg", "ES384")
            // Bedrock / NetherNet 使用标准 Base64（非 URL-safe）的 SPKI 公钥
            addProperty("x5u", b64Std(keyPair.public.encoded))
        }
        val header = b64Url(headerJson.toString().toByteArray(Charsets.UTF_8))
        val payload = b64Url(claims.toString().toByteArray(Charsets.UTF_8))
        val signature = Signature.getInstance("SHA384withECDSA")
        signature.initSign(keyPair.private)
        signature.update("$header.$payload".toByteArray(Charsets.UTF_8))
        val raw = derToConcat(signature.sign(), 48)
        return "$header.$payload.${b64Url(raw)}"
    }

    private fun fixedBytes(value: BigInteger, size: Int): ByteArray {
        val raw = value.toByteArray()
        var start = 0
        while (start < raw.size - 1 && raw[start] == 0.toByte()) start++
        val length = raw.size - start
        val out = ByteArray(size)
        if (length >= size) {
            System.arraycopy(raw, raw.size - size, out, 0, size)
        } else {
            System.arraycopy(raw, start, out, size - length, length)
        }
        return out
    }

    fun ecJwk(publicKey: PublicKey): JsonObject {
        val ec = publicKey as ECPublicKey
        return JsonObject().apply {
            addProperty("kty", "EC")
            addProperty("crv", "P-384")
            addProperty("x", b64Url(fixedBytes(ec.w.affineX, 48)))
            addProperty("y", b64Url(fixedBytes(ec.w.affineY, 48)))
        }
    }

    /** 解析 Java ECDSA DER 签名并转为 JOSE 要求的固定长度 r||s */
    private fun derToConcat(der: ByteArray, size: Int): ByteArray {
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
            var len = der[index++].toInt() and 0xff
            if ((len and 0x80) != 0) {
                val count = len and 0x7f
                len = 0
                repeat(count) { len = (len shl 8) or (der[index++].toInt() and 0xff) }
            }
            val value = BigInteger(1, der.copyOfRange(index, index + len))
            index += len
            return value
        }
        val r = readInteger()
        val s = readInteger()
        val out = ByteArrayOutputStream(size * 2)
        out.write(fixedBytes(r, size))
        out.write(fixedBytes(s, size))
        return out.toByteArray()
    }

    fun buildIdentityAttribute(
        sdp: String,
        privateKey: PrivateKey,
        token: String,
        domain: String
    ): String {
        val fps = extractFingerprints(sdp)
        require(fps.isNotEmpty()) { "SDP 中没有 DTLS fingerprint，无法生成 identity" }
        val fingerprints = detachEs384(canonicalFingerprints(fps).toByteArray(Charsets.UTF_8), privateKey)
        val assertion = JsonObject().apply {
            addProperty("fingerprints", fingerprints)
            addProperty("token", token)
        }.toString()
        val identityData = JsonObject().apply {
            addProperty("assertion", assertion)
            add("idp", JsonObject().apply {
                addProperty("domain", domain)
                addProperty("protocol", "default")
            })
        }
        return Base64.getEncoder().encodeToString(identityData.toString().toByteArray(Charsets.UTF_8))
    }

    fun attachIdentity(sdp: String, identityValue: String): String {
        val eol = if (sdp.contains("\r\n")) "\r\n" else "\n"
        val lines = sdp.split(Regex("\\r?\\n"))
            .filter { !it.startsWith("a=identity:") }
            .toMutableList()
        val mediaIndex = lines.indexOfFirst { it.startsWith("m=") }
        val identityLine = "a=identity:$identityValue"
        if (mediaIndex == -1) lines.add(identityLine) else lines.add(mediaIndex, identityLine)
        return lines.joinToString(eol)
    }
}

/**
 * 本地服务端（NetherNet Frontend）自签身份；供 MC 客户端校验 answer 的 a=identity。
 *
 * 重要：Minecraft 客户端首次收到明文 HTTP 的 answer 后会 TOFU 记住服务端 cpk 公钥；
 * 若下次运行换了 key，客户端不会重新弹窗，而是静默卡在“正在定位服务器”。
 * 因此内置一份稳定的 P-384 身份 key（全新安装/清除数据后也保持同一 cpk），
 * 同时仍可保存到应用私有文件；这个 key 只用于回答本机 127.0.0.1 的 MC 客户端，不用于上游认证。
 */
class NetherNetServerIdentity(private val storeFile: File? = null) {
    val keyPair: KeyPair = loadOrCreateKeyPair()

    private fun loadOrCreateKeyPair(): KeyPair {
        val file = storeFile
        if (file != null && file.exists()) {
            try {
                val lines = file.readLines(Charsets.UTF_8)
                val privateB64 = lines.firstOrNull { it.startsWith("private=") }?.substringAfter("private=")
                val publicB64 = lines.firstOrNull { it.startsWith("public=") }?.substringAfter("public=")
                if (!privateB64.isNullOrBlank() && !publicB64.isNullOrBlank()) {
                    return decodeKeyPair(privateB64, publicB64)
                }
            } catch (_: Throwable) {
                // 文件损坏则回退内置 key
            }
        }
        val fixed = decodeKeyPair(DEFAULT_PRIVATE_B64, DEFAULT_PUBLIC_B64)
        if (file != null) {
            try {
                file.parentFile?.mkdirs()
                file.writeText(
                    "private=$DEFAULT_PRIVATE_B64\npublic=$DEFAULT_PUBLIC_B64\n",
                    Charsets.UTF_8
                )
            } catch (_: Throwable) {
            }
        }
        return fixed
    }

    private fun decodeKeyPair(privateB64: String, publicB64: String): KeyPair {
        val factory = KeyFactory.getInstance("EC")
        val privateKey = factory.generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateB64)))
        val publicKey = factory.generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicB64)))
        return KeyPair(publicKey, privateKey)
    }

    companion object {
        private const val DEFAULT_PRIVATE_B64 =
            "MIG2AgEAMBAGByqGSM49AgEGBSuBBAAiBIGeMIGbAgEBBDDpGvxTEEOTAPOXKSiiGCFUFSJ8Z6grK9upo8fcwsyg+BwGMnIJGNHeoBotA7pR7cahZANiAAR2z0sx8qlOY49P/1Wu9/vm8vlnBaKKhKfMYczXKc2puEtOOK1bOFjEHsVGZ0mJisQlaXeRbFGdDbitk9xtdhSI/7X1kvMcCw1qS3Wm4CcLvM5H4VmuWSywiJnRdN6XMTk="
        private const val DEFAULT_PUBLIC_B64 =
            "MHYwEAYHKoZIzj0CAQYFK4EEACIDYgAEds9LMfKpTmOPT/9Vrvf75vL5ZwWiioSnzGHM1ynNqbhLTjitWzhYxB7FRmdJiYrEJWl3kWxRnQ24rZPcbXYUiP+19ZLzHAsNakt1puAnC7zOR+FZrlkssIiZ0XTelzE5"
    }

    fun freshToken(): String {
        val now = System.currentTimeMillis() / 1000
        val claims = JsonObject().apply {
            addProperty("exp", now + 600)
            addProperty("iat", now)
            add("cpk", NetherNetCrypto.ecJwk(keyPair.public))
        }
        return NetherNetCrypto.signJwt(claims, keyPair)
    }

    fun attachToSdp(sdp: String): String {
        val value = NetherNetCrypto.buildIdentityAttribute(sdp, keyPair.private, freshToken(), "self")
        return NetherNetCrypto.attachIdentity(sdp, value)
    }
}