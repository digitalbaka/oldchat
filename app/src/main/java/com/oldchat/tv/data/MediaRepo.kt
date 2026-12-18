package com.oldchat.tv.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * 媒体缓存：按 (media_id, kind) 永久落盘复用。
 * - 列表/头像/朋友圈一律 thumb，点开大图才 orig；
 * - 同屏未命中合并成一次 media.getUrls（单批 ≤ 20）；
 * - 同一 key 的并发请求复用同一个 Deferred；
 * - 本地磁盘上限约 100MB，超出按 LRU 清理。
 */
object MediaRepo {

    private const val MAX_BYTES = 95L * 1024 * 1024
    private const val TRIM_TO = 78L * 1024 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var appContext: Context
    private lateinit var mediaDir: File
    private val lock = Any()
    private val inflight = HashMap<String, Deferred<File?>>()
    private val pending = ArrayList<Pending>()
    private var flushScheduled = false
    private val failures = HashMap<String, String>()

    private data class Pending(
        val chatId: Long,
        val mediaId: Long,
        val kind: String,
        val deferred: CompletableDeferred<JSONObject?>
    )

    fun init(context: Context) {
        appContext = context.applicationContext
        mediaDir = File(context.filesDir, "media")
        mediaDir.mkdirs()
        scope.launch {
            cleanupTemp()
            trimIfNeeded()
        }
    }

    /** Coil/图片组件调用：命中本地缓存直接返回，不再请求服务器。 */
    suspend fun file(chatId: Long, mediaId: Long, kind: String): File? {
        if (mediaId <= 0) return null
        cached(mediaId, kind)?.let { return it }
        negativeCode(mediaId, kind)?.let { code ->
            noteFailure(mediaId, kind, code)
            return null
        }
        val key = "$mediaId:$kind"
        val d = synchronized(lock) {
            inflight[key] ?: scope.async { fetch(chatId, mediaId, kind) }.also { deferred ->
                inflight[key] = deferred
                scope.launch {
                    try {
                        deferred.await()
                    } finally {
                        synchronized(lock) {
                            if (inflight[key] === deferred) inflight.remove(key)
                        }
                    }
                }
            }
        }
        return d.await()
    }

    fun cachedOrNull(mediaId: Long, kind: String): File? = cached(mediaId, kind)

    fun totalBytes(): Long = Db.mediaTotalSize()

    fun totalText(): String {
        val bytes = totalBytes()
        return when {
            bytes >= 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
            bytes >= 1024 -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }

    fun clearAll() {
        runCatching { mediaDir.listFiles()?.forEach { it.delete() } }
        Db.mediaClear()
        synchronized(lock) { failures.clear() }
    }

    /** 最近一次获取该媒体失败的原因（media.getUrls 的错误码或 DOWNLOAD_FAILED），用于给用户明确提示。 */
    fun lastError(mediaId: Long, kind: String): String? = synchronized(lock) { failures["$mediaId:$kind"] }

    private fun noteFailure(mediaId: Long, kind: String, code: String) {
        synchronized(lock) { failures["$mediaId:$kind"] = code }
    }

    private fun clearFailure(mediaId: Long, kind: String) {
        synchronized(lock) { failures.remove("$mediaId:$kind") }
    }

    /**
     * 把 orig 文件另存到应用专属下载目录（外部存储优先，无需额外权限），供文件消息「下载」使用。
     * 文件名沿用消息里的原始文件名，缺后缀时按文件头补齐；同名同大小直接复用，避免重复落盘。
     */
    suspend fun export(chatId: Long, mediaId: Long, fileName: String): File? = withContext(Dispatchers.IO) {
        if (mediaId <= 0) return@withContext null
        val source = file(chatId, mediaId, "orig") ?: return@withContext null
        val dir = exportDir() ?: return@withContext null
        val target = uniqueTarget(dir, safeFileName(fileName, source, mediaId), source.length())
        val ok = runCatching {
            if (source.absolutePath != target.absolutePath) source.copyTo(target, overwrite = true)
        }.isSuccess
        if (!ok) return@withContext null
        target.takeIf { it.isFile && it.length() > 0 }
    }

    private fun exportDir(): File? {
        val candidates = ArrayList<File>()
        runCatching { appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) }.getOrNull()?.let { candidates.add(it) }
        candidates.add(File(appContext.filesDir, "downloads"))
        for (dir in candidates) {
            if (dir.isDirectory || dir.mkdirs()) return dir
        }
        return null
    }

