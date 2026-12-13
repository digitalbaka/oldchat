package com.oldchat.tv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * 实时同步：sync.poll 长轮询（最长挂起 25 秒）+ 带 since_ms 的会话增量 + 缺失 seq 补齐。
 * 严格禁止短间隔全量轮询；429 / FLOOD_WAIT 指数退避。
 */
object SyncEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var lastDialogRefresh = 0L

    fun start() {
        if (!Session.isLoggedIn) return
        if (job?.isActive == true) return
        job = scope.launch { loop() }
    }

    fun stop() {
        job?.cancel()
        job = null
        SyncBus.connected(false)
    }

    private suspend fun loop() {
        var backoff = 2L
        while (currentCoroutineContext().isActive) {
            if (!Session.isLoggedIn) {
                delay(1000)
                continue
            }
            try {
                val pts = Session.pts
                val r = Api.syncPoll(pts, 25)
                backoff = 2
                SyncBus.connected(true)
                val tooLong = r.optBoolean("too_long", false)
                if (tooLong) {
                    catchUpDifference()
                    SyncBus.emit(SyncEvent(100, 0, null))
                } else {
                    val events = r.optJSONArray("events")
                    if (events != null) {
                        for (i in 0 until events.length()) {
                            handle(events.optJSONObject(i) ?: continue)
                        }
                    }
                    val newPts = r.optLong("pts", pts)
                    if (newPts > 0) Session.savePts(newPts)
                    maybeRefreshDialogs()
                }
                delay(if (r.optBoolean("has_more", false)) 200 else 150)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                SyncBus.connected(false)
                if (e.code == "UNAUTHORIZED") {
                    AuthBus.notifyExpired()
                    delay(5000)
                    continue
                }
                val wait = when {
                    e.code.startsWith("FLOOD_WAIT_") -> e.floodWait
                    e.httpCode == 429 -> maxOf(e.retryAfter, e.floodWait, 30L)
                    else -> backoff
                }.coerceAtLeast(2L)
                delay(wait * 1000)
                backoff = (backoff * 2).coerceAtMost(30)
            } catch (_: Exception) {
                SyncBus.connected(false)
                delay(backoff * 1000)
                backoff = (backoff * 2).coerceAtMost(30)
            }
        }
    }

    private suspend fun maybeRefreshDialogs() {
        val now = System.currentTimeMillis()
        if (now - lastDialogRefresh < 2000) return
        lastDialogRefresh = now
        try {
            ChatRepo.refreshDialogs(false)
            ChatRepo.syncMissingMessages()
            SyncBus.emit(SyncEvent(100, 0, null))
        } catch (e: ApiException) {
            if (e.code == "UNAUTHORIZED") throw e
            // 其它错误（429 等）静默跳过，等下一次长轮询
        } catch (_: Exception) {
        }
    }

    /** pts 偏移过旧时，用 sync.getDifference 逐页补事件。 */
    private suspend fun catchUpDifference() {
        var pts = Session.pts
        var guard = 0
        while (guard < 5) {
            val d = Api.syncGetDifference(pts, 200)
            val events = d.optJSONArray("events")
            if (events != null) {
                for (i in 0 until events.length()) {
                    handle(events.optJSONObject(i) ?: continue)
                }
            }
            val next = d.optLong("pts", pts)
            if (next > 0) {
                Session.savePts(next)
                pts = next
            }
            guard++
            if (!d.optBoolean("has_more", false) || next <= 0) break
        }
        runCatching { ChatRepo.refreshDialogs(false) }
        runCatching { ChatRepo.syncMissingMessages() }
    }

    private suspend fun handle(e: JSONObject) {
        val kind = e.optInt("kind", 0)
        val chatId = e.optLong("chat_id", 0)
        val payload = e.optJSONObject("payload")
        when (kind) {
            1 -> {
                if (payload != null) {
                    if (!payload.has("chat_id") || payload.optLong("chat_id", 0) <= 0) payload.put("chat_id", chatId)
                    Db.messagePut(payload)
                    updateDialogForIncoming(chatId, payload)
                }
            }
            2 -> {
                val readSeq = payload?.optLong("read_seq", 0) ?: 0
                Db.dialogPatch(chatId) {
                    if (readSeq > 0) it.put("read_seq", readSeq)
                    it.put("unread", 0)
                    it.put("mentions", 0)
                }
            }
            3 -> {
                val outbox = payload?.optLong("outbox_read_seq", 0) ?: 0
                if (outbox > 0) Db.dialogPatch(chatId) { it.put("outbox_read_seq", outbox) }
            }
            4 -> {
                Db.dialogPatch(chatId) { it.put("mentions", it.optInt("mentions", 0) + 1) }
            }
            5 -> {
                // 加入新会话：会话增量刷新会带回来
            }
            6 -> {
                Db.chatRemove(chatId)
            }
            7 -> {
                if (payload != null) {
                    Db.dialogPatch(chatId) { d ->
                        if (payload.has("muted")) d.put("muted", payload.optBoolean("muted", false))
                        if (payload.has("mute_until")) d.put("mute_until", payload.optLong("mute_until", 0))
                        if (payload.has("folded")) d.put("folded", payload.optBoolean("folded", false))
                    }
                }
            }
            8 -> {
                val event = payload?.optString("event").orEmpty()
                if (event == "friend_request" || event == "friend_accepted") {
                    runCatching { FriendRepo.refresh() }
                }
                if (event == "friend_accepted" || event == "group_invite" || event == "join_reviewed") {
                    runCatching { ChatRepo.refreshDialogs(false) }
                    SyncBus.emit(SyncEvent(100, 0, null))
                }
                Db.kvPut("friends_dirty", "1")
            }
        }
        SyncBus.emit(SyncEvent(kind, chatId, payload))
    }

    private fun updateDialogForIncoming(chatId: Long, msg: JSONObject) {
        if (chatId <= 0) return
        Db.dialogPatch(chatId) { d ->
            val seq = msg.optLong("seq", 0)
            if (seq > d.optLong("top_seq", 0)) d.put("top_seq", seq)
            d.put("last_preview", messagePreview(msg))
            d.put("activity_ms", msg.optLong("created_at", System.currentTimeMillis()))
            val mine = msg.optLong("sender_id", 0) == Session.userId
            if (!mine && ChatRepo.activeChatId != chatId) {
                d.put("unread", d.optInt("unread", 0) + 1)
            }
        }
    }
}
