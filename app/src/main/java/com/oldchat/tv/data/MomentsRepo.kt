package com.oldchat.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 朋友圈仓库：先读本地缓存，只有用户主动刷新 / 加载更多才发请求。 */
object MomentsRepo {

    private val io = Dispatchers.IO
    private val hasMore = HashMap<String, Boolean>()
    private val loading = HashSet<String>()

    fun scopePublic() = "public"
    fun scopeFriends() = "friends"
    fun scopeUser(userId: Long) = "user:$userId"

    suspend fun load(scope: String, userId: Long, refresh: Boolean): List<JSONObject> = withContext(io) {
        val cached = Db.feedIds(scope)
        if (!refresh && cached.isNotEmpty()) return@withContext Db.momentsByIds(cached)
        val r = if (scope.startsWith("user:")) {
            Api.momentsUser(userId, 0, 20)
        } else {
            Api.momentsFeed(0, 20, if (scope == scopeFriends()) "friends" else "")
        }
        val arr = r.optJSONArray("moments") ?: JSONArray()
        Db.momentPutAll(arr)
        Db.feedReplace(scope, idsOf(arr))
        hasMore[scope] = r.optBoolean("has_more", false)
        Db.momentsByIds(Db.feedIds(scope))
    }

    suspend fun cached(scope: String): List<JSONObject> = withContext(io) {
        Db.momentsByIds(Db.feedIds(scope))
    }

    suspend fun loadMore(scope: String, userId: Long): Pair<List<JSONObject>, Boolean> = withContext(io) {
        if (loading.contains(scope)) return@withContext Pair(emptyList(), hasMore[scope] ?: false)
        loading.add(scope)
        try {
            val ids = Db.feedIds(scope)
            val lastId = ids.lastOrNull() ?: 0
            if (lastId <= 0) return@withContext Pair(emptyList(), false)
            val r = if (scope.startsWith("user:")) {
                Api.momentsUser(userId, lastId, 20)
            } else {
                Api.momentsFeed(lastId, 20, if (scope == scopeFriends()) "friends" else "")
            }
            val arr = r.optJSONArray("moments") ?: JSONArray()
            Db.momentPutAll(arr)
            val newIds = idsOf(arr)
            Db.feedAppend(scope, newIds)
            hasMore[scope] = r.optBoolean("has_more", false)
            Pair(Db.momentsByIds(newIds), hasMore[scope] ?: false)
        } finally {
            loading.remove(scope)
        }
    }

    fun canLoadMore(scope: String): Boolean = hasMore[scope] ?: true

    fun moment(id: Long): JSONObject? = Db.momentGet(id)

    suspend fun create(body: String, mediaIds: List<Long>, location: String, visibility: Int): JSONObject? =
        withContext(io) {
            val r = Api.momentsCreate(body, mediaIds, location, visibility)
            val moment = r.optJSONObject("moment") ?: return@withContext null
            Db.momentPut(moment)
            val id = moment.optLong("id", 0)
            if (id > 0) {
                if (visibility == 0) Db.feedPrepend(scopePublic(), id)
                if (visibility <= 1) Db.feedPrepend(scopeFriends(), id)
                Db.feedPrepend(scopeUser(Session.userId), id)
            }
            moment
        }

    suspend fun like(momentId: Long): JSONObject? = withContext(io) {
        val r = Api.momentsLike(momentId)
        Db.momentPatch(momentId) {
            it.put("liked", r.optBoolean("liked", false))
            it.put("like_count", r.optLong("like_count", it.optLong("like_count", 0)))
        } ?: Db.momentGet(momentId)
    }

    suspend fun comment(momentId: Long, replyToUserId: Long, body: String): JSONObject? = withContext(io) {
        val r = Api.momentsComment(momentId, replyToUserId, body)
        val comment = r.optJSONObject("comment")
        Db.momentPatch(momentId) { o ->
            if (comment != null) {
                val arr = o.optJSONArray("comments")
                val newArr = JSONArray()
                if (arr != null) for (i in 0 until arr.length()) newArr.put(arr.get(i))
                newArr.put(comment)
                o.put("comments", newArr)
            }
            o.put("comment_count", o.optInt("comment_count", 0) + 1)
        } ?: Db.momentGet(momentId)
    }

    suspend fun delete(momentId: Long) = withContext(io) {
        Api.momentsDelete(momentId)
        Db.momentDelete(momentId)
    }

    private fun idsOf(arr: JSONArray): List<Long> {
        val ids = ArrayList<Long>()
        for (i in 0 until arr.length()) {
            val id = arr.optJSONObject(i)?.optLong("id", 0) ?: 0
            if (id > 0) ids.add(id)
        }
        return ids
    }
}
