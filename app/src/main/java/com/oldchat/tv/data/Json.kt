package com.oldchat.tv.data

import org.json.JSONArray
import org.json.JSONObject

fun JSONObject.str(key: String, def: String = ""): String = optString(key, def)
fun JSONObject.lng(key: String, def: Long = 0L): Long = optLong(key, def)
fun JSONObject.int(key: String, def: Int = 0): Int = optInt(key, def)
fun JSONObject.flag(key: String, def: Boolean = false): Boolean = optBoolean(key, def)
fun JSONObject.obj(key: String): JSONObject? = optJSONObject(key)
fun JSONObject.list(key: String): JSONArray? = optJSONArray(key)

fun JSONObject.userId(): Long = lng("user_id")
fun JSONObject.chatId(): Long = lng("chat_id")
fun JSONObject.avatarMediaId(): Long = lng("avatar_media_id")
fun JSONObject.avatarUrl(): String = str("avatar_url")
fun JSONObject.profileVer(): Long = lng("profile_ver")

/** 用户 / 群成员的展示名，兼容昵称、群昵称、备注、用户名与 UID。 */
fun JSONObject.displayName(): String {
    val nick = str("nickname").ifBlank { str("group_nick") }.ifBlank { str("remark") }
    if (nick.isNotBlank()) return nick
    val uname = str("username")
    if (uname.isNotBlank()) return uname
    val code = str("uid_code")
    if (code.isNotBlank()) return code
    val id = lng("user_id")
    return if (id > 0) "用户$id" else "未知用户"
}

data class QuoteInfo(val id: String, val text: String, val userId: Long, val senderName: String)
data class ParsedBody(val text: String, val quote: QuoteInfo?)

/** 文本消息 body 可能带引用包装：{"text":"...","quote":{...}} */
fun parseMessageBody(type: Int, body: String): ParsedBody {
    if (type != 1) return ParsedBody(body, null)
    val trimmed = body.trimStart()
    if (!trimmed.startsWith("{")) return ParsedBody(body, null)
    return try {
        val o = JSONObject(body)
        if (!o.has("text") && !o.has("quote")) return ParsedBody(body, null)
        val text = if (o.has("text")) o.optString("text") else ""
        val q = o.optJSONObject("quote")
        val quote = if (q != null) {
            QuoteInfo(
                id = q.optString("id", ""),
                text = q.optString("text", ""),
                userId = q.optLong("user_id", 0),
                senderName = q.optString("sender_name", "")
            )
        } else null
        ParsedBody(text, quote)
    } catch (_: Exception) {
        ParsedBody(body, null)
    }
}

fun messagePreview(m: JSONObject): String {
    if (m.optBoolean("deleted", false)) return "[已撤回]"
    val p = when (m.optInt("type", 1)) {
        1 -> parseMessageBody(1, m.optString("body")).text
        2 -> "[图片]"
        3 -> "[语音]"
        4 -> "[文件] " + fileInfoOf(m).name
        5 -> "[红包]"
        6 -> m.optString("body")
        7 -> "[名片] " + (cardInfoOf(m.optString("body"))?.name ?: "")
        8 -> "[小程序] " + (miniAppInfoOf(m.optString("body"))?.title ?: "")
        else -> m.optString("body")
    }
    return p.replace('\n', ' ').trim().ifBlank { "[消息]" }.take(60)
}

// ---------------- 名片 ----------------

data class CardInfo(
    val kind: String,
    val userId: Long,
    val chatId: Long,
    val name: String,
    val avatarMediaId: Long,
    val memberCount: Int,
    val raw: JSONObject
)

fun cardInfoOf(body: String): CardInfo? {
    val root = try {
        JSONObject(body)
    } catch (_: Exception) {
        return null
    }
    val card = root.optJSONObject("card") ?: root
    val nested = card.optJSONObject("user") ?: card.optJSONObject("group")
    val src = nested ?: card
    var kind = card.optString("kind", root.optString("kind", ""))
    if (kind.isBlank() && nested != null) kind = if (card.has("user_id") || card.has("uid")) "user" else "group"
    val uid = src.optLong("user_id", src.optLong("uid", card.optLong("user_id", 0)))
    val chatId = src.optLong("chat_id", src.optLong("group_id", card.optLong("chat_id", 0)))
    val name = src.optString("nickname")
        .ifBlank { src.optString("title") }
        .ifBlank { src.optString("name") }
        .ifBlank { src.optString("username") }
    val avatar = src.optLong("avatar_media_id", card.optLong("avatar_media_id", 0))
    val count = src.optInt("member_count", card.optInt("member_count", 0))
    if (kind.isBlank()) kind = if (chatId > 0) "group" else "user"
    return CardInfo(kind, uid, chatId, name, avatar, count, card)
}

