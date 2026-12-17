package dev.sora.protohax.nethernet

import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 本机 NetherNet HTTP 信令服务端（TCP 19132）：
 *  - GET  /v1/join               → 服务器状态 JSON（让 MC 26.60+ 识别为 NetherNet 服务器）
 *  - POST /v1/join/{networkId}   → SDP offer → 生成 WebRTC answer 并返回 SDP
 *
 * Android 版 Minecraft 对没有有效证书的 HTTPS 会退回 HTTP，所以这里像 BDS 一样直接拒绝 TLS
 * ClientHello（首字节 0x16）并关闭连接，等待客户端自动改用 HTTP。
 */
class NetherNetHttpServer(
    private val port: Int,
    private val onOffer: (networkId: String, offerSdp: String) -> String
) {
    companion object {
        private const val MAX_BODY_SIZE = 1 shl 20
    }

    @Volatile
    private var running = false
    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    val isRunning: Boolean
        get() = running && serverSocket?.isClosed == false
    private val workers = Executors.newCachedThreadPool { r ->
        Thread(r, "NetherNetHttp").apply { isDaemon = true }
    }

    private val statusJson = "{\"name\":\"ProtoHax\",\"protocol\":2259,\"version\":\"1.26.70\"," +
        "\"level\":\"ProtoHax\",\"players\":0,\"maxPlayers\":20,\"gameType\":0}"

    fun start() {
        synchronized(this) {
            if (running) return
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("0.0.0.0", port))
            serverSocket = socket
            running = true
            acceptThread = Thread({
                logInfo("[NetherNet] HTTP signaling listening on TCP $port")
                while (running) {
                    try {
                        val client = socket.accept()
                        workers.execute { handleClient(client) }
                    } catch (t: Throwable) {
                        if (!running || socket.isClosed) {
                            if (running) logError("NetherNet HTTP accept socket closed unexpectedly, watchdog will rebind", t)
                            break
                        }
                        logError("NetherNet HTTP accept", t)
                        try { Thread.sleep(250) } catch (_: InterruptedException) { break }
                    }
                }
            }, "NetherNetAccept").apply { isDaemon = true; start() }
        }
    }

    fun stop() {
        val socket = serverSocket
        serverSocket = null
        running = false
        runCatching { socket?.close() }
        runCatching { acceptThread?.interrupt() }
        runCatching { workers.shutdownNow() }
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 8_000
            val rawIn = PushbackInputStream(BufferedInputStream(socket.getInputStream()), 8)
            val first = rawIn.read()
            if (first < 0) return
            rawIn.unread(first)
            // TLS ClientHello：按 BDS 无证书时的行为回 handshake_failure alert 并优雅关闭，Android MC 才会稳定回退 http://
            if (first == 0x16) {
                logInfo("[NetherNet] TLS probe from ${socket.inetAddress?.hostAddress}, replying handshake_failure alert (expect HTTP fallback)")
                rejectTlsLikeBds(socket, rawIn)
                return
            }
            val input = rawIn
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase(Locale.ROOT)
            val path = parts[1].substringBefore('?')
            logInfo("[NetherNet] HTTP $method $path from ${socket.inetAddress?.hostAddress}")
            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase(Locale.ROOT)] = line.substring(idx + 1).trim()
            }
            var bodyBytes = ByteArray(0)
            if (method == "POST") {
                if (headers["expect"]?.lowercase(Locale.ROOT)?.contains("100-continue") == true) {
                    val out = socket.getOutputStream()
                    out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.UTF_8))
                    out.flush()
                }
                val te = headers["transfer-encoding"]?.lowercase(Locale.ROOT).orEmpty()
                if (te.contains("chunked")) {
                    bodyBytes = readChunkedBody(socket, input) ?: return
                } else {
                    val length = headers["content-length"]?.toIntOrNull() ?: 0
                    if (length < 0 || length > MAX_BODY_SIZE) {
                        writeResponse(socket, 413, "text/plain", "SDP too large".toByteArray())
                        return
                    }
                    if (length > 0) bodyBytes = readFully(input, length)
                }
            }
            when {
                method == "GET" && path == "/v1/join" -> {
                    writeResponse(socket, 200, "application/json", statusJson.toByteArray(Charsets.UTF_8))
                }
                method == "OPTIONS" -> {
                    writeResponse(socket, 204, "text/plain", ByteArray(0))
                }
                method == "POST" && path.startsWith("/v1/join/") -> {
                    val networkId = path.removePrefix("/v1/join/").trim('/')
                    if (networkId.isEmpty() || networkId.any { !it.isDigit() }) {
                        writeResponse(socket, 400, "text/plain", "Network ID must be uint64".toByteArray())
                        return
                    }
                    val offer = bodyBytes.toString(Charsets.UTF_8)
                    if (offer.isBlank()) {
                        writeResponse(socket, 400, "text/plain", "Missing SDP offer".toByteArray())
                        return
                    }
                    try {
                        val answer = onOffer(networkId, offer)
                        writeResponse(socket, 200, "application/sdp", answer.toByteArray(Charsets.UTF_8))
                    } catch (t: Throwable) {
                        logError("[NetherNet] negotiate offer failed", t)
                        writeResponse(socket, 500, "text/plain", "NetherNet answer failed: ${t.message ?: t}".toByteArray())
                    }
                }
                else -> writeResponse(socket, 404, "text/plain", "Not Found".toByteArray())
            }
        } catch (t: Throwable) {
            if (t !is SocketTimeoutException && t !is IOException) {
                logError("[NetherNet] HTTP client handler", t)
            }
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun readLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toString(Charsets.UTF_8.name())
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val len = if (bytes.isNotEmpty() && bytes[bytes.size - 1] == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            out.write(b)
            if (out.size() > 16_384) throw IOException("HTTP line too long")
        }
    }

    private fun readFully(input: InputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(out, offset, length - offset)
            if (read < 0) throw IOException("Unexpected EOF reading body")
            offset += read
        }
        return out
    }

    private fun readChunkedBody(socket: Socket, input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(input) ?: throw IOException("Unexpected EOF reading chunk size")
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16)
                ?: throw IOException("Invalid chunk size: $sizeLine")
            if (size == 0) {
                // 消费 trailer 直到空行
                while (true) {
                    val trailer = readLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                return out.toByteArray()
            }
            if (size < 0 || out.size() + size > MAX_BODY_SIZE) {
                writeResponse(socket, 413, "text/plain", "SDP too large".toByteArray())
                return null
            }
            out.write(readFully(input, size))
            // chunk 数据后的 CRLF（readLine 会吃掉）
            readLine(input)
        }
    }

    /**
     * 无证书时完全复刻 BDS 的 TLS 拒绝行为：
     * 先读完整的 ClientHello 记录，再回 handshake_failure (40) alert，半关闭并等待客户端收尾。
     * 直接 close 会因未读完 1.5KB 的 ClientHello 触发 TCP RST，Android 客户端不会可靠回退到 HTTP。
     */
    private fun rejectTlsLikeBds(socket: Socket, input: InputStream) {
        try {
            socket.soTimeout = 3_000
            val header = readFully(input, 5)
            val recordLength = ((header[3].toInt() and 0xff) shl 8) or (header[4].toInt() and 0xff)
            if (recordLength > 0 && recordLength <= 65_536) {
                readFully(input, recordLength)
            }
            val alert = byteArrayOf(0x15, 0x03, 0x03, 0x00, 0x02, 0x02, 0x28)
            val out = socket.getOutputStream()
            out.write(alert)
            out.flush()
            runCatching { socket.shutdownOutput() }
            socket.soTimeout = 2_000
            val buffer = ByteArray(4096)
            var drained = 0
            while (drained < 65_536) {
                val read = input.read(buffer)
                if (read < 0) break
                drained += read
            }
        } catch (_: Throwable) {
            // 超时/客户端提前关闭都正常
        }
    }

    private fun writeResponse(socket: Socket, code: Int, contentType: String, body: ByteArray) {
        val reason = when (code) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            else -> "Internal Server Error"
        }
        val head = ("HTTP/1.1 $code $reason\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n" +
            "Cache-Control: no-store\r\n\r\n").toByteArray(Charsets.UTF_8)
        val out = socket.getOutputStream()
        out.write(head)
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }
}

