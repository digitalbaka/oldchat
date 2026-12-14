package com.oldchat.tv.data

import com.oldchat.tv.App
import com.oldchat.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

data class UpdateInfo(
    val hasUpdate: Boolean,
    val latestCode: Long,
    val latestName: String,
    val changelog: String,
    val downloadUrl: String,
    val fileSize: Long,
    val force: Boolean
)

/**
 * 客户端更新检查：GET https://oc.mcl0.cn/clients/api/update?slug=oldchattv&current_code=<versionCode>
 * 返回 { ok, has_update, latest: { version_code, version_name, changelog, download_url, file_size, force_update } }。
 * 结果缓存 6 小时，启动时最多打一次接口。
 */
object UpdateChecker {

    private const val CACHE_INFO = "update_info"
    private const val CACHE_AT = "update_info_at"
    private const val CACHE_TTL = 6L * 60 * 60 * 1000
    private const val BASE_URL = "https://oc.mcl0.cn/clients/api/update"

    fun cached(): UpdateInfo? {
        val at = Db.kvGetLong(CACHE_AT, 0)
        if (at <= 0 || System.currentTimeMillis() - at > CACHE_TTL) return null
        return parse(Db.kvGet(CACHE_INFO))
    }

    private fun cachedAnyway(): UpdateInfo? = parse(Db.kvGet(CACHE_INFO))

    suspend fun check(force: Boolean = false): UpdateInfo? = withContext(Dispatchers.IO) {
        if (!force) cached()?.let { return@withContext it }
        val url = "$BASE_URL?slug=oldchattv&current_code=${BuildConfig.VERSION_CODE}"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "OldChatTV/${BuildConfig.VERSION_NAME}")
            .get()
            .build()
        try {
            // oc.mcl0.cn 使用 Let's Encrypt 证书链；老电视系统证书库缺少 ISRG Root X1，
            // 这里使用内置根证书的客户端完成握手（仍保留系统 CA 与主机名校验）。
            TlsTrust.client(App.instance).newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext cachedAnyway()
                val text = resp.body?.string().orEmpty()
                val info = parse(text) ?: return@withContext cachedAnyway()
                Db.kvPut(CACHE_INFO, text)
                Db.kvPutLong(CACHE_AT, System.currentTimeMillis())
                info
            }
        } catch (_: Exception) {
            cachedAnyway()
        }
    }

    private fun parse(raw: String?): UpdateInfo? {
        if (raw.isNullOrBlank()) return null
        return try {
            val root = JSONObject(raw)
            val latest = root.optJSONObject("latest") ?: return null
            val latestCode = latest.optLong("version_code", 0)
            val has = root.optBoolean("has_update", false) && latestCode > BuildConfig.VERSION_CODE
            UpdateInfo(
                hasUpdate = has,
                latestCode = latestCode,
                latestName = latest.optString("version_name"),
                changelog = latest.optString("changelog"),
                downloadUrl = latest.optString("download_url")
                    .ifBlank { latest.optString("direct_url") },
                fileSize = latest.optLong("file_size", 0),
                force = latest.optBoolean("force", false) || latest.optBoolean("force_update", false)
            )
        } catch (_: Exception) {
            null
        }
    }
}
