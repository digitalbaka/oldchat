package com.oldchat.tv.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.oldchat.tv.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * 自定义聊天背景：电视相册选图或手机扫码上传，统一压到 1080p 以内落盘，
 * 路径写入 kv，聊天页每次打开直接复用，不重复解码大图。
 */
object ChatBackground {

    private const val KEY_PATH = "chat_bg_path"
    private const val MAX_WIDTH = 1920
    private const val MAX_HEIGHT = 1080

    fun current(): File? {
        val path = Db.kvGet(KEY_PATH).orEmpty()
        if (path.isBlank()) return null
        val f = File(path)
        return if (f.isFile && f.length() > 0) f else null
    }

    /** 保存为聊天背景；图片无法解码时返回 null。 */
    suspend fun save(source: File): File? = withContext(Dispatchers.IO) {
        if (!source.isFile || source.length() <= 0) return@withContext null
        val dir = File(App.instance.filesDir, "chatbg").apply { mkdirs() }
        val target = File(dir, "bg.jpg")
        val bmp = runCatching { decodeScaled(source) }.getOrNull() ?: return@withContext null
        val ok = runCatching {
            FileOutputStream(target).use { bmp.compress(Bitmap.CompressFormat.JPEG, 86, it) }
        }.isSuccess
        bmp.recycle()
        if (!ok || !target.isFile || target.length() <= 0) {
            target.delete()
            return@withContext null
        }
        Db.kvPut(KEY_PATH, target.absolutePath)
        target
    }

    fun clear() {
        val path = Db.kvGet(KEY_PATH).orEmpty()
        if (path.isNotBlank()) runCatching { File(path).delete() }
        Db.kvRemove(KEY_PATH)
    }

    private fun decodeScaled(source: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_WIDTH || bounds.outHeight / (sample * 2) >= MAX_HEIGHT) {
            sample *= 2
        }
        val bmp = BitmapFactory.decodeFile(
            source.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null
        val scale = min(1f, minOf(MAX_WIDTH.toFloat() / max(1, bmp.width), MAX_HEIGHT.toFloat() / max(1, bmp.height)))
        if (scale >= 1f) return bmp
        val scaled = Bitmap.createScaledBitmap(
            bmp,
            (bmp.width * scale).toInt().coerceAtLeast(1),
            (bmp.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }
}
