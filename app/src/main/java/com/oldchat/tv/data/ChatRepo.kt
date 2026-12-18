package com.oldchat.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Random

/**
 * 会话 / 消息仓库：进入聊天先渲染本地库，只对缺失的 seq 区间发请求。
 */
object ChatRepo {

    private val io = Dispatchers.IO
    private val historyLock = Mutex()
    private val hasMoreBefore = HashMap<Long, Boolean>()
    private val lastRead = HashMap<Long, Long>()

    @Volatile
    var activeChatId: Long = 0

    // ---------------- 会话列表 ----------------

    suspend fun refreshDialogs(full: Boolean = false): List<JSONObject> = withContext(io) {
        val since = if (full) 0L else Db.kvGetLong("dialogs_since_ms", 0L)
        val r = Api.dialogsGet(since, 200)
        val arr = r.optJSONArray("dialogs")
        Db.dialogPutAll(arr)
        val serverMs = r.optLong("server_ms", 0)
        if (serverMs > 0) Db.kvPutLong("dialogs_since_ms", serverMs)

        val peerIds = ArrayList<Long>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val d = arr.optJSONObject(i) ?: continue
                if (d.optInt("type", 1) == 1) {
                    val peer = d.optLong("peer_user_id", 0)
                    if (peer > 0) peerIds.add(peer)
                }
            }
        }
        ensureUsers(peerIds)
        Db.dialogsAll()
    }

    suspend fun ensureUsers(ids: Collection<Long>) = withContext(io) {
        val missing = ids.distinct().filter { it > 0 && Db.userGet(it) == null }
        if (missing.isEmpty()) return@withContext
        missing.chunked(200).forEach { chunk ->
            runCatching {
                val r = Api.usersGet(chunk, Db.knownVers())
                Db.userPutAll(r.optJSONArray("users"))
            }
        }
    }

    suspend fun cachedDialogs(): List<JSONObject> = withContext(io) { Db.dialogsAll() }

    fun dialog(chatId: Long): JSONObject? = Db.dialogGet(chatId)

    fun saveChat(chat: JSONObject) {
        val chatId = chat.optLong("chat_id", 0)
        if (chatId <= 0) return
        val old = Db.dialogGet(chatId)
        val merged = if (old != null) JSONObject(old.toString()) else JSONObject()
        for (key in chat.keys()) merged.put(key, chat.get(key))
        Db.dialogPut(merged)
    }

    // ---------------- 消息历史 ----------------

    suspend fun loadMessages(chatId: Long): List<JSONObject> = withContext(io) {
        historyLock.withLock {
            val localCount = Db.messageCount(chatId)
            val top = Db.dialogGet(chatId)?.optLong("top_seq", 0) ?: 0
            if (localCount == 0) {
                runCatching { fetchHistory(chatId, 0, "before", 50) }
            } else if (top > 0) {
                var max = Db.messageMaxSeq(chatId)
                var guard = 0
                while (top > max && guard < 6) {
                    val n = runCatching { fetchHistory(chatId, max, "after", 100) }.getOrDefault(0)
                    val newMax = Db.messageMaxSeq(chatId)
                    guard++
                    if (n == 0 || newMax <= max) {
                        runCatching { fetchHistory(chatId, 0, "before", 50) }
                        break
                    }
                    max = newMax
                }
            }
            Unit
        }
        Db.messages(chatId, 120)
    }

    suspend fun cachedMessages(chatId: Long): List<JSONObject> = withContext(io) { Db.messages(chatId, 120) }

    suspend fun newMessages(chatId: Long, afterSeq: Long): List<JSONObject> = withContext(io) {
        Db.messagesAfter(chatId, afterSeq, 100)
    }

    suspend fun loadOlder(chatId: Long, currentMinSeq: Long): List<JSONObject> = withContext(io) {
        historyLock.withLock {
            if (currentMinSeq > 1 && hasMoreBefore[chatId] != false) {
                val n = runCatching { fetchHistory(chatId, currentMinSeq, "before", 50) }.getOrDefault(0)
                if (n == 0) hasMoreBefore[chatId] = false
            }
            Unit
        }
        Db.messages(chatId, 60, beforeSeq = currentMinSeq)
    }

    private suspend fun fetchHistory(chatId: Long, anchor: Long, dir: String, limit: Int): Int {
        val r = Api.messagesHistory(chatId, anchor, dir, limit, Db.knownVers())
        Db.userPutAll(r.optJSONArray("users"))
        Db.membersPutAll(chatId, r.optJSONArray("members"))
        val messages = r.optJSONArray("messages")
        var count = 0
        if (messages != null) {
            for (i in 0 until messages.length()) {
                val m = messages.optJSONObject(i) ?: continue
                if (!m.has("chat_id")) m.put("chat_id", chatId)
                Db.messagePut(m)
                count++
            }
        }
        val outbox = r.optLong("outbox_read_seq", 0)
        if (outbox > 0) Db.dialogPatch(chatId) { it.put("outbox_read_seq", outbox) }
        val hasMore = r.optBoolean(if (dir == "before") "has_more_before" else "has_more_after", false)
        if (dir == "before") hasMoreBefore[chatId] = hasMore
        return count
    }

    /** 补齐所有会话缺失的 seq；返回真正拉到新消息的会话数，供同步层判断是否需要通知界面。 */
    suspend fun syncMissingMessages(): Int = withContext(io) {
        var changed = 0
        for (d in Db.dialogsAll()) {
            val chatId = d.optLong("chat_id", 0)
            val top = d.optLong("top_seq", 0)
            if (chatId <= 0 || top <= 0) continue
            var max = Db.messageMaxSeq(chatId)
            if (max <= 0 || top <= max) continue
            historyLock.withLock {
                var guard = 0
                while (top > Db.messageMaxSeq(chatId) && guard < 3) {
                    val before = Db.messageMaxSeq(chatId)
                    val n = runCatching { fetchHistory(chatId, before, "after", 100) }.getOrDefault(0)
                    guard++
                    if (n == 0 || Db.messageMaxSeq(chatId) <= before) break
                }
            }
            if (Db.messageMaxSeq(chatId) > max) {
                changed++
                SyncBus.emit(SyncEvent(100, chatId, null))
            }
        }
        changed
    }

    // ---------------- 发送 / 已读 / 编辑 / 撤回 ----------------

    suspend fun sendMessage(
        chatId: Long,
        type: Int,
        body: String,
        mediaId: Long? = null,
        replySeq: Long? = null,
        extra: JSONObject = JSONObject()
    ): JSONObject = withContext(io) {
        val randomId = newRandomId()
        var last: Exception? = null
        repeat(2) { attempt ->
            try {
                val r = Api.messagesSend(
                    chatId = chatId,
                    randomId = randomId,
                    type = type,
                    body = body,
                    mediaId = mediaId,
                    replySeq = replySeq,
                    extra = extra
                )
                val msg = r.optJSONObject("message") ?: JSONObject()
                if (!msg.has("chat_id")) msg.put("chat_id", chatId)
                if (!msg.has("seq")) msg.put("seq", r.optLong("seq", 0))
                if (!msg.has("created_at")) msg.put("created_at", r.optLong("created_at", System.currentTimeMillis()))
                if (!msg.has("sender_id")) msg.put("sender_id", Session.userId)
                if (!msg.has("type")) msg.put("type", type)
                if (!msg.has("body")) msg.put("body", body)
                if ((mediaId ?: 0) > 0 && msg.optLong("media_id", 0) <= 0) msg.put("media_id", mediaId!!)
                if ((replySeq ?: 0) > 0 && msg.optLong("reply_seq", 0) <= 0) msg.put("reply_seq", replySeq!!)
                Db.messagePut(msg)
                Db.dialogPatch(chatId) { d ->
                    d.put("top_seq", msg.optLong("seq", 0))
                    d.put("last_preview", messagePreview(msg))
                    d.put("activity_ms", msg.optLong("created_at", System.currentTimeMillis()))
                    d.put("unread", 0)
                    d.put("read_seq", msg.optLong("seq", 0))
                }
                SyncBus.emit(SyncEvent(100, chatId, null))
                return@withContext msg
            } catch (e: ApiException) {
                throw e
            } catch (e: Exception) {
                last = e
                if (attempt == 0) delay(700)
            }
        }
        throw (last ?: ApiException("SEND_FAILED", "发送失败"))
    }

    suspend fun markRead(chatId: Long, maxSeq: Long) = withContext(io) {
        if (maxSeq <= 0) return@withContext
        val last = lastRead[chatId] ?: 0
        if (maxSeq <= last) return@withContext
        lastRead[chatId] = maxSeq
        try {
            Api.messagesRead(chatId, maxSeq)
        } catch (_: Exception) {
            lastRead[chatId] = last
        }
        Db.dialogPatch(chatId) {
            it.put("unread", 0)
            it.put("mentions", 0)
            it.put("read_seq", maxSeq)
        }
    }

    suspend fun editMessage(chatId: Long, seq: Long, body: String): JSONObject? = withContext(io) {
        val r = Api.messagesEdit(chatId, seq, body)
        val ver = r.optLong("edit_ver", 1)
        val updated = Db.messagePatch(chatId, seq) {
            it.put("body", body)
            it.put("edit_ver", ver)
        }
        SyncBus.emit(SyncEvent(100, chatId, null))
        updated
    }

    suspend fun recallMessage(chatId: Long, seq: Long): JSONObject? = withContext(io) {
        Api.messagesDelete(chatId, seq)
        val updated = Db.messagePatch(chatId, seq) {
            it.put("deleted", true)
            it.put("body", "")
        }
        SyncBus.emit(SyncEvent(100, chatId, null))
        updated
    }

    private fun newRandomId(): Long {
        var v = (System.currentTimeMillis() shl 20) xor Random().nextLong()
        if (v == 0L) v = System.nanoTime()
        return v
    }

    // ---------------- 会话设置 / 群 ----------------

    suspend fun setDialogSettings(chatId: Long, muted: Boolean?, folded: Boolean?): JSONObject =
        withContext(io) {
            val r = Api.dialogsSetSettings(chatId, muted, null, folded)
            Db.dialogPatch(chatId) {
                if (muted != null) it.put("muted", muted)
                if (folded != null) it.put("folded", folded)
            }
            SyncBus.emit(SyncEvent(100, chatId, null))
            r
        }

    suspend fun openDirect(userId: Long): JSONObject = withContext(io) {
        val r = Api.chatsOpenDirect(userId)
        val chat = r.optJSONObject("chat") ?: throw ApiException("CHAT_NOT_FOUND", "无法创建会话")
        saveChat(chat)
        SyncBus.emit(SyncEvent(100, chat.optLong("chat_id", 0), null))
        r
    }

    fun cachedGroupInfo(chatId: Long): JSONObject? {
        val raw = Db.kvGet("group_info_$chatId") ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    suspend fun fetchGroupInfo(chatId: Long): JSONObject = withContext(io) {
        val r = Api.chatsGetInfo(chatId)
        val chat = r.optJSONObject("chat") ?: r.takeIf { it.optLong("chat_id", 0) > 0 }
        chat?.let { saveChat(it) }
        Db.kvPut("group_info_$chatId", r.toString())
        r
    }

    suspend fun createGroup(title: String, memberIds: List<Long>): JSONObject = withContext(io) {
        val r = Api.chatsCreateGroup(title, memberIds)
        val chat = r.optJSONObject("chat") ?: throw ApiException("GROUP_CREATE_FAILED", "创建群聊失败")
        saveChat(chat)
        SyncBus.emit(SyncEvent(100, chat.optLong("chat_id", 0), null))
        r
    }

    suspend fun joinGroup(chatId: Long, reason: String = ""): JSONObject = withContext(io) {
        val r = Api.chatsJoin(chatId, reason)
        runCatching { refreshDialogs(false) }
        r
    }

    suspend fun leaveGroup(chatId: Long): JSONObject = withContext(io) {
        val r = Api.chatsLeave(chatId)
        Db.chatRemove(chatId)
        SyncBus.emit(SyncEvent(6, chatId, null))
        r
    }

    suspend fun loadMembers(chatId: Long, force: Boolean = false): List<JSONObject> = withContext(io) {
        val cached = Db.membersAll(chatId)
        val localVer = Db.kvGetLong("members_ver_$chatId", 0)
        val dialogVer = Db.dialogGet(chatId)?.optLong("members_ver", 0) ?: 0
        if (!force && cached.isNotEmpty() && localVer > 0 && localVer >= dialogVer) return@withContext cached

        var since = localVer
        var guard = 0
        while (guard < 6) {
            val r = Api.membersDiff(chatId, since, 200)
            Db.membersPutAll(chatId, r.optJSONArray("members"))
            Db.userPutAll(r.optJSONArray("users"))
            val next = r.optLong("next_ver", since)
            Db.kvPutLong("members_ver_$chatId", next)
            guard++
            val hasMore = r.optBoolean("has_more", false)
            if (!hasMore || next <= since) break
            since = next
        }
        Db.membersAll(chatId)
    }

    suspend fun onlineCount(chatId: Long): Int = withContext(io) {
        runCatching { Api.onlineCount(chatId).optInt("online", 0) }.getOrDefault(0)
    }
}