/** 上游 NetherNet HTTP 信令客户端（带自签证书兼容，供自建 BDS / 局域网服务器使用）。 */
object NetherNetHttpClient {
    private val trustAllManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val baseClient: OkHttpClient by lazy {
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustAllManager)
            .hostnameVerifier { _, _ -> true }
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(10_000, TimeUnit.MILLISECONDS)
            .readTimeout(10_000, TimeUnit.MILLISECONDS)
            .writeTimeout(10_000, TimeUnit.MILLISECONDS)
            .callTimeout(15_000, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val longClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(15_000, TimeUnit.MILLISECONDS)
            .readTimeout(60_000, TimeUnit.MILLISECONDS)
            .writeTimeout(15_000, TimeUnit.MILLISECONDS)
            .callTimeout(90_000, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun hostForUrl(host: String): String {
        val trimmed = host.trim()
        return if (trimmed.contains(':') && !trimmed.startsWith("[")) "[$trimmed]" else trimmed
    }

    data class SignalingEndpoint(val baseUrl: String, val usedHttps: Boolean)

    /**
     * 与官方客户端一致：按顺序探测 https://host:port、http://host:port，
     * 第一个对 GET /v1/join 返回 2xx 的地址即该服务器的 NetherNet 信令入口。
     */
    fun discover(host: String, port: Int): SignalingEndpoint? {
        val h = hostForUrl(host)
        val candidates = listOf("https://$h:$port" to true, "http://$h:$port" to false)
        for ((base, https) in candidates) {
            val request = Request.Builder()
                .url("$base/v1/join")
                .header("User-Agent", "libhttpclient/1.0.0.0")
                .header("Accept", "*/*")
                .get()
                .build()
            try {
                longClient.newBuilder().callTimeout(7000, TimeUnit.MILLISECONDS).build()
                    .newCall(request).execute().use { response ->
                    if (response.code in 200..299) {
                        logInfo("[NetherNet] upstream signaling OK: $base (HTTP ${response.code})")
                        return SignalingEndpoint(base, https)
                    }
                    logInfo("[NetherNet] probe $base HTTP ${response.code}, trying next")
                }
            } catch (t: Throwable) {
                logInfo("[NetherNet] probe $base failed: ${t.javaClass.simpleName}: ${t.message}")
                // 尝试下一个协议
            }
        }
        return null
    }

    fun requestAnswer(endpoint: SignalingEndpoint, networkId: String, offerSdp: String): String {
        val url = "${endpoint.baseUrl}/v1/join/$networkId"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "libhttpclient/1.0.0.0")
            .header("Accept", "*/*")
            .post(offerSdp.toByteArray(Charsets.UTF_8).toRequestBody("application/sdp".toMediaType()))
            .build()
        longClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (response.code != 200) {
                val hint = if (response.code == 401) {
                    "（上游拒绝 WebRTC 身份：多人会话 token 无效/过期或被微软拒绝；请确认 ProtoHax 已选 Xbox 账号并查看日志 NetherNet multiplayer token 相关行）"
                } else ""
                throw IOException("NetherNet signaling answer failed (HTTP ${response.code})$hint: ${body.take(300)}")
            }
            if (body.isBlank()) throw IOException("NetherNet signaling returned empty SDP answer")
            return body
        }
    }
}