    private fun safeFileName(raw: String, source: File, mediaId: Long): String {
        var name = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        name = name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), "_").trim()
        if (name.isBlank() || name == "." || name == "..") name = "file_$mediaId"
        val dot = name.lastIndexOf('.')
        var base = if (dot > 0) name.substring(0, dot) else name
        var ext = if (dot > 0) name.substring(dot + 1) else ""
        if (ext.isEmpty() || ext.length > 8 || !ext.all { it.isLetterOrDigit() }) {
            ext = when (MediaTypes.kindOfFile(source)) {
                MediaKind.VIDEO -> "mp4"
                MediaKind.AUDIO -> "mp3"
                MediaKind.IMAGE -> "jpg"
                MediaKind.OTHER -> "bin"
            }
        }
        if (base.length > 60) base = base.take(60)
        return "$base.$ext"
    }

    private fun uniqueTarget(dir: File, name: String, size: Long): File {
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var target = File(dir, name)
        var index = 1
        while (target.exists() && target.length() != size && index < 100) {
            target = File(dir, "$base ($index)$ext")
            index++
        }
        return target
    }

    private fun cached(mediaId: Long, kind: String): File? {
        val row = Db.mediaGet(mediaId, kind) ?: return null
        if (row.state != 0) return null
        val f = File(row.path)
        if (f.isFile && f.length() > 0) {
            Db.mediaTouch(mediaId, kind)
            return f
        }
        Db.mediaRemove(mediaId, kind)
        return null
    }

    /**
     * 命中负缓存（FILE_EXPIRED / MEDIA_NOT_FOUND / PERMISSION_DENIED）时不再重复请求 media.getUrls，
     * 避免反复点击把网关 60 秒内的两次配额耗尽；超过 10 分钟允许重试，兼顾「刚入群后重新打开」的场景。
     */
    private fun negativeCode(mediaId: Long, kind: String): String? {
        val row = Db.mediaGet(mediaId, kind) ?: return null
        if (row.state == 0) return null
        if (System.currentTimeMillis() - row.lastUsed > 10 * 60 * 1000L) return null
        return synchronized(lock) { failures["$mediaId:$kind"] } ?: "MEDIA_UNAVAILABLE"
    }

    private suspend fun fetch(chatId: Long, mediaId: Long, kind: String): File? {
        val item = awaitUrl(chatId, mediaId, kind) ?: return null
        val url = item.optString("url")
        val fallback = item.optString("fallback_url")
        val tmp = File(mediaDir, ".tmp_${System.nanoTime()}")
        var ok = tryDownload(url, tmp)
        if (!ok && fallback.isNotBlank()) ok = tryDownload(fallback, tmp)
        if (!ok || tmp.length() <= 0) {
            tmp.delete()
            noteFailure(mediaId, kind, "DOWNLOAD_FAILED")
            return null
        }
        val target = File(mediaDir, "${mediaId}_${kind}")
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        Db.mediaPut(mediaId, kind, target.absolutePath, target.length(), 0)
        clearFailure(mediaId, kind)
        trimIfNeeded()
        return target
    }

    /** 服务端在本地存储模式下可能返回 `/v3/media/download?...` 这类相对地址，这里统一补全主机。 */
    private fun absoluteUrl(raw: String): String {
        val url = raw.trim()
        return when {
            url.isEmpty() -> ""
            url.startsWith("http://") || url.startsWith("https://") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> Api.WEB_BASE + url
            else -> Api.WEB_BASE + "/" + url
        }
    }

    private fun tryDownload(rawUrl: String, target: File): Boolean {
        val url = absoluteUrl(rawUrl)
        if (url.isBlank()) return false
        return try {
            okhttpDownload(url, target)
        } catch (_: Exception) {
            if (url.startsWith("https://")) {
                try {
                    okhttpDownload("http://" + url.removePrefix("https://"), target)
                } catch (_: Exception) {
                    false
                }
            } else {
                false
            }
        }
    }

    private fun okhttpDownload(url: String, target: File): Boolean {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "OldChatTV/0.1")
            .build()
        Api.ioClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return false
            val body = resp.body ?: return false
            target.outputStream().use { out ->
                body.byteStream().use { input -> input.copyTo(out, 64 * 1024) }
            }
            return target.length() > 0
        }
    }

    private suspend fun awaitUrl(chatId: Long, mediaId: Long, kind: String): JSONObject? {
        val deferred = CompletableDeferred<JSONObject?>()
        synchronized(lock) {
            pending.add(Pending(chatId, mediaId, kind, deferred))
            if (!flushScheduled) {
                flushScheduled = true
                scope.launch {
                    delay(70)
                    flush()
                }
            }
        }
        return deferred.await()
    }

    private suspend fun flush() {
        val batch = synchronized(lock) {
            val copy = pending.toList()
            pending.clear()
            flushScheduled = false
            copy
        }
        if (batch.isEmpty()) return
        for ((chatId, items) in batch.groupBy { it.chatId }) {
            for (chunk in items.chunked(20)) {
                try {
                    val r = Api.mediaGetUrls(chatId, chunk.map { it.mediaId to it.kind })
                    val urls = r.optJSONArray("urls")
                    for (p in chunk) {
                        var hit: JSONObject? = null
                        if (urls != null) {
                            for (i in 0 until urls.length()) {
                                val o = urls.optJSONObject(i) ?: continue
                                if (o.optLong("media_id", 0) == p.mediaId && o.optString("kind") == p.kind) {
                                    hit = o
                                    break
                                }
                            }
                        }
                        if (hit == null || hit.has("err")) {
                            val err = hit?.optString("err").orEmpty().ifBlank { "NO_URL" }
                            if (err == "FILE_EXPIRED" || err == "MEDIA_NOT_FOUND" || err == "PERMISSION_DENIED") {
                                Db.mediaNegative(p.mediaId, p.kind)
                            }
                            noteFailure(p.mediaId, p.kind, err)
                            p.deferred.complete(null)
                        } else {
                            p.deferred.complete(hit)
                        }
                    }
                } catch (e: Exception) {
                    val code = (e as? ApiException)?.code ?: "NETWORK"
                    chunk.forEach {
                        noteFailure(it.mediaId, it.kind, code)
                        it.deferred.complete(null)
                    }
                }
            }
        }
    }

    private fun trimIfNeeded() {
        var total = Db.mediaTotalSize()
        if (total <= MAX_BYTES) return
        for (row in Db.mediaRows()) {
            if (total <= TRIM_TO) break
            runCatching { if (row.path.isNotBlank()) File(row.path).delete() }
            Db.mediaRemove(row.mediaId, row.kind)
            total -= row.size
        }
    }

    private fun cleanupTemp() {
        runCatching {
            mediaDir.listFiles()?.filter { it.name.startsWith(".tmp_") }?.forEach { it.delete() }
        }
    }

    /** 上传成功后顺手写本地缓存，避免刚发完又从服务器下载自己的图。 */
    suspend fun storeUploaded(source: File, mediaId: Long) = withContext(Dispatchers.IO) {
        if (mediaId <= 0 || !source.isFile) return@withContext
        val target = File(mediaDir, "${mediaId}_orig")
        runCatching { source.copyTo(target, overwrite = true) }
        if (target.isFile) Db.mediaPut(mediaId, "orig", target.absolutePath, target.length(), 0)
        runCatching { makeThumb(source, mediaId) }
        trimIfNeeded()
    }

    private fun makeThumb(source: File, mediaId: Long) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return
        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (w / (sample * 2) >= 320 && h / (sample * 2) >= 320) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeFile(source.absolutePath, opts) ?: return
        val scale = min(1f, 320f / max(bmp.width, bmp.height))
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bmp,
                (bmp.width * scale).toInt().coerceAtLeast(1),
                (bmp.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else bmp
        val tf = File(mediaDir, "${mediaId}_thumb")
        FileOutputStream(tf).use { scaled.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        Db.mediaPut(mediaId, "thumb", tf.absolutePath, tf.length(), 0)
        if (scaled !== bmp) scaled.recycle()
        if (!bmp.isRecycled) bmp.recycle()
    }
}
