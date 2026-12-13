package com.oldchat.tv.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
    private lateinit var mediaDir: File
    private val lock = Any()
    private val inflight = HashMap<String, Deferred<File?>>()
    private val pending = ArrayList<Pending>()
    private var flushScheduled = false

    private data class Pending(
        val chatId: Long,
        val mediaId: Long,
        val kind: String,
        val deferred: CompletableDeferred<JSONObject?>
    )

    fun init(context: Context) {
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

    private suspend fun fetch(chatId: Long, mediaId: Long, kind: String): File? {
        val item = awaitUrl(chatId, mediaId, kind) ?: return null
        val url = item.optString("url")
        val fallback = item.optString("fallback_url")
        val tmp = File(mediaDir, ".tmp_${System.nanoTime()}")
        var ok = tryDownload(url, tmp)
        if (!ok && fallback.isNotBlank()) ok = tryDownload(fallback, tmp)
        if (!ok || tmp.length() <= 0) {
            tmp.delete()
            return null
        }
        val target = File(mediaDir, "${mediaId}_${kind}")
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        Db.mediaPut(mediaId, kind, target.absolutePath, target.length(), 0)
        trimIfNeeded()
        return target
    }

    private fun tryDownload(url: String, target: File): Boolean {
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
                            val err = hit?.optString("err").orEmpty()
                            if (err == "FILE_EXPIRED" || err == "MEDIA_NOT_FOUND" || err == "PERMISSION_DENIED") {
                                Db.mediaNegative(p.mediaId, p.kind)
                            }
                            p.deferred.complete(null)
                        } else {
                            p.deferred.complete(hit)
                        }
                    }
                } catch (_: Exception) {
                    chunk.forEach { it.deferred.complete(null) }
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
