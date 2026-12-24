package com.oldchat.tv.data

import com.oldchat.tv.net.NoiseSession
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

class ApiException(
    val code: String,
    override val message: String,
    val httpCode: Int = 0,
    val floodWait: Long = 0,
    val retryAfter: Long = 0
) : Exception(message)

/**
 * 旧聊 Next 开放网关客户端。
 * 全部接口走 POST /open/api/rpc 的 JSON 信封；token 放在 JSON 顶层字段，不加任何自定义请求头。
 */
object Api {

    const val WEB_BASE = "https://oc.mcl0.cn"
    private const val BASE_HTTPS = "$WEB_BASE/open/api/rpc"
    private const val BASE_HTTP = "http://oc.mcl0.cn/open/api/rpc"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    @Volatile
    var token: String = ""

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(35, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** 长轮询专用：readTimeout 必须大于 25 秒挂起时间。 */
    val pollClient: OkHttpClient = client.newBuilder()
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    /** 媒体上传 / 下载。 */
    val ioClient: OkHttpClient = client.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    // ---------------- 底层 ----------------

    fun call(method: String, params: JSONObject = JSONObject(), poll: Boolean = false): JSONObject {
        return single(execute(method, params, poll, withToken = true))
    }

    private fun callAnon(method: String, params: JSONObject = JSONObject()): JSONObject {
        return single(execute(method, params, poll = false, withToken = false))
    }

    private fun execute(method: String, params: JSONObject, poll: Boolean, withToken: Boolean): JSONArray {
        val envelope = JSONObject()
        if (withToken && token.isNotBlank()) envelope.put("token", token)
        val calls = JSONArray()
        calls.put(
            JSONObject()
                .put("id", 1)
                .put("m", method)
                .put("p", params)
        )
        envelope.put("calls", calls)
        val payload = envelope.toString().toRequestBody(JSON_MEDIA)

        var lastSsl: Exception? = null
        // 老电视可能缺少新根证书 / 未启用 TLS1.2：SSL 握手失败时回退到文档支持的 http 网关。
        for (url in listOf(BASE_HTTPS, BASE_HTTP)) {
            try {
                val request = Request.Builder().url(url).post(payload).build()
                val c = if (poll) pollClient else client
                c.newCall(request).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) throw parseHttpError(resp.code, text, resp.headers)
                    val root = try {
                        JSONObject(text)
                    } catch (_: Exception) {
                        throw ApiException("BAD_RESPONSE", "服务器响应格式错误")
                    }
                    val results = root.optJSONArray("results")
                    if (results == null) {
                        if (!root.optBoolean("ok", true)) {
                            throw ApiException(root.optString("err", "UNKNOWN"), root.optString("msg", ""))
                        }
                        return JSONArray().put(JSONObject().put("id", 1).put("ok", true).put("r", root))
                    }
                    return results
                }
            } catch (e: ApiException) {
                throw e
            } catch (e: SSLException) {
                lastSsl = e
            } catch (e: Exception) {
                if (url == BASE_HTTP) throw e
                // 非 SSL 的普通网络错误不做 http 回退，直接抛出，避免重复请求
                throw e
            }
        }
        throw (lastSsl ?: IOException("网络请求失败"))
    }

    private fun parseHttpError(code: Int, text: String, headers: Headers): ApiException {
        var err = "HTTP_$code"
        var msg = text.take(300)
        try {
            val o = JSONObject(text)
            err = o.optString("err", err)
            msg = o.optString("msg", msg)
        } catch (_: Exception) {
        }
        val flood = Regex("FLOOD_WAIT_(\\d+)").find(text)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0
        val retry = headers["Retry-After"]?.toLongOrNull() ?: 0
        if (flood > 0) err = "FLOOD_WAIT_$flood"
        return ApiException(err, msg.ifBlank { err }, code, flood, retry)
    }

    private fun single(results: JSONArray): JSONObject {
        var hit: JSONObject? = null
        for (i in 0 until results.length()) {
            val r = results.optJSONObject(i) ?: continue
            if (r.optLong("id", 0) == 1L) {
                hit = r
                break
            }
            if (hit == null) hit = r
        }
        val r = hit ?: throw ApiException("EMPTY_RESULT", "服务器未返回结果")
        if (!r.optBoolean("ok", false)) {
            val code = r.optString("err", "UNKNOWN")
            val msg = r.optString("msg").ifBlank { code }
            throw ApiException(code, msg)
        }
        return r.optJSONObject("r") ?: JSONObject()
    }

    // ---------------- 登录与资料 ----------------

    fun login(username: String, password: String): JSONObject {
        val p = JSONObject()
            .put("username", username)
            .put("password", password)
            .put("model", "OldChatTV")
            .put("device_model", "OldChatTV")
            .put("os_version", android.os.Build.VERSION.RELEASE ?: "")
            .put("client_version", "0.2.0")
        return callAnon("auth.login", p)
    }

    fun logout(): JSONObject = call("auth.logout")

    fun me(): JSONObject = call("users.me")

    fun usersGet(ids: List<Long>, known: JSONObject): JSONObject {
        return call(
            "users.get",
            JSONObject()
                .put("ids", JSONArray(ids))
                .put("known_vers", known)
        )
    }

    fun usersFind(q: String): JSONObject = call("users.find", JSONObject().put("q", q))

    fun usersProfile(userId: Long): JSONObject = call("users.profile", JSONObject().put("user_id", userId))

    // ---------------- 好友 ----------------

    fun friendsList(): JSONObject = call("friends.list")

    fun friendsRequests(): JSONObject = call("friends.requests")

    fun friendsRequest(toUserId: Long): JSONObject = call("friends.request", JSONObject().put("to_user_id", toUserId))

    fun friendsRespond(requestId: Long, accept: Boolean): JSONObject {
        return call("friends.respond", JSONObject().put("request_id", requestId).put("accept", accept))
    }

    fun friendsRemark(friendUserId: Long, remark: String): JSONObject {
        return call("friends.remark", JSONObject().put("friend_user_id", friendUserId).put("remark", remark))
    }

    // ---------------- 会话 / 群 ----------------

    fun dialogsGet(sinceMs: Long, limit: Int = 200): JSONObject {
        return call(
            "dialogs.get",
            JSONObject()
                .put("since_ms", sinceMs)
                .put("limit", limit)
        )
    }

    fun chatsOpenDirect(peerUserId: Long): JSONObject {
        return call("chats.openDirect", JSONObject().put("peer_user_id", peerUserId))
    }

    fun chatsGetInfo(chatId: Long): JSONObject = call("chats.getInfo", JSONObject().put("chat_id", chatId))

    fun chatsCreateGroup(title: String, memberIds: List<Long>): JSONObject {
        return call(
            "chats.createGroup",
            JSONObject()
                .put("title", title)
                .put("member_ids", JSONArray(memberIds))
        )
    }

    fun chatsJoin(chatId: Long, reason: String = ""): JSONObject {
        val p = JSONObject().put("chat_id", chatId)
        if (reason.isNotBlank()) p.put("reason", reason.take(60))
        return call("chats.join", p)
    }

    fun chatsLeave(chatId: Long): JSONObject = call("chats.leave", JSONObject().put("chat_id", chatId))

    fun dialogsSetSettings(chatId: Long, muted: Boolean?, muteUntil: Long?, folded: Boolean?): JSONObject {
        val p = JSONObject().put("chat_id", chatId)
        if (muted != null) p.put("muted", muted)
        if (muteUntil != null) p.put("mute_until", muteUntil.coerceAtLeast(0))
        if (folded != null) p.put("folded", folded)
        return call("dialogs.setSettings", p)
    }

    fun membersDiff(chatId: Long, sinceVer: Long, limit: Int = 200): JSONObject {
        return call(
            "chat.members.diff",
            JSONObject()
                .put("chat_id", chatId)
                .put("since_ver", sinceVer)
                .put("limit", limit)
        )
    }

    fun onlineCount(chatId: Long): JSONObject = call("chat.onlineCount", JSONObject().put("chat_id", chatId))

    // ---------------- 消息 ----------------

    fun messagesHistory(chatId: Long, anchorSeq: Long, dir: String, limit: Int, known: JSONObject): JSONObject {
        return call(
            "messages.getHistory",
            JSONObject()
                .put("chat_id", chatId)
                .put("anchor_seq", anchorSeq)
                .put("dir", dir)
                .put("limit", limit)
                .put("known", known)
        )
    }

    fun messagesSend(
        chatId: Long,
        randomId: Long,
        type: Int,
        body: String,
        mediaId: Long? = null,
        replySeq: Long? = null,
        mentions: JSONArray = JSONArray(),
        burnAfter: Int = 0,
        extra: JSONObject = JSONObject(),
        forwardMediaIds: List<Long> = emptyList()
    ): JSONObject {
        val p = JSONObject()
            .put("chat_id", chatId)
            .put("random_id", randomId)
            .put("type", type)
            .put("body", body)
            .put("mentions", mentions)
            .put("burn_after", burnAfter)
            .put("extra", extra)
        if (mediaId != null && mediaId > 0) p.put("media_id", mediaId)
        if (replySeq != null && replySeq > 0) p.put("reply_seq", replySeq)
        if (forwardMediaIds.isNotEmpty()) p.put("forward_media_ids", JSONArray(forwardMediaIds))
        return call("messages.send", p)
    }

    fun messagesRead(chatId: Long, maxSeq: Long): JSONObject {
        return call("messages.read", JSONObject().put("chat_id", chatId).put("max_seq", maxSeq))
    }

    fun messagesEdit(chatId: Long, seq: Long, body: String): JSONObject {
        return call("messages.edit", JSONObject().put("chat_id", chatId).put("seq", seq).put("body", body))
    }

    fun messagesDelete(chatId: Long, seq: Long): JSONObject {
        return call("messages.delete", JSONObject().put("chat_id", chatId).put("seq", seq))
    }

    // ---------------- 同步 ----------------

    fun syncGetState(): JSONObject = call("sync.getState")

    fun syncGetDifference(pts: Long, limit: Int = 200): JSONObject {
        return call("sync.getDifference", JSONObject().put("pts", pts).put("limit", limit))
    }

    fun syncPoll(pts: Long, timeout: Int = 25): JSONObject {
        return call(
            "sync.poll",
            JSONObject()
                .put("pts", pts)
                .put("timeout", timeout)
                .put("limit", 200),
            poll = true
        )
    }

    // ---------------- 主服加密通道 / 红包 ----------------

    @Volatile
    private var v3Base: String = ""

    /**
     * 红包只能走主服 /v3 加密通道：开放网关白名单不含 redpacket.*，会直接返回 403 METHOD_NOT_ALLOWED。
     * 这里复用网关登录拿到的同一个 token，只是把信封装进 Noise NK 加密帧后 POST 到 /v3/rpc。
     */
    fun v3Call(method: String, params: JSONObject = JSONObject(), readTimeoutMs: Int = 30_000): JSONObject {
        var lastError: ApiException? = null
        for (attempt in 1..2) {
            val host = v3Host()
            val envelope = JSONObject()
            if (method != "auth.login" && token.isNotBlank()) envelope.put("token", token)
            envelope.put(
                "calls",
                JSONArray().put(JSONObject().put("id", 1).put("m", method).put("p", params))
            )
            val frame = try {
                NoiseSession.ensure(host)
                NoiseSession.encrypt(host, envelope.toString().toByteArray(Charsets.UTF_8))
            } catch (e: Exception) {
                NoiseSession.clear()
                lastError = ApiException("NOISE_ERROR", "加密通道握手失败：${e.message ?: "未知错误"}")
                continue
            }
            val resp = try {
                NoiseSession.postFrame("$host/v3/rpc", frame, readTimeoutMs)
            } catch (e: Exception) {
                NoiseSession.clear()
                lastError = ApiException("NETWORK", "连接主服加密通道失败：${e.message ?: "网络错误"}")
                continue
            }
            if (resp == null) {
                val text = NoiseSession.lastErrorText.trim()
                if (attempt == 1 && NoiseSession.isFrameError(text)) {
                    NoiseSession.clear()
                    continue
                }
                throw ApiException("HTTP_${NoiseSession.lastStatus}", "主服拒绝了请求（${text.take(200)}）")
            }
            val plain = try {
                NoiseSession.decrypt(resp)
            } catch (e: Exception) {
                if (attempt == 1) {
                    NoiseSession.clear()
                    continue
                }
                throw ApiException("NOISE_DECRYPT", "通道解密失败，请重新登录后再试")
            }
            val root = try {
                JSONObject(String(plain, Charsets.UTF_8))
            } catch (e: Exception) {
                throw ApiException("BAD_JSON", "服务器响应格式错误")
            }
            val results = root.optJSONArray("results")
            if (results == null || results.length() == 0) {
                val err = root.optString("err", "UNKNOWN")
                throw ApiException(err, root.optString("msg", err))
            }
            val r = results.optJSONObject(0)
            if (r != null && r.optBoolean("ok", false)) {
                return r.optJSONObject("r") ?: JSONObject()
            }
            val code = r?.optString("err").orEmpty().ifBlank { "ERROR" }
            val msg = r?.optString("msg").orEmpty().ifBlank {
                if (code == "UNAUTHORIZED") "登录已失效，请返回重新登录" else code
            }
            throw ApiException(code, msg)
        }
        throw lastError ?: ApiException("NOISE_ERROR", "加密通道重试后仍失败")
    }

    /** /v3 通道的地址：先试网站主域，TLS 不可用（老电视）时退到 http，再不行看 /v3/bootstrap。 */
    private fun v3Host(): String {
        v3Base.takeIf { it.isNotBlank() }?.let { return it }
        for (candidate in listOf(originOf(WEB_BASE), originOf(BASE_HTTP))) {
            if (candidate.isBlank()) continue
            try {
                NoiseSession.fetchKeys(candidate)
                v3Base = candidate
                return candidate
            } catch (_: Exception) {
            }
            try {
                val base = NoiseSession.bootstrap(candidate)
                val origin = originOf(base)
                if (origin.isNotBlank()) {
                    v3Base = origin
                    return origin
                }
            } catch (_: Exception) {
            }
        }
        throw ApiException("NOISE_UNAVAILABLE", "这台服务器没有开放加密通道，红包暂不可用")
    }

    private fun originOf(url: String): String {
        val scheme = url.indexOf("://")
        if (scheme < 0) return ""
        val slash = url.indexOf('/', scheme + 3)
        return if (slash < 0) url else url.substring(0, slash)
    }

    fun redPacketSend(chatId: Long, title: String, totalAmount: Int, totalCount: Int): JSONObject {
        return v3Call(
            "redpacket.send",
            JSONObject()
                .put("chat_id", chatId)
                .put("title", title.trim())
                .put("total_amount", totalAmount)
                .put("total_count", totalCount.coerceAtLeast(1))
        )
    }

    fun redPacketDetail(packetId: String): JSONObject {
        return v3Call("redpacket.detail", JSONObject().put("packet_id", packetId.trim()))
    }

    fun redPacketClaim(packetId: String): JSONObject {
        return v3Call("redpacket.claim", JSONObject().put("packet_id", packetId.trim()))
    }

    // ---------------- 媒体 ----------------

    fun mediaGetUrls(chatId: Long, items: List<Pair<Long, String>>): JSONObject {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("media_id", it.first).put("kind", it.second)) }
        return call("media.getUrls", JSONObject().put("chat_id", chatId).put("items", arr))
    }

    fun mediaCheck(sha256: String, md5: String, size: Long): JSONObject {
        val p = JSONObject().put("sha256", sha256).put("size", size)
        if (md5.isNotBlank()) p.put("md5", md5)
        return call("media.check", p)
    }

    fun mediaUploadInit(sha256: String, md5: String, size: Long, mime: String, filename: String): JSONObject {
        val p = JSONObject()
            .put("sha256", sha256)
            .put("size", size)
            .put("mime", mime)
            .put("filename", filename)
            .put("transport", "proxy")
            .put("accept_put", true)
        if (md5.isNotBlank()) p.put("md5", md5)
        return call("media.uploadInit", p)
    }

    fun mediaUploadChunk(uploadId: String, offset: Long, dataB64: String): JSONObject {
        return call(
            "media.uploadChunk",
            JSONObject()
                .put("upload_id", uploadId)
                .put("offset", offset)
                .put("data_b64", dataB64)
        )
    }

    fun mediaUploadComplete(uploadId: String, width: Int, height: Int, duration: Int): JSONObject {
        return call(
            "media.uploadComplete",
            JSONObject()
                .put("upload_id", uploadId)
                .put("width", width)
                .put("height", height)
                .put("duration", duration)
        )
    }

    // ---------------- 朋友圈 ----------------

    fun momentsFeed(beforeId: Long, limit: Int, scope: String): JSONObject {
        return call(
            "moments.feed",
            JSONObject()
                .put("before_id", beforeId)
                .put("limit", limit)
                .put("scope", scope)
        )
    }

    fun momentsUser(userId: Long, beforeId: Long, limit: Int): JSONObject {
        return call(
            "moments.user",
            JSONObject()
                .put("user_id", userId)
                .put("before_id", beforeId)
                .put("limit", limit)
        )
    }

    fun momentsCreate(body: String, mediaIds: List<Long>, location: String, visibility: Int): JSONObject {
        val mediaUrls = JSONArray()
        mediaIds.forEach { mediaUrls.put("ocmedia://pub/$it/orig") }
        return call(
            "moments.create",
            JSONObject()
                .put("body", body)
                .put("media_ids", JSONArray(mediaIds))
                .put("media_urls", mediaUrls)
                .put("location", location)
                .put("visibility", visibility)
        )
    }

    fun momentsLike(momentId: Long): JSONObject = call("moments.like", JSONObject().put("moment_id", momentId))

    fun momentsComment(momentId: Long, replyToUserId: Long, body: String): JSONObject {
        return call(
            "moments.comment",
            JSONObject()
                .put("moment_id", momentId)
                .put("reply_to_user_id", replyToUserId)
                .put("body", body)
        )
    }

    fun momentsDelete(momentId: Long): JSONObject = call("moments.delete", JSONObject().put("moment_id", momentId))
}
