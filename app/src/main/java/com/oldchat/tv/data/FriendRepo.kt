package com.oldchat.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 好友列表 / 申请，全部落盘，切 Tab 直接复用。 */
object FriendRepo {

    private val io = Dispatchers.IO

    suspend fun refresh(): List<JSONObject> = withContext(io) {
        val r = Api.friendsList()
        Db.friendPutAll(r.optJSONArray("friends"))
        Db.friendsAll().sortedWith(compareByDescending<JSONObject> { it.optBoolean("is_online", false) }
            .thenBy { it.optJSONObject("user")?.displayName() ?: "" })
    }

    suspend fun cached(): List<JSONObject> = withContext(io) {
        Db.friendsAll().sortedWith(compareByDescending<JSONObject> { it.optBoolean("is_online", false) }
            .thenBy { it.optJSONObject("user")?.displayName() ?: "" })
    }

    suspend fun refreshRequests(): List<JSONObject> = withContext(io) {
        val r = Api.friendsRequests()
        Db.requestPutAll(r.optJSONArray("requests"))
        Db.requestsAll()
    }

    suspend fun cachedRequests(): List<JSONObject> = withContext(io) { Db.requestsAll() }

    suspend fun sendRequest(userId: Long): Long = withContext(io) {
        Api.friendsRequest(userId).optLong("request_id", 0)
    }

    suspend fun respond(requestId: Long, accept: Boolean): Long = withContext(io) {
        val r = Api.friendsRespond(requestId, accept)
        Db.requestDelete(requestId)
        if (accept) {
            r.optLong("chat_id", 0).takeIf { it > 0 }?.let { chatId ->
                Db.dialogPatch(chatId) { }
            }
            runCatching { refresh() }
            runCatching { ChatRepo.refreshDialogs(false) }
            SyncBus.emit(SyncEvent(8, 0, null))
        }
        r.optLong("chat_id", 0)
    }

    suspend fun remark(userId: Long, remark: String) = withContext(io) {
        Api.friendsRemark(userId, remark)
        Db.friendSetRemark(userId, remark)
        SyncBus.emit(SyncEvent(8, 0, null))
    }
}
