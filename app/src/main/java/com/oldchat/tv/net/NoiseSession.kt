package com.oldchat.tv.net

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 主服 /v3 加密通道（Noise_NK_25519_ChaChaPoly_SHA256）。
 *
 * 与官方客户端的 /v3/ws 不同，这里只复用它的 HTTP 分帧：
 * 26 字节帧头 + ChaCha20-Poly1305 密文，POST 到 {host}/v3/rpc。
 * 只有红包（以及钱包余额）走这条通道，其余功能仍走开放网关。
 */
object NoiseSession {

    private const val PROLOGUE = "ocnext-v3"
    private const val PROTOCOL = "Noise_NK_25519_ChaChaPoly_SHA256"
    private const val CLIENT_PAYLOAD = "{\"client\":\"ocnext-android\"}"
    private const val HEADER_LEN = 26
    private val OCTET = "application/octet-stream".toMediaType()

    private val lock = Any()

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private var host = ""
    private var keyId = 0
    private var serverPub: ByteArray? = null
    private var sessionId: ByteArray? = null
    private var c2s: ByteArray? = null
    private var s2c: ByteArray? = null
    private var expiresAt = 0L
    private var sendCounter = 0L

    @Volatile
    var lastStatus: Int = 0
        private set

    @Volatile
    var lastErrorText: String = ""
        private set

    fun hasSession(): Boolean = synchronized(lock) { sessionId != null && c2s != null && s2c != null }

    fun clear() {
        synchronized(lock) {
            sessionId = null
            c2s = null
            s2c = null
            expiresAt = 0L
            sendCounter = 0L
        }
    }

    fun isFrameError(text: String): Boolean {
        if (text.isEmpty()) return false
        return text.contains("SESSION") || text.contains("BAD_FRAME") || text.contains("NOISE")
    }

    /** 建立或复用会话；host 变化、会话过期、没有会话时都会重新握手。 */
    fun ensure(targetHost: String) {
        synchronized(lock) {
            if (valid(targetHost)) return
            if (host != targetHost) {
                host = targetHost
                keyId = 0
                serverPub = null
                sessionId = null
                c2s = null
                s2c = null
                expiresAt = 0L
                sendCounter = 0L
            }
            if (serverPub == null || keyId <= 0) fetchKeys(targetHost)
            val pub = serverPub
            if (pub == null || keyId <= 0) throw IllegalStateException("拿不到服务器公钥")
            handshake(targetHost, pub, keyId)
        }
    }

    private fun valid(targetHost: String): Boolean {
        if (targetHost.isEmpty() || targetHost != host) return false
        if (sessionId == null || c2s == null || s2c == null) return false
        return nowMs() < expiresAt - 60_000
    }

    private fun nowMs(): Long = System.currentTimeMillis()

    /** GET /v3/keys，取 active 的公钥（没有 active 时取第一个）。 */
    fun fetchKeys(targetHost: String) {
        val text = httpGet("$targetHost/v3/keys", 10_000)
        val root = JSONObject(text)
        val keys = root.optJSONArray("keys") ?: throw IllegalStateException("公钥列表为空")
        var foundPub: ByteArray? = null
        var foundId = 0
        for (i in 0 until keys.length()) {
            val k = keys.optJSONObject(i) ?: continue
            val hex = k.optString("public_hex")
            if (hex.length != 64) continue
            val id = k.optInt("key_id", 0)
            val active = k.optBoolean("active", false)
            if (foundPub == null || active) {
                foundPub = NoiseCrypto.hexToBytes(hex)
                foundId = id
                if (active) break
            }
        }
        val pub = foundPub ?: throw IllegalStateException("公钥列表为空")
        synchronized(lock) {
            serverPub = pub
            keyId = foundId
        }
    }

    /** GET /v3/bootstrap，返回 base_url（可用时）。 */
    fun bootstrap(targetHost: String): String {
        val text = httpGet("$targetHost/v3/bootstrap", 10_000)
        return JSONObject(text).optString("base_url")
    }

