package com.oldchat.tv.data

import com.oldchat.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

data class UpdateInfo(
    val hasUpdate: Boolean,
    val versionCode: Int,
    val versionName: String,
    val changelog: String,
    val fileSize: Long,
    val downloadUrl: String,
    val force: Boolean
)

/**
 * 第三方客户端商店自动更新检查。
 * 文档：GET https://oc.mcl0.cn/clients/api/update?slug={slug}&current_code={versionCode}
 * 公开接口，无需登录 token；结果缓存 6 小时，避免每次启动都请求。
 */
object UpdateChecker {

    private const val CACHE_JSON = "client_update_json"
    private const val CACHE_AT = "client_update_at"
    private const val PROMPT_CODE = "client_update_prompt_code"
    private const val FRESH_MS = 6 * 60 * 60 * 1000L

    suspend fun check(force: Boolean = false): UpdateInfo? = withContext(Dispatchers.IO) {
        val cachedAt = Db.kvGetLong(CACHE_AT, 0)
        if (!force && cachedAt > 0 && System.currentTimeMillis() - cachedAt < FRESH_MS) {
            return@withContext parse(Db.kvGet(CACHE_JSON))
        }
        val url = "https://oc.mcl0.cn/clients/api/update" +
            "?slug=oldchattv&current_code=${BuildConfig.VERSION_CODE}"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()
        Api.client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw ApiException("HTTP_${resp.code}", "检查更新失败（HTTP ${resp.code}）")
            }
            val text = resp.body?.string().orEmpty()
            val info = parse(text)
            if (info != null) {
                Db.kvPut(CACHE_JSON, text)
                Db.kvPutLong(CACHE_AT, System.currentTimeMillis())
            }
            return@withContext info
        }
    }

    fun parse(text: String?): UpdateInfo? {
        if (text.isNullOrBlank()) return null
        return try {
            val root = JSONObject(text)
            if (!root.optBoolean("ok", true)) return null
            val latest = root.optJSONObject("latest")
            val code = latest?.optInt("version_code", 0) ?: 0
            val name = latest?.optString("version_name").orEmpty()
            val download = latest?.optString("download_url").orEmpty()
                .ifBlank { latest?.optString("direct_url").orEmpty() }
            UpdateInfo(
                hasUpdate = root.optBoolean("has_update", false),
                versionCode = code,
                versionName = name,
                changelog = latest?.optString("changelog").orEmpty(),
                fileSize = latest?.optLong("file_size", 0) ?: 0,
                downloadUrl = download,
                force = latest?.optBoolean("force", false) == true ||
                    latest?.optBoolean("force_update", false) == true
            )
        } catch (_: Exception) {
            null
        }
    }

    /** 自动检查时同一个版本只弹一次；用户手动检查不受限制。 */
    fun shouldPrompt(info: UpdateInfo): Boolean =
        info.hasUpdate && Db.kvGetLong(PROMPT_CODE, 0) < info.versionCode.toLong()

    fun markPrompted(info: UpdateInfo) {
        Db.kvPutLong(PROMPT_CODE, info.versionCode.toLong())
    }
}