// ---------------- 小程序卡片（只读展示） ----------------

data class MiniAppInfo(val title: String, val appId: String, val icon: String, val desc: String)

fun miniAppInfoOf(body: String): MiniAppInfo? {
    val root = try {
        JSONObject(body)
    } catch (_: Exception) {
        return null
    }
    val m = root.optJSONObject("miniapp") ?: root
    return MiniAppInfo(
        title = m.optString("title").ifBlank { m.optString("name") },
        appId = m.optString("app_id"),
        icon = m.optString("icon").ifBlank { m.optString("icon_url") },
        desc = m.optString("desc").ifBlank { m.optString("description") }
    )
}

// ---------------- 文件 ----------------

data class FileInfo(val name: String, val size: Long, val expiresAt: Long)

fun fileInfoOf(msg: JSONObject): FileInfo {
    val body = msg.optString("body")
    var name = ""
    var size = 0L
    try {
        val o = JSONObject(body)
        name = o.optString("name").ifBlank { o.optString("filename") }.ifBlank { o.optString("file_name") }
        size = o.optLong("size", o.optLong("bytes", 0))
    } catch (_: Exception) {
        name = body
    }
    if (name.isBlank()) name = "文件"
    val ext = msg.optJSONObject("ext")
    val expires = ext?.optLong("file_expires_at", 0) ?: 0
    return FileInfo(name, size, expires)
}

fun redPacketText(msg: JSONObject): String {
    val body = msg.optString("body")
    return try {
        val o = JSONObject(body)
        o.optString("text").ifBlank { o.optString("title") }.ifBlank { o.optString("remark") }.ifBlank { body }
    } catch (_: Exception) {
        body
    }
}

/** 红包消息体：{"packet_id":"rp_...","text":"","total_amount":50,"total_count":1,"v":1} */
data class RedPacketInfo(
    val packetId: String,
    val greeting: String,
    val amount: Double,
    val count: Int,
    val raw: JSONObject
)

fun redPacketInfoOf(msg: JSONObject): RedPacketInfo? {
    val body = msg.optString("body").trim()
    if (!body.startsWith("{")) return null
    val o = try {
        JSONObject(body)
    } catch (_: Exception) {
        return null
    }
    val packetId = o.optString("packet_id").ifBlank { o.optString("id") }
    val greeting = o.optString("text").ifBlank { o.optString("title") }.ifBlank { o.optString("remark") }
    val amount = o.optDouble("total_amount", o.optDouble("amount", 0.0))
    val count = o.optInt("total_count", o.optInt("count", 0))
    if (packetId.isBlank() && amount <= 0 && count <= 0) return null
    return RedPacketInfo(packetId, greeting, amount, count, o)
}

fun moneyText(value: Double): String {
    if (value <= 0) return ""
    return if (value == Math.floor(value)) {
        "¥" + value.toLong()
    } else {
        String.format(java.util.Locale.US, "¥%.2f", value)
    }
}

fun voiceDuration(msg: JSONObject): Int {
    val body = msg.optString("body")
    try {
        val o = JSONObject(body)
        return o.optInt("duration", o.optInt("seconds", 0))
    } catch (_: Exception) {
        return body.toIntOrNull() ?: 0
    }
}

fun mediaIdOf(msg: JSONObject): Long = msg.optLong("media_id", 0)

/**
 * 消息媒体引用：优先顶层 media_id，其次 body 里的 media_id / media_ref / ocmedia:// 串。
 * 兼容服务端把媒体信息放进 body JSON 的旧消息。
 */
