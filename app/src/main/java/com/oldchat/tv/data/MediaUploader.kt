package com.oldchat.tv.data

import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

data class UploadResult(val mediaId: Long, val width: Int, val height: Int, val size: Long)

/**
 * 媒体上传：sha256 去重秒传 + proxy 分片上传（512KB/片），单片远低于网关 4MiB 限制。
 */
object MediaUploader {

    private const val CHUNK = 512 * 1024

    suspend fun upload(file: File, mime: String, onProgress: (Int) -> Unit = {}): UploadResult =
        withContext(Dispatchers.IO) {
            val size = file.length()
            if (size <= 0) throw ApiException("INVALID_FILE_SIZE", "文件为空")
            val (sha, md5) = hashes(file)
            onProgress(1)

            val checked = Api.mediaCheck(sha, md5, size)
            if (checked.optBoolean("exists", false) && checked.optLong("media_id", 0) > 0) {
                val id = checked.optLong("media_id")
                MediaRepo.storeUploaded(file, id)
                onProgress(100)
                return@withContext UploadResult(id, checked.optInt("width", 0), checked.optInt("height", 0), size)
            }

            val init = Api.mediaUploadInit(sha, md5, size, mime, file.name)
            if (init.optBoolean("exists", false) && init.optLong("media_id", 0) > 0) {
                val id = init.optLong("media_id")
                MediaRepo.storeUploaded(file, id)
                onProgress(100)
                return@withContext UploadResult(id, init.optInt("width", 0), init.optInt("height", 0), size)
            }
            val uploadId = init.optString("upload_id")
            if (uploadId.isBlank()) throw ApiException("UPLOAD_FAILED", "上传初始化失败")

            var offset = 0L
            RandomAccessFile(file, "r").use { raf ->
                while (offset < size) {
                    val len = minOf(CHUNK.toLong(), size - offset).toInt()
                    val buffer = ByteArray(len)
                    raf.seek(offset)
                    raf.readFully(buffer)
                    val b64 = Base64.encodeToString(buffer, Base64.NO_WRAP)
                    val r = Api.mediaUploadChunk(uploadId, offset, b64)
                    val next = r.optLong("next_offset", offset + len)
                    offset = if (next > offset) next else offset + len
                    onProgress(((offset * 100) / size).toInt().coerceIn(1, 99))
                }
            }

            var width = 0
            var height = 0
            if (mime.startsWith("image/")) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, opts)
                width = opts.outWidth.coerceAtLeast(0)
                height = opts.outHeight.coerceAtLeast(0)
            }
            val done = Api.mediaUploadComplete(uploadId, width, height, 0)
            val mediaId = done.optLong("media_id")
            if (mediaId <= 0) throw ApiException("UPLOAD_FAILED", "上传完成但未返回 media_id")
            MediaRepo.storeUploaded(file, mediaId)
            onProgress(100)
            UploadResult(mediaId, width, height, size)
        }

    private fun hashes(file: File): Pair<String, String> {
        val sha = MessageDigest.getInstance("SHA-256")
        val md5 = MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                sha.update(buf, 0, n)
                md5.update(buf, 0, n)
            }
        }
        return hex(sha.digest()) to hex(md5.digest())
    }

    private fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        bytes.forEach { sb.append(String.format("%02x", it.toInt() and 0xff)) }
        return sb.toString()
    }

    fun mimeOf(file: File): String {
        return when (file.extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "m4a", "mp4", "aac" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "amr" -> "audio/amr"
            "wav" -> "audio/wav"
            "pdf" -> "application/pdf"
            "txt" -> "text/plain"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }
}
