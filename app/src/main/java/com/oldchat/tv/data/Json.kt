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

