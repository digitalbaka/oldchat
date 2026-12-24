package com.oldchat.tv.data

import org.json.JSONObject

/**
 * 登录态：token / 当前用户全部落盘，冷启动直接复用，绝不重复登录。
 */
object Session {

    fun init() {
        Api.token = Db.kvGet("token").orEmpty()
    }

    var token: String
        get() = Db.kvGet("token").orEmpty()
        set(value) {
            Db.kvPut("token", value)
            Api.token = value
        }

    val isLoggedIn: Boolean get() = token.isNotBlank()

    /** users.me 的完整缓存（含 coins / 签到信息）。 */
    fun meFull(): JSONObject? {
        val raw = Db.kvGet("me_full") ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    fun meUser(): JSONObject? {
        val full = meFull()
        val user = full?.optJSONObject("user")
        if (user != null) return user
        val id = full?.optLong("user_id", 0) ?: 0
        return if (id > 0) Db.userGet(id) else null
    }

    val userId: Long get() = meUser()?.optLong("user_id", 0) ?: 0L
    val nickname: String get() = meUser()?.displayName().orEmpty()

    /** auth.login 成功：写入 token、user、pts，立即持久化。 */
    fun saveLogin(result: JSONObject) {
        val newToken = result.optString("token")
        if (newToken.isNotBlank()) token = newToken
        val user = result.optJSONObject("user")
        if (user != null) {
            Db.userPut(user)
            val full = JSONObject(result.toString())
            Db.kvPut("me_full", full.toString())
        }
        val pts = result.optLong("pts", 0)
        if (pts > 0) Db.kvPutLong("pts", pts)
    }

    /** users.me 成功：缓存完整资料，供“我的”页面秒开。 */
    fun saveMe(result: JSONObject) {
        Db.kvPut("me_full", result.toString())
        result.optJSONObject("user")?.let { Db.userPut(it) }
        val pts = result.optLong("pts", 0)
        if (pts > 0) Db.kvPutLong("pts", pts)
    }

    val pts: Long get() = Db.kvGetLong("pts", 0)

    fun savePts(value: Long) {
        if (value > 0) Db.kvPutLong("pts", value)
    }

    fun clearLocal() {
        Api.token = ""
        ChatBackground.clear()
        Db.wipe()
        MediaRepo.clearAll()
    }
}
