package com.oldchat.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 红包仓库：发 / 查 / 领三个动作都只能走主服 /v3 加密通道。
 * 发成功后拿服务端返回的 message 直接落库，和普通消息走同一套本地缓存。
 */
object RedPacketRepo {

    private val io = Dispatchers.IO

    /** 发红包；返回（本地已落库的消息，钱包余额，余额未知时为 -1）。 */
    suspend fun send(chatId: Long, title: String, amount: Int, count: Int): Pair<JSONObject, Int> =
        withContext(io) {
            val r = Api.redPacketSend(chatId, title, amount, count)
            val coin = r.optInt("coin_balance", -1)
            val msg = r.optJSONObject("message") ?: JSONObject()
            if (!msg.has("chat_id")) msg.put("chat_id", chatId)
            if (!msg.has("sender_id")) msg.put("sender_id", Session.userId)
            if (!msg.has("type")) msg.put("type", 5)
            if (!msg.has("created_at")) msg.put("created_at", System.currentTimeMillis())
            if (msg.optLong("seq", 0) <= 0) msg.put("seq", r.optLong("seq", 0))
            val seq = msg.optLong("seq", 0)
            if (seq > 0) {
                Db.messagePut(msg)
                Db.dialogPatch(chatId) { d ->
                    d.put("top_seq", seq)
                    d.put("last_preview", messagePreview(msg))
                    d.put("activity_ms", msg.optLong("created_at", System.currentTimeMillis()))
                    d.put("unread", 0)
                    d.put("read_seq", seq)
                }
                SyncBus.emit(SyncEvent(100, chatId, null))
            }
            Pair(msg, coin)
        }

    /** 红包详情：title / creator_name / remaining_count / total_count / total_amount / my_claim_amount / can_claim */
    suspend fun detail(packetId: String): JSONObject = withContext(io) {
        Api.redPacketDetail(packetId)
    }

    /** 领取红包；返回（领到金额，领取后余额，未知时为 -1）。 */
    suspend fun claim(packetId: String): Pair<Int, Int> = withContext(io) {
        val r = Api.redPacketClaim(packetId)
        Pair(r.optInt("amount", 0), r.optInt("balance", -1))
    }
}