fun mediaRefOf(msg: JSONObject, defaultChatId: Long): OcMediaRef? {
    val direct = msg.optLong("media_id", 0)
    if (direct > 0) return OcMediaRef(defaultChatId, direct, "orig")
    val body = msg.optString("body").trim()
    if (body.startsWith("{")) {
        try {
            val o = JSONObject(body)
            val id = o.optLong("media_id", o.optLong("id", 0))
            if (id > 0) return OcMediaRef(defaultChatId, id, "orig")
            val ref = o.optString("media_ref").ifBlank { o.optString("url") }.ifBlank { o.optString("media_url") }
            parseOcMedia(ref, defaultChatId)?.let { return it }
        } catch (_: Exception) {
        }
    }
    return parseOcMedia(body, defaultChatId)
}

// ---------------- 视频识别（协议未单独定义视频类型，按媒体名/说明识别） ----------------

private val videoExts = setOf(
    "mp4", "m4v", "mkv", "webm", "mov", "avi", "3gp", "3g2", "ts", "flv", "wmv", "mpeg", "mpg", "ogv"
)

private val videoNameRegex = Regex(
    """(?i)[\w\-.]+\.(mp4|m4v|mkv|webm|mov|avi|3gp|3g2|ts|flv|wmv|mpeg|mpg|ogv)(\?|#|\b)"""
)

fun isVideoName(name: String): Boolean {
    val ext = name.trim().substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase()
    return ext in videoExts
}

fun looksLikeVideo(text: String): Boolean =
    text.contains("video/", ignoreCase = true) || videoNameRegex.containsMatchIn(text)

/** 视频消息判断：type=4 看文件名；type=2 看 body/ext 中的视频线索。 */
fun messageIsVideo(msg: JSONObject): Boolean {
    return when (msg.optInt("type", 1)) {
        4 -> isVideoName(fileInfoOf(msg).name)
        2 -> {
            val body = msg.optString("body")
            if (body.isNotBlank() && looksLikeVideo(body)) return true
            val extra = msg.optJSONObject("ext")?.optJSONObject("extra")
            extra != null && extra.optInt("duration", 0) > 0
        }
        else -> false
    }
}

fun momentMediaIsVideo(moment: JSONObject, index: Int): Boolean {
    val urls = moment.optJSONArray("media_urls") ?: return false
    return looksLikeVideo(urls.optString(index))
}

fun messageTypeName(type: Int): String = when (type) {
    1 -> "文本"
    2 -> "图片"
    3 -> "语音"
    4 -> "文件"
    5 -> "红包"
    6 -> "系统"
    7 -> "名片"
    8 -> "小程序"
    else -> "消息"
}

fun visibilityText(v: Int): String = when (v) {
    1 -> "仅好友可见"
    2 -> "仅自己可见"
    else -> "公开"
}

// ---------------- ocmedia:// 引用 ----------------

data class OcMediaRef(val chatId: Long, val mediaId: Long, val kind: String)

/** ocmedia://pub/<media_id>/<kind> 或 ocmedia://<chat_id>/<media_id>/<kind> */
fun parseOcMedia(url: String, defaultChatId: Long = 0): OcMediaRef? {
    val m = Regex("^ocmedia://(pub|\\d+)/(\\d+)/(orig|thumb)$").find(url.trim()) ?: return null
    val g = m.groupValues
    val chat = if (g[1] == "pub") 0L else g[1].toLongOrNull() ?: defaultChatId
    val mediaId = g[2].toLongOrNull() ?: return null
    val kind = if (g[3].isBlank()) "thumb" else g[3]
    return OcMediaRef(chat, mediaId, kind)
}

/** 朋友圈配图的媒体引用（优先 media_ids，其次 media_urls）。 */
fun momentMediaRefs(moment: JSONObject): List<OcMediaRef> {
    val refs = ArrayList<OcMediaRef>()
    val ids = moment.optJSONArray("media_ids")
    if (ids != null) {
        for (i in 0 until ids.length()) {
            val id = ids.optLong(i, 0)
            if (id > 0) refs.add(OcMediaRef(0, id, "thumb"))
        }
    }
    if (refs.isEmpty()) {
        val urls = moment.optJSONArray("media_urls")
        if (urls != null) {
            for (i in 0 until urls.length()) {
                parseOcMedia(urls.optString(i), 0)?.let { refs.add(it) }
            }
        }
    }
    return refs
}

