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

/** 宽松解析 JSON 对象：只有以 { 开头才尝试，失败返回 null。 */
fun jsonObjectOrNull(raw: String?): JSONObject? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    if (text.startsWith("{")) {
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            null
        }
    }
    // 个别服务端会把 JSON 再序列化成字符串，body 以引号开头
    if (text.startsWith("\"")) {
        return try {
            when (val value = org.json.JSONTokener(text).nextValue()) {
                is JSONObject -> value
                is String -> jsonObjectOrNull(value)
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }
    return null
}

data class QuoteInfo(val id: String, val text: String, val userId: Long, val senderName: String)
data class ParsedBody(val text: String, val quote: QuoteInfo?)

/**
 * 文本消息 body 可能带引用包装：{"text":"...","quote":{...}}。
 * 官方客户端发视频时也用 type=1，body 为 {"text":"[视频] x.mp4","video":{...}}；
 * 个别版本会把内层再序列化一次（text 是 JSON 字符串），这里一并拆开，避免把裸 JSON 显示在气泡里。
 */
fun parseMessageBody(type: Int, body: String): ParsedBody {
    if (type != 1) return ParsedBody(body, null)
    var o = jsonObjectOrNull(body) ?: return ParsedBody(body, null)
    var depth = 0
    while (depth < 3) {
        if (!o.has("text") && !o.has("quote") && !o.has("video")) return ParsedBody(body, null)
        val q = o.optJSONObject("quote")
        val quote = if (q != null) {
            QuoteInfo(
                id = q.optString("id", ""),
                text = q.optString("text", ""),
                userId = q.optLong("user_id", 0),
                senderName = q.optString("sender_name", "")
            )
        } else null
        val textValue = o.optString("text")
        val nested = jsonObjectOrNull(textValue)
        if (nested != null && (nested.has("text") || nested.has("video"))) {
            o = nested
            depth++
            continue
        }
        var text = textValue
        if (text.isBlank() && o.has("video")) {
            val v = o.optJSONObject("video")
            val name = v?.optString("file_name").orEmpty().ifBlank { v?.optString("name").orEmpty() }
            text = if (name.isNotBlank()) "[视频] $name" else "[视频]"
        }
        return ParsedBody(text.ifBlank { if (quote == null) text else "" }, quote)
    }
    return ParsedBody("[消息]", null)
}

fun messagePreview(m: JSONObject): String {
    if (m.optBoolean("deleted", false)) return "[已撤回]"
    val p = when (m.optInt("type", 1)) {
        1 -> videoInfoOf(m)?.let { "[视频] " + it.displayName } ?: parseMessageBody(1, m.optString("body")).text
        2 -> "[图片]"
        3 -> "[语音]"
        4 -> {
            val f = fileInfoOf(m)
            "[" + MediaTypes.kindText(MediaTypes.kindOf(f.name, f.mime)) + "] " + f.name
        }
        5 -> "[红包] " + redPacketInfoOf(m).blessing.orEmpty()
        6 -> m.optString("body")
        7 -> "[名片] " + (cardInfoOf(m.optString("body"))?.name ?: "")
        8 -> "[小程序] " + (miniAppInfoOf(m.optString("body"))?.title ?: "")
        else -> videoInfoOf(m)?.let { "[视频] " + it.displayName } ?: m.optString("body")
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

data class MiniAppInfo(
    val title: String,
    val appId: String,
    val icon: String,
    val desc: String,
    val name: String = "",
    val image: String = "",
    val author: String = "",
    val version: String = ""
) {
    val displayName: String get() = name.ifBlank { title }.ifBlank { appId }
    val isEmpty: Boolean get() = title.isBlank() && appId.isBlank() && name.isBlank() && image.isBlank() && desc.isBlank()
}

fun miniAppInfoOf(body: String): MiniAppInfo? {
    val root = jsonObjectOrNull(body) ?: return null
    val m = root.optJSONObject("miniapp") ?: root
    return miniAppInfoOf(m)
}

/** 小程序对象字段与官方 Web 客户端一致：app_id / name / title / desc / icon / image / author / version_name。 */
fun miniAppInfoOf(m: JSONObject): MiniAppInfo = MiniAppInfo(
    title = m.optString("title").ifBlank { m.optString("name") },
    appId = m.optString("app_id"),
    icon = m.optString("icon").ifBlank { m.optString("icon_url") },
    desc = m.optString("desc").ifBlank { m.optString("description") },
    name = m.optString("name").ifBlank { m.optString("app_name") },
    image = m.optString("image")
        .ifBlank { m.optString("cover") }
        .ifBlank { m.optString("cover_url") },
    author = m.optString("author"),
    version = m.optString("version_name").ifBlank { m.optString("version") }
)

/** 朋友圈条目里的 miniapp 卡片（协议字段 `miniapp`，可能为 null 或 JSON 字符串）。 */
fun momentMiniAppOf(moment: JSONObject): MiniAppInfo? {
    val value = moment.opt("miniapp") ?: return null
    val obj = when (value) {
        is JSONObject -> value
        is String -> jsonObjectOrNull(value)
        else -> null
    } ?: return null
    val info = miniAppInfoOf(obj)
    return info.takeIf { !it.isEmpty }
}

// ---------------- 文件 ----------------

data class FileInfo(
    val name: String,
    val size: Long,
    val expiresAt: Long,
    val mediaId: Long = 0,
    val mime: String = ""
)

/** 去掉官方客户端写在文件名前的「文件:」「[文件]」等前缀，避免气泡里出现「文件：文件：」。 */
fun cleanFileName(raw: String): String {
    var name = raw.trim()
    var guard = 0
    while (guard < 4) {
        val hit = listOf("文件：", "文件:", "[文件]", "【文件】", "文件 ")
            .firstOrNull { name.startsWith(it) } ?: break
        name = name.removePrefix(hit).trim()
        guard++
    }
    return name
}

fun fileInfoOf(msg: JSONObject): FileInfo {
    val body = msg.optString("body")
    var name: String
    var size = 0L
    var mediaId = msg.optLong("media_id", 0)
    var mime = msg.optString("mime")
    val o = jsonObjectOrNull(body)
    if (o != null) {
        name = o.optString("name")
            .ifBlank { o.optString("filename") }
            .ifBlank { o.optString("file_name") }
        size = o.optLong("size", o.optLong("bytes", 0))
        if (mediaId <= 0) mediaId = o.optLong("media_id", o.optLong("mediaId", 0))
        if (mime.isBlank()) mime = o.optString("mime")
        if (name.isBlank()) name = o.optString("text")
    } else {
        name = body
    }
    if (mime.isBlank()) mime = msg.optJSONObject("ext")?.optString("mime").orEmpty()
    if (size <= 0) size = msg.optJSONObject("ext")?.optLong("size", 0) ?: 0
    name = cleanFileName(name.split('\n').firstOrNull().orEmpty())
    if (name.isBlank()) name = "文件"
    val ext = msg.optJSONObject("ext")
    val expires = ext?.optLong("file_expires_at", 0) ?: 0
    return FileInfo(name, size, expires, mediaId, mime)
}

// ---------------- 红包（只读） ----------------

data class RedPacketInfo(
    val blessing: String,
    val amount: String,
    val count: String
) {
    val isEmpty: Boolean get() = blessing.isBlank() && amount.isBlank() && count.isBlank()

    /** 气泡 / 弹窗里的多行展示文本。 */
    fun detailText(): String {
        val lines = ArrayList<String>()
        if (blessing.isNotBlank()) lines.add(blessing)
        if (amount.isNotBlank()) lines.add("金额：$amount")
        if (count.isNotBlank()) lines.add("个数：$count")
        return lines.joinToString("\n")
    }
}

/**
 * 红包消息（type=5）只读解析。
 * 开放网关文档只约定「红包（只读展示）」，未公开 body 字段，这里按常见键名宽松取值，绝不发起领取请求。
 */
fun redPacketInfoOf(msg: JSONObject): RedPacketInfo {
    val body = msg.optString("body")
    val o = jsonObjectOrNull(body) ?: return RedPacketInfo(cleanFileName(body), "", "")
    val packet = o.optJSONObject("red_packet")
        ?: o.optJSONObject("redpacket")
        ?: o.optJSONObject("hongbao")
        ?: o.optJSONObject("packet")
        ?: o
    val blessing = packet.optString("text")
        .ifBlank { packet.optString("title") }
        .ifBlank { packet.optString("remark") }
        .ifBlank { packet.optString("blessing") }
        .ifBlank { packet.optString("greeting") }
        .ifBlank { packet.optString("memo") }
        .ifBlank { o.optString("text").ifBlank { o.optString("title") } }
    val amount = packet.optString("amount_text")
        .ifBlank { packet.optString("amount_str") }
        .ifBlank {
            val v = packet.opt("amount") ?: packet.opt("total_amount") ?: packet.opt("money")
            when (v) {
                null, JSONObject.NULL -> ""
                is Number -> formatAmount(v.toDouble(), packet)
                else -> v.toString()
            }
        }
    val count = packet.optString("count_text").ifBlank {
        val v = packet.opt("count") ?: packet.opt("num") ?: packet.opt("total_count")
            ?: packet.opt("quantity") ?: packet.opt("total_num")
        when (v) {
            null, JSONObject.NULL -> ""
            is Number -> v.toInt().toString() + " 个"
            else -> v.toString()
        }
    }
    return RedPacketInfo(blessing.trim(), amount.trim(), count.trim())
}

/**
 * 红包的 packet_id（拆红包必须的入参）：
 * 顶层 packet_id，或 redpacket / red_packet / hongbao / packet 对象里的 packet_id。
 */
fun redPacketIdOf(msg: JSONObject): String {
    val o = jsonObjectOrNull(msg.optString("body")) ?: return ""
    o.optString("packet_id").trim().takeIf { it.isNotBlank() }?.let { return it }
    for (key in listOf("redpacket", "red_packet", "hongbao", "packet")) {
        val p = o.optJSONObject(key) ?: continue
        p.optString("packet_id").trim().takeIf { it.isNotBlank() }?.let { return it }
    }
    return ""
}

private fun formatAmount(value: Double, packet: JSONObject): String {    // 常见实现用「分」存储；带明确单位字段时直接按字段展示。
    val unit = packet.optString("amount_unit").ifBlank { packet.optString("unit") }.lowercase()
    if (unit == "cent" || unit == "cents" || unit == "fen" || unit == "分") {
        return String.format(java.util.Locale.US, "%.2f 元", value / 100.0)
    }
    if (unit == "yuan" || unit == "元") {
        return String.format(java.util.Locale.US, "%.2f 元", value)
    }
    return if (value == value.toLong().toDouble()) value.toLong().toString()
    else String.format(java.util.Locale.US, "%.2f", value)
}

// ---------------- 语音 / 媒体引用 ----------------

fun voiceDuration(msg: JSONObject): Int {
    val body = msg.optString("body")
    val o = jsonObjectOrNull(body)
    if (o != null) {
        val seconds = o.optInt("duration", o.optInt("seconds", o.optInt("length", 0)))
        if (seconds > 0) return seconds
        val ms = o.optLong("duration_ms", 0)
        if (ms > 0) return (ms / 1000).toInt().coerceAtLeast(1)
        return 0
    }
    return body.toIntOrNull() ?: 0
}

fun mediaIdOf(msg: JSONObject): Long = msg.optLong("media_id", 0)

/**
 * 解析消息里真正可用的媒体引用：
 * 顶层 media_id 优先，其次 body 内的 media_id / media_ref / url（ocmedia:// 或数字 ID），兼容语音与文件。
 */
fun mediaRefOf(msg: JSONObject, defaultChatId: Long = 0): OcMediaRef? {
    val chatId = msg.optLong("chat_id", defaultChatId)
    val direct = msg.optLong("media_id", msg.optLong("mediaId", 0))
    if (direct > 0) return OcMediaRef(chatId, direct, "orig")
    var o = jsonObjectOrNull(msg.optString("body"))
    var depth = 0
    while (o != null && depth < 3) {
        val nested = o.optJSONObject("media") ?: o.optJSONObject("file") ?: o.optJSONObject("voice")
        val src = nested ?: o
        val id = src.optLong("media_id", src.optLong("mediaId", src.optLong("file_id", 0)))
        if (id > 0) return OcMediaRef(chatId, id, "orig")
        for (key in listOf("url", "media_url", "media_ref", "file_url", "src")) {
            val ref = parseOcMedia(src.optString(key), chatId)
            if (ref != null) return OcMediaRef(chatId, ref.mediaId, "orig")
        }
        val textJson = o.optString("text")
        o = jsonObjectOrNull(textJson)
        depth++
    }
    return null
}

// ---------------- 视频 ----------------

data class VideoInfo(
    val mediaId: Long,
    val thumbMediaId: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val size: Long,
    val fileName: String,
    val mime: String
) {
    val displayName: String get() = fileName.ifBlank { "视频" }
    val durationSeconds: Int get() = (durationMs / 1000).toInt()
    val playable: Boolean get() = mediaId > 0
}

/**
 * 识别视频消息。协议文档未单列视频 type，官方客户端实际用 type=1 + body：
 * {"text":"[视频] a.mp4","video":{"media_id":13719,"thumb_media_id":13718,...}}；
 * 也兼容内层再序列化一次的写法，以及 type=4 文件消息里带了视频文件的情况。
 */
fun videoInfoOf(msg: JSONObject): VideoInfo? {
    var o = jsonObjectOrNull(msg.optString("body"))
    var depth = 0
    while (o != null && depth < 3) {
        val v = o.optJSONObject("video")
            ?: jsonObjectOrNull(o.optString("video"))
            ?: o.optJSONObject("video_info")
        if (v != null) {
            val info = videoFrom(v, o, msg)
            if (info != null) return info
        }
        if (o.has("mime") && o.optString("mime").startsWith("video/") && o.has("media_id")) {
            videoFrom(o, o, msg)?.let { return it }
        }
        o = jsonObjectOrNull(o.optString("text"))
            ?: jsonObjectOrNull(o.optString("body"))
            ?: jsonObjectOrNull(o.optString("data"))
        depth++
    }
    // 文件消息兜底：type=4 且文件名 / MIME 指向视频
    if (msg.optInt("type", 1) == 4) {
        val f = fileInfoOf(msg)
        if (f.mediaId > 0 && MediaTypes.kindOf(f.name, f.mime) == MediaKind.VIDEO) {
            val d = jsonObjectOrNull(msg.optString("body"))
            return VideoInfo(
                mediaId = f.mediaId,
                thumbMediaId = d?.optLong("thumb_media_id", 0) ?: 0,
                durationMs = d?.optLong("duration_ms", 0) ?: 0,
                width = 0,
                height = 0,
                size = f.size,
                fileName = f.name,
                mime = f.mime.ifBlank { "video/*" }
            )
        }
    }
    return null
}

private fun videoFrom(v: JSONObject, root: JSONObject, msg: JSONObject): VideoInfo? {
    var mediaId = v.optLong("media_id", v.optLong("mediaId", 0))
    if (mediaId <= 0) mediaId = root.optLong("media_id", 0)
    if (mediaId <= 0) {
        for (key in listOf("url", "media_url", "src", "video_url")) {
            parseOcMedia(v.optString(key))?.let {
                mediaId = it.mediaId
                return@let
            }
            if (mediaId > 0) break
        }
    }
    if (mediaId <= 0) return null
    val name = v.optString("file_name")
        .ifBlank { v.optString("filename") }
        .ifBlank { v.optString("name") }
        .ifBlank { fileInfoOf(msg).name.takeIf { MediaTypes.kindOf(it) == MediaKind.VIDEO } }
        .orEmpty()
    var duration = v.optLong("duration_ms", 0)
    if (duration <= 0) {
        val sec = v.optLong("duration", 0)
        duration = if (sec in 1..36000) sec * 1000 else 0
    }
    return VideoInfo(
        mediaId = mediaId,
        thumbMediaId = v.optLong("thumb_media_id", v.optLong("thumbMediaId", 0)),
        durationMs = duration,
        width = v.optInt("width", 0),
        height = v.optInt("height", 0),
        size = v.optLong("size", fileInfoOf(msg).size),
        fileName = name,
        mime = v.optString("mime").ifBlank { v.optString("mime_type") }.ifBlank { msg.optString("mime") }
    )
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

/**
 * 朋友圈里被标记为视频的格子下标：协议文档没有视频字段，这里只读取服务端可能附带的白名单字段，
 * 没有就靠视频缩略图下载结果兜底判断，不做任何猜测性推断。
 */
fun momentVideoIndexes(moment: JSONObject): Set<Int> {
    val out = HashSet<Int>()
    fun collect(arr: JSONArray?, value: Long) {
        if (arr == null) return
        for (i in 0 until arr.length()) {
            if (arr.optLong(i, -1L) == value) out.add(i)
        }
    }
    val videoIds = moment.optJSONArray("video_media_ids") ?: moment.optJSONArray("media_video_ids")
    if (videoIds != null) {
        val ids = ArrayList<Long>()
        moment.optJSONArray("media_ids")?.let { arr ->
            for (i in 0 until arr.length()) ids.add(arr.optLong(i, 0))
        }
        for (i in 0 until videoIds.length()) collect(moment.optJSONArray("media_ids"), videoIds.optLong(i, 0))
    }
    val types = moment.optJSONArray("media_types") ?: moment.optJSONArray("media_kinds")
    if (types != null) {
        for (i in 0 until types.length()) {
            val t = types.optString(i).lowercase()
            if (t.startsWith("video")) out.add(i)
        }
    }
    return out
}