    private fun handshake(targetHost: String, pub: ByteArray, kid: Int) {
        var h = ByteArray(32)
        val protocolBytes = PROTOCOL.toByteArray(Charsets.UTF_8)
        System.arraycopy(protocolBytes, 0, h, 0, minOf(32, protocolBytes.size))
        var ck = h.copyOf()

        h = mixHash(h, PROLOGUE.toByteArray(Charsets.UTF_8))
        h = mixHash(h, pub)

        val ephemeral = NoiseCrypto.random32()
        val clientPub = NoiseCrypto.scalarMult(ephemeral, NoiseCrypto.basePoint())
        h = mixHash(h, clientPub)

        val ee = NoiseCrypto.scalarMult(ephemeral, pub)
        var step = NoiseCrypto.hkdf2(ck, ee)
        ck = step[0]
        val sealed = NoiseCrypto.aeadSeal(
            step[1],
            NoiseCrypto.nonce(0L),
            CLIENT_PAYLOAD.toByteArray(Charsets.UTF_8),
            h
        )
        h = mixHash(h, sealed)

        val msg1 = ByteArray(HEADER_LEN + 32 + sealed.size)
        System.arraycopy(header(1, kid, 0L, ByteArray(16)), 0, msg1, 0, HEADER_LEN)
        System.arraycopy(clientPub, 0, msg1, HEADER_LEN, 32)
        System.arraycopy(sealed, 0, msg1, HEADER_LEN + 32, sealed.size)

        val resp = postFrame("$targetHost/v3/rpc", msg1, 15_000)
            ?: throw IllegalStateException("握手 HTTP $lastStatus：${lastErrorText.trim()}")
        if (resp.size < 74) throw IllegalStateException("握手响应异常（${resp.size} 字节）")
        if (resp[0].toInt() != 1 || ((resp[1].toInt() and 0xFF) shr 6) != 2) {
            throw IllegalStateException("握手帧类型异常")
        }
        val sid = resp.copyOfRange(2, 18)
        val body = resp.copyOfRange(HEADER_LEN, resp.size)
        if (body.size < 48) throw IllegalStateException("握手消息太短")
        val serverPub2 = body.copyOfRange(0, 32)
        h = mixHash(h, serverPub2)

        val ee2 = NoiseCrypto.scalarMult(ephemeral, serverPub2)
        step = NoiseCrypto.hkdf2(ck, ee2)
        ck = step[0]
        val ct = body.copyOfRange(32, body.size)
        val plain = NoiseCrypto.aeadOpen(step[1], NoiseCrypto.nonce(0L), ct, h)

        val keys = NoiseCrypto.hkdf2(ck, ByteArray(0))
        val payload = JSONObject(String(plain, Charsets.UTF_8))
        val expires = payload.optLong("expires_at", nowMs() + 7 * 24 * 3600 * 1000L)
        synchronized(lock) {
            host = targetHost
            keyId = kid
            serverPub = pub
            sessionId = sid
            c2s = keys[0]
            s2c = keys[1]
            expiresAt = expires
            sendCounter = ((nowMs() * 1000L) and 0xFFFFFFFFFFFFL) shl 16
        }
    }

    private fun mixHash(h: ByteArray, data: ByteArray): ByteArray {
        val next = NoiseCrypto.sha256(h, data)
        return next.copyOf(32)
    }

    private fun header(type: Int, kid: Int, counter: Long, sid: ByteArray): ByteArray {
        val out = ByteArray(HEADER_LEN)
        out[0] = 1
        out[1] = (((type and 3) shl 6) or (kid and 0x3F)).toByte()
        System.arraycopy(sid, 0, out, 2, minOf(16, sid.size))
        for (i in 0 until 8) out[i + 18] = ((counter shr (56 - i * 8)) and 0xFF).toByte()
        return out
    }

    fun encrypt(targetHost: String, payload: ByteArray): ByteArray {
        val sid: ByteArray
        val txKey: ByteArray
        val kid: Int
        val counter: Long
        synchronized(lock) {
            if (targetHost != host) throw IllegalStateException("会话未建立")
            sid = sessionId ?: throw IllegalStateException("会话未建立")
            txKey = c2s ?: throw IllegalStateException("会话未建立")
            kid = keyId
            sendCounter++
            counter = sendCounter
        }
        val head = header(0, kid, counter, sid)
        val sealed = NoiseCrypto.aeadSeal(txKey, NoiseCrypto.nonce(counter), payload, head)
        return head + sealed
    }

    fun decrypt(frame: ByteArray): ByteArray {
        if (frame.size < 42) throw IllegalStateException("帧太短")
        val rxKey = synchronized(lock) { s2c } ?: throw IllegalStateException("会话未建立")
        if (frame[0].toInt() != 1 || ((frame[1].toInt() and 0xFF) shr 6) != 0) {
            throw IllegalStateException("帧类型异常")
        }
        var counter = 0L
        for (i in 0 until 8) counter = (counter shl 8) or (frame[18 + i].toLong() and 0xFF)
        val head = frame.copyOfRange(0, HEADER_LEN)
        val body = frame.copyOfRange(HEADER_LEN, frame.size)
        return NoiseCrypto.aeadOpen(rxKey, NoiseCrypto.nonce(counter), body, head)
    }

    /** POST 二进制帧；HTTP 非 2xx 返回 null，并由 lastStatus / lastErrorText 记录原因。 */
    fun postFrame(url: String, data: ByteArray, timeoutMs: Int): ByteArray? {
        val call = http.newCall(
            Request.Builder().url(url).post(data.toRequestBody(OCTET)).build()
        )
        call.timeout().timeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        lastStatus = 0
        lastErrorText = ""
        call.execute().use { resp ->
            lastStatus = resp.code
            if (!resp.isSuccessful) {
                lastErrorText = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                return null
            }
            return resp.body?.bytes() ?: ByteArray(0)
        }
    }

    private fun httpGet(url: String, timeoutMs: Int): String {
        val call = http.newCall(Request.Builder().url(url).get().build())
        call.timeout().timeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        call.execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            return text
        }
    }
}
