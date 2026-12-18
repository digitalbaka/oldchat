package com.oldchat.tv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * 实时同步：sync.poll 长轮询 + 带 since_ms 的会话增量 + 缺失 seq 补齐。
 * 严格禁止短间隔全量轮询；429 / FLOOD_WAIT 指数退避。
 *
 * 及时性要点（协议第 3.4 节）：
 * - 群消息不会写入 pts，只能靠每次 poll 返回后带 since_ms 的 dialogs.get 发现，
 *   因此 poll 挂起时间决定群消息最坏延迟，这里用 10 秒（协议允许 1..25 秒）；
 * - 回到前台 / 网络恢复时调用 [wake]，打断退避等待并立刻补一次增量，不等下一轮长轮询；
 * - pts 兜底使用响应里的 server_pts，避免 too_long 后 pts 不前进导致一直落后。
 */
object SyncEngine {

    /**
     * 单次长轮询挂起秒数。协议把 timeout 夹紧在 1..25 秒，官方建议 25 秒；
     * 但群消息不写入 pts，只能靠每次 poll 返回后的 dialogs.get 发现，
     * 因此这里取协议允许的最小值 1 秒，把群消息延迟压到 1 秒量级（约 2 req/s，远低于网关 6 req/s）。
     */
    private const val POLL_TIMEOUT_SECONDS = 1

    private const val BASE_BACKOFF_MS = 2_000L
    private const val MAX_BACKOFF_MS = 15_000L

    /** 轮询返回后做会话增量的最小间隔（略小于一轮挂起时间，保证每次 poll 返回都能补一次）。 */
    private const val SWEEP_MIN_INTERVAL_MS = 800L

    /** 前台恢复 / 网络恢复触发的补拉最小间隔，防止频繁 onResume 造成重复请求。 */
    private const val WAKE_SWEEP_INTERVAL_MS = 3_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var lastSweepAt = 0L
    private val sweepLock = Mutex()

    /** 唤醒信号：只用来打断退避等待，保证同一时刻最多挂起一个。 */
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)

    /** 退避时间可被 wake() 重置，避免唤醒后仍按 15 秒级间隔重连。 */
    @Volatile
    private var backoffMs = BASE_BACKOFF_MS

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

    /**
     * 回到前台 / 网络切换 / 休眠唤醒后调用：重置退避、打断等待，并立刻补一次增量同步。
     * 可重复调用，内部合并并发补拉。
     */
    fun wake() {
        backoffMs = BASE_BACKOFF_MS
        if (!Session.isLoggedIn) return
        if (job?.isActive != true) {
            start()
            return
        }
        wakeSignal.trySend(Unit)
        scope.launch {
            runCatching { sweep(WAKE_SWEEP_INTERVAL_MS) }
        }
    }

    private suspend fun loop() {
        while (currentCoroutineContext().isActive) {
            if (!Session.isLoggedIn) {
                delay(1000)
                continue
            }
            try {
                val pts = Session.pts
                val r = Api.syncPoll(pts, POLL_TIMEOUT_SECONDS)
                backoffMs = BASE_BACKOFF_MS
                SyncBus.connected(true)
                val tooLong = r.optBoolean("too_long", false)
                if (tooLong) {
                    catchUpDifference()
                    // 协议明确：too_long 时把本地 pts 对齐到 server_pts，否则会一直落后。
                    val serverPts = r.optLong("server_pts", r.optLong("pts", 0))
                    if (serverPts > Session.pts) Session.savePts(serverPts)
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
                    sweep(SWEEP_MIN_INTERVAL_MS)
                }
                delay(if (r.optBoolean("has_more", false)) 100 else 50)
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
                    else -> null
                }
                if (wait != null) {
                    // 限流必须老实等待，不能被唤醒打断，否则会持续 429。
                    delay(wait.coerceAtLeast(2L) * 1000)
                    backoffMs = BASE_BACKOFF_MS
                } else if (!pause(backoffMs)) {
                    backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                }
            } catch (_: Exception) {
                SyncBus.connected(false)
                if (!pause(backoffMs)) {
                    backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                }
            }
        }
    }

    /** 可被 [wake] 打断的等待；返回 true 表示是唤醒打断的（此时不再继续加大退避）。 */
    private suspend fun pause(ms: Long): Boolean {
        if (ms <= 0) return false
        val woken = withTimeoutOrNull(ms) { wakeSignal.receive() } != null
        if (woken) wakeSignal.tryReceive()
        return woken
    }

    /**
     * 带 since_ms 的会话增量 + 缺失 seq 补齐，只有确实拉到新消息时才通知界面，
     * 避免 1 秒一轮的轮询把 UI 刷新和 messages.read 打成高频。
     */
    private suspend fun sweep(minIntervalMs: Long) {
        sweepLock.withLock {
            val now = System.currentTimeMillis()
            if (now - lastSweepAt < minIntervalMs) return
            lastSweepAt = now
            try {
                ChatRepo.refreshDialogs(false)
                if (ChatRepo.syncMissingMessages() > 0) {
                    SyncBus.emit(SyncEvent(100, 0, null))
                }
            } catch (e: ApiException) {
                if (e.code == "UNAUTHORIZED") throw e
                // 其它错误（429 等）静默跳过，等下一次长轮询
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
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
        sweep(0)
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
