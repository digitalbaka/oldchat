package com.oldchat.tv.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地持久化缓存（SQLite）。
 * 会话 / 消息 / 用户资料 / 群成员 / 朋友圈 / 媒体索引全部落盘，冷启动直接复用。
 */
object Db {

    private const val DB_NAME = "oldchat.db"
    private const val DB_VERSION = 1

    private var helper: Helper? = null

    fun init(context: Context) {
        if (helper != null) return
        synchronized(this) {
            if (helper == null) helper = Helper(context.applicationContext)
        }
    }

    private val db: SQLiteDatabase get() = helper!!.writableDatabase

    private class Helper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS kv (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS users (user_id INTEGER PRIMARY KEY, json TEXT NOT NULL, profile_ver INTEGER DEFAULT 0)")
            db.execSQL("CREATE TABLE IF NOT EXISTS dialogs (chat_id INTEGER PRIMARY KEY, json TEXT NOT NULL, local_max_seq INTEGER DEFAULT 0, activity_ms INTEGER DEFAULT 0)")
            db.execSQL("CREATE TABLE IF NOT EXISTS messages (chat_id INTEGER NOT NULL, seq INTEGER NOT NULL, json TEXT NOT NULL, created_at INTEGER DEFAULT 0, type INTEGER DEFAULT 1, deleted INTEGER DEFAULT 0, PRIMARY KEY(chat_id, seq))")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_messages_chat_seq ON messages(chat_id, seq)")
            db.execSQL("CREATE TABLE IF NOT EXISTS friends (user_id INTEGER PRIMARY KEY, chat_id INTEGER DEFAULT 0, remark TEXT DEFAULT '', online INTEGER DEFAULT 0, json TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS friend_requests (request_id INTEGER PRIMARY KEY, status INTEGER DEFAULT 0, created_at INTEGER DEFAULT 0, json TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS group_members (chat_id INTEGER NOT NULL, user_id INTEGER NOT NULL, member_ver INTEGER DEFAULT 0, left_flag INTEGER DEFAULT 0, json TEXT NOT NULL, PRIMARY KEY(chat_id, user_id))")
            db.execSQL("CREATE TABLE IF NOT EXISTS moments (moment_id INTEGER PRIMARY KEY, created_at INTEGER DEFAULT 0, json TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS moment_feed (scope TEXT NOT NULL, moment_id INTEGER NOT NULL, idx INTEGER DEFAULT 0, PRIMARY KEY(scope, moment_id))")
            db.execSQL("CREATE TABLE IF NOT EXISTS media (media_id INTEGER NOT NULL, kind TEXT NOT NULL, path TEXT NOT NULL, size INTEGER DEFAULT 0, state INTEGER DEFAULT 0, last_used INTEGER DEFAULT 0, PRIMARY KEY(media_id, kind))")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    // ---------------- kv ----------------

    fun kvGet(key: String): String? {
        db.rawQuery("SELECT value FROM kv WHERE key=?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return null
    }

    fun kvPut(key: String, value: String) {
        val cv = ContentValues().apply {
            put("key", key)
            put("value", value)
        }
        db.insertWithOnConflict("kv", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun kvGetLong(key: String, def: Long = 0L): Long = kvGet(key)?.toLongOrNull() ?: def

    fun kvPutLong(key: String, value: Long) = kvPut(key, value.toString())

    fun kvRemove(key: String) {
        db.delete("kv", "key=?", arrayOf(key))
    }

    // ---------------- users ----------------

    fun userPut(o: JSONObject?) {
        if (o == null) return
        userPutInternal(db, o)
    }

    fun userPutAll(arr: JSONArray?) {
        if (arr == null || arr.length() == 0) return
        val d = db
        d.beginTransaction()
        try {
            for (i in 0 until arr.length()) userPutInternal(d, arr.optJSONObject(i) ?: continue)
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    private fun userPutInternal(d: SQLiteDatabase, o: JSONObject) {
        val id = o.optLong("user_id", 0)
        if (id <= 0) return
        val cv = ContentValues().apply {
            put("user_id", id)
            put("json", o.toString())
            put("profile_ver", o.optLong("profile_ver", 0))
        }
        d.insertWithOnConflict("users", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun userGet(userId: Long): JSONObject? {
        db.rawQuery("SELECT json FROM users WHERE user_id=?", arrayOf(userId.toString())).use { c ->
            if (c.moveToFirst()) return runCatching { JSONObject(c.getString(0)) }.getOrNull()
        }
        return null
    }

    fun usersGet(ids: Collection<Long>): Map<Long, JSONObject> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<Long, JSONObject>()
        ids.distinct().chunked(400).forEach { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            db.rawQuery("SELECT json FROM users WHERE user_id IN ($placeholders)", chunk.map { it.toString() }.toTypedArray()).use { c ->
                while (c.moveToNext()) {
                    runCatching { JSONObject(c.getString(0)) }.getOrNull()?.let { out[it.optLong("user_id", 0)] = it }
                }
            }
        }
        return out
    }

    fun usersAll(): List<JSONObject> {
        val list = ArrayList<JSONObject>()
        db.rawQuery("SELECT json FROM users", null).use { c ->
            while (c.moveToNext()) runCatching { JSONObject(c.getString(0)) }.getOrNull()?.let { list.add(it) }
        }
        return list
    }

    /** messages.getHistory / users.get 的 known 版本表，控制体积只带最近 800 个。 */
    fun knownVers(limit: Int = 800): JSONObject {
        val o = JSONObject()
        db.rawQuery("SELECT user_id, profile_ver FROM users WHERE profile_ver>0 ORDER BY rowid DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) o.put(c.getLong(0).toString(), c.getLong(1))
        }
        return o
    }

    // ---------------- dialogs ----------------

    fun dialogPut(o: JSONObject?) {
        if (o == null) return
        dialogPutInternal(db, o)
    }

    fun dialogPutAll(arr: JSONArray?) {
        if (arr == null || arr.length() == 0) return
        val d = db
        d.beginTransaction()
        try {
            for (i in 0 until arr.length()) dialogPutInternal(d, arr.optJSONObject(i) ?: continue)
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    private fun dialogPutInternal(d: SQLiteDatabase, o: JSONObject) {
        val chatId = o.optLong("chat_id", 0)
        if (chatId <= 0) return
        val localMax = d.rawQuery("SELECT local_max_seq FROM dialogs WHERE chat_id=?", arrayOf(chatId.toString())).use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        }
        val cv = ContentValues().apply {
            put("chat_id", chatId)
            put("json", o.toString())
            put("local_max_seq", localMax)
            put("activity_ms", o.optLong("activity_ms", 0))
        }
        d.insertWithOnConflict("dialogs", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun dialogsAll(): List<JSONObject> {
        val list = ArrayList<JSONObject>()
        db.rawQuery("SELECT json FROM dialogs ORDER BY activity_ms DESC", null).use { c ->
            while (c.moveToNext()) runCatching { JSONObject(c.getString(0)) }.getOrNull()?.let { list.add(it) }
        }
        return list
    }

    fun dialogGet(chatId: Long): JSONObject? {
        db.rawQuery("SELECT json FROM dialogs WHERE chat_id=?", arrayOf(chatId.toString())).use { c ->
            if (c.moveToFirst()) return runCatching { JSONObject(c.getString(0)) }.getOrNull()
        }
        return null
    }

    fun dialogLocalMaxSeq(chatId: Long): Long {
        db.rawQuery("SELECT local_max_seq FROM dialogs WHERE chat_id=?", arrayOf(chatId.toString())).use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }
        return 0L
    }

    fun dialogPatch(chatId: Long, block: (JSONObject) -> Unit) {
        val o = dialogGet(chatId) ?: return
        block(o)
        dialogPut(o)
    }

    fun dialogDelete(chatId: Long) {
        db.delete("dialogs", "chat_id=?", arrayOf(chatId.toString()))
    }

    // ---------------- messages ----------------

    fun messagePut(o: JSONObject?) {
        if (o == null) return
        val d = db
        val chatId = o.optLong("chat_id", 0)
        val seq = o.optLong("seq", 0)
        if (chatId <= 0 || seq <= 0) return
        val cv = ContentValues().apply {
            put("chat_id", chatId)
            put("seq", seq)
            put("json", o.toString())
            put("created_at", o.optLong("created_at", 0))
            put("type", o.optInt("type", 1))
            put("deleted", if (o.optBoolean("deleted", false)) 1 else 0)
        }
        d.insertWithOnConflict("messages", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        d.execSQL("UPDATE dialogs SET local_max_seq=MAX(local_max_seq, ?) WHERE chat_id=?", arrayOf(seq, chatId))
    }

    fun messageGet(chatId: Long, seq: Long): JSONObject? {
        db.rawQuery("SELECT json FROM messages WHERE chat_id=? AND seq=?", arrayOf(chatId.toString(), seq.toString())).use { c ->
            if (c.moveToFirst()) return runCatching { JSONObject(c.getString(0)) }.getOrNull()
        }
        return null
    }

    fun messages(chatId: Long, limit: Int = 60, beforeSeq: Long = Long.MAX_VALUE): List<JSONObject> {
        val list = ArrayList<JSONObject>()
        db.rawQuery(
            "SELECT json FROM messages WHERE chat_id=? AND seq<? ORDER BY seq DESC LIMIT ?",
            arrayOf(chatId.toString(), beforeSeq.toString(), limit.toString())
        ).use { c ->
            while (c.moveToNext()) runCatching { JSONObject(c.getString(0)) }.getOrNull()?.let { list.add(it) }
        }
        list.reverse()
        return list
    }

    fun messagesAfter(chatId: Long, seq: Long, limit: Int = 100): List<JSONObject> {
        val list = ArrayList<JSONObject>()
        db.rawQuery(
            "SELECT json FROM messages WHERE chat_id=? AND seq>? ORDER BY seq ASC LIMIT ?",
            arrayOf(chatId.toString(), seq.toString(), limit.toString())
        ).use { c ->
            while (c.moveToNext()) runCatching { JSONObject(c.getString(0)) }.getOrNull()?.let { list.add(it) }
        }
        return list
    }

    fun messageMaxSeq(chatId: Long): Long {
        db.rawQuery("SELECT MAX(seq) FROM messages WHERE chat_id=?", arrayOf(chatId.toString())).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
        }
        return 0L
    }

    fun messageMinSeq(chatId: Long): Long {
        db.rawQuery("SELECT MIN(seq) FROM messages WHERE chat_id=?", arrayOf(chatId.toString())).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
        }
        return 0L
    }

    fun messageCount(chatId: Long): Int {
        db.rawQuery("SELECT COUNT(*) FROM messages WHERE chat_id=?", arrayOf(chatId.toString())).use { c ->
            if (c.moveToFirst()) return c.getInt(0)
        }
        return 0
    }

    fun messagePatch(chatId: Long, seq: Long, block: (JSONObject) -> Unit): JSONObject? {
        val o = messageGet(chatId, seq) ?: return null
        block(o)
        messagePut(o)
        return o
    }

    fun chatRemove(chatId: Long) {
        val d = db
        d.beginTransaction()
        try {
            d.delete("messages", "chat_id=?", arrayOf(chatId.toString()))
            d.delete("dialogs", "chat_id=?", arrayOf(chatId.toString()))
            d.delete("group_members", "chat_id=?", arrayOf(chatId.toString()))
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    // ---------------- friends ----------------

    fun friendPut(o: JSONObject?) {
        if (o == null) return
        val user = o.optJSONObject("user") ?: return
        userPut(user)
        val cv = ContentValues().apply {
            put("user_id", user.optLong("user_id", 0))
            put("chat_id", o.optLong("chat_id", 0))
            put("remark", o.optString("remark", ""))
            put("online", if (o.optBoolean("is_online", false)) 1 else 0)
            put("json", o.toString())
        }
        db.insertWithOnConflict("friends", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun friendPutAll(arr: JSONArray?) {
        if (arr == null) return
        val d = db
        d.beginTransaction()
        try {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val user = o.optJSONObject("user") ?: continue
                userPutInternal(d, user)
                val cv = ContentValues().apply {
                    put("user_id", user.optLong("user_id", 0))
                    put("chat_id", o.optLong("chat_id", 0))
                    put("remark", o.optString("remark", ""))
                    put("online", if (o.optBoolean("is_online", false)) 1 else 0)
                    put("json", o.toString())
                }
                d.insertWithOnConflict("friends", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun friendsAll(): List<JSONObject> {
        val list = ArrayList<JSONObject>()
        db.rawQuery("SELECT json FROM friends", null).use { c ->
            while (c.moveToNext()) runCatching { JSONObject(c.getString(0)) }.getOrNull()?.let { list.add(it) }
        }
        return list
    }

    fun friendGet(userId: Long): JSONObject? {
        db.rawQuery("SELECT json FROM friends WHERE user_id=?", arrayOf(userId.toString())).use { c ->
            if (c.moveToFirst()) return runCatching { JSONObject(c.getString(0)) }.getOrNull()
        }
        return null
    }

    fun friendChatId(userId: Long): Long {
        db.rawQuery("SELECT chat_id FROM friends WHERE user_id=?", arrayOf(userId.toString())).use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }
        return 0L
    }

    fun friendSetRemark(userId: Long, remark: String) {
        val o = friendGet(userId) ?: return
        o.put("remark", remark)
        friendPut(o)
    }

    // ---------------- friend requests ----------------

    fun requestPut(o: JSONObject?) {
        if (o == null) return
        val id = o.optLong("id", 0)
        if (id <= 0) return
        val cv = ContentValues().apply {
            put("request_id", id)
            put("status", o.optInt("status", 0))
            put("created_at", o.optLong("created_at", 0))
            put("json", o.toString())
        }
        db.insertWithOnConflict("friend_requests", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun requestPutAll(arr: JSONArray?) {
        if (arr == null) return
        val d = db
        d.beginTransaction()
        try {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                o.optJSONObject("from_user")?.let { userPutInternal(d, it) }
                val id = o.optLong("id", 0)
                if (id <= 0) continue
                val cv = ContentValues().apply {
                    put("request_id", id)
                    put("status", o.optInt("status", 0))
                    put("created_at", o.optLong("created_at", 0))
                    put("json", o.toString())
                }
                d.insertWithOnConflict("friend_requests", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun requestsAll(): List<JSONObject> {
        val list = ArrayList<JSONObject>()
        db.rawQuery("SELECT json FROM friend_requests ORDER BY created_at DESC", null).use { c ->
            while (c.moveToNext()) runCatching { JSONObject(c.getString(0)) }.getOrNull()?.let { list.add(it) }
        }
        return list
    }

    fun requestDelete(id: Long) {
        db.delete("friend_requests", "request_id=?", arrayOf(id.toString()))
    }

    // ---------------- group members ----------------

    fun membersPutAll(chatId: Long, arr: JSONArray?) {
        if (arr == null || arr.length() == 0) return
        val d = db
        d.beginTransaction()
        try {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val uid = o.optLong("user_id", 0)
                if (uid <= 0) continue
                val cv = ContentValues().apply {
                    put("chat_id", chatId)
                    put("user_id", uid)
                    put("member_ver", o.optLong("member_ver", 0))
                    put("left_flag", if (o.optBoolean("left", false)) 1 else 0)
                    put("json", o.toString())
                }
                d.insertWithOnConflict("group_members", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun membersAll(chatId: Long): List<JSONObject> {
        val list = ArrayList<JSONObject>()
        db.rawQuery("SELECT json FROM group_members WHERE chat_id=? AND left_flag=0", arrayOf(chatId.toString())).use { c ->
            while (c.moveToNext()) runCatching { JSONObject(c.getString(0)) }.getOrNull()?.let { list.add(it) }
        }
        return list
    }

    fun memberCount(chatId: Long): Int {
        db.rawQuery("SELECT COUNT(*) FROM group_members WHERE chat_id=? AND left_flag=0", arrayOf(chatId.toString())).use { c ->
            if (c.moveToFirst()) return c.getInt(0)
        }
        return 0
    }

    // ---------------- moments ----------------

    fun momentPut(o: JSONObject?) {
        if (o == null) return
        momentPutInternal(db, o)
    }

    fun momentPutAll(arr: JSONArray?) {
        if (arr == null || arr.length() == 0) return
        val d = db
        d.beginTransaction()
        try {
            for (i in 0 until arr.length()) momentPutInternal(d, arr.optJSONObject(i) ?: continue)
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    private fun momentPutInternal(d: SQLiteDatabase, o: JSONObject) {
        val id = o.optLong("id", 0)
        if (id <= 0) return
        val cv = ContentValues().apply {
            put("moment_id", id)
            put("created_at", o.optLong("created_at", 0))
            put("json", o.toString())
        }
        d.insertWithOnConflict("moments", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun momentGet(id: Long): JSONObject? {
        db.rawQuery("SELECT json FROM moments WHERE moment_id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) return runCatching { JSONObject(c.getString(0)) }.getOrNull()
        }
        return null
    }

    fun momentsByIds(ids: List<Long>): List<JSONObject> {
        if (ids.isEmpty()) return emptyList()
        val map = HashMap<Long, JSONObject>()
        ids.chunked(400).forEach { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            db.rawQuery("SELECT json FROM moments WHERE moment_id IN ($placeholders)", chunk.map { it.toString() }.toTypedArray()).use { c ->
                while (c.moveToNext()) runCatching { JSONObject(c.getString(0)) }.getOrNull()?.let { map[it.optLong("id", 0)] = it }
            }
        }
        return ids.mapNotNull { map[it] }
    }

    fun momentPatch(id: Long, block: (JSONObject) -> Unit): JSONObject? {
        val o = momentGet(id) ?: return null
        block(o)
        momentPut(o)
        return o
    }

    fun momentDelete(id: Long) {
        val d = db
        d.beginTransaction()
        try {
            d.delete("moments", "moment_id=?", arrayOf(id.toString()))
            d.delete("moment_feed", "moment_id=?", arrayOf(id.toString()))
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun feedIds(scope: String): List<Long> {
        val list = ArrayList<Long>()
        db.rawQuery("SELECT moment_id FROM moment_feed WHERE scope=? ORDER BY idx ASC", arrayOf(scope)).use { c ->
            while (c.moveToNext()) list.add(c.getLong(0))
        }
        return list
    }

    fun feedReplace(scope: String, ids: List<Long>) {
        val d = db
        d.beginTransaction()
        try {
            d.delete("moment_feed", "scope=?", arrayOf(scope))
            ids.forEachIndexed { index, id ->
                val cv = ContentValues().apply {
                    put("scope", scope)
                    put("moment_id", id)
                    put("idx", index)
                }
                d.insertWithOnConflict("moment_feed", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun feedAppend(scope: String, ids: List<Long>) {
        var idx = feedIds(scope).size
        val d = db
        d.beginTransaction()
        try {
            ids.forEach { id ->
                val cv = ContentValues().apply {
                    put("scope", scope)
                    put("moment_id", id)
                    put("idx", idx++)
                }
                d.insertWithOnConflict("moment_feed", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun feedPrepend(scope: String, id: Long) {
        val ids = feedIds(scope).filter { it != id }
        feedReplace(scope, listOf(id) + ids)
    }

    // ---------------- media ----------------

    data class MediaRow(val mediaId: Long, val kind: String, val path: String, val size: Long, val state: Int, val lastUsed: Long)

    fun mediaGet(mediaId: Long, kind: String): MediaRow? {
        db.rawQuery("SELECT path,size,state,last_used FROM media WHERE media_id=? AND kind=?", arrayOf(mediaId.toString(), kind)).use { c ->
            if (c.moveToFirst()) return MediaRow(mediaId, kind, c.getString(0), c.getLong(1), c.getInt(2), c.getLong(3))
        }
        return null
    }

    fun mediaPut(mediaId: Long, kind: String, path: String, size: Long, state: Int = 0) {
        if (mediaId <= 0) return
        val cv = ContentValues().apply {
            put("media_id", mediaId)
            put("kind", kind)
            put("path", path)
            put("size", size)
            put("state", state)
            put("last_used", System.currentTimeMillis())
        }
        db.insertWithOnConflict("media", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun mediaTouch(mediaId: Long, kind: String) {
        db.execSQL("UPDATE media SET last_used=? WHERE media_id=? AND kind=?", arrayOf(System.currentTimeMillis(), mediaId, kind))
    }

    fun mediaNegative(mediaId: Long, kind: String) {
        mediaPut(mediaId, kind, "", 0, 2)
    }

    fun mediaRemove(mediaId: Long, kind: String) {
        db.delete("media", "media_id=? AND kind=?", arrayOf(mediaId.toString(), kind))
    }

    fun mediaRows(): List<MediaRow> {
        val list = ArrayList<MediaRow>()
        db.rawQuery("SELECT media_id,kind,path,size,state,last_used FROM media ORDER BY last_used ASC", null).use { c ->
            while (c.moveToNext()) {
                list.add(MediaRow(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3), c.getInt(4), c.getLong(5)))
            }
        }
        return list
    }

    fun mediaTotalSize(): Long {
        db.rawQuery("SELECT SUM(size) FROM media", null).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
        }
        return 0L
    }

    fun mediaClear() {
        db.delete("media", null, null)
    }

    // ---------------- wipe ----------------

    fun wipe() {
        val d = db
        d.beginTransaction()
        try {
            listOf("messages", "dialogs", "users", "friends", "friend_requests", "group_members", "moments", "moment_feed", "media", "kv")
                .forEach { d.delete(it, null, null) }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }
}
