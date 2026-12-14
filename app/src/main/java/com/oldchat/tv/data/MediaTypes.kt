package com.oldchat.tv.data

import android.graphics.BitmapFactory
import android.webkit.MimeTypeMap
import java.io.File
import java.util.Locale

/** 内置查看器可处理的媒体大类。 */
enum class MediaKind { IMAGE, VIDEO, AUDIO, OTHER }

/**
 * 媒体类型识别：文件名后缀 → MIME → 文件头魔数逐级兜底。
 *
 * 服务端对文件消息只保证 body 里有文件名，`mime` 可能缺失或不可信（例如把 mp4 标成 audio/mp4），
 * 因此后缀与魔数优先于 MIME；朋友圈/转发消息拿不到文件名时再靠魔数判断。
 */
object MediaTypes {

    private val videoExt = setOf(
        "mp4", "m4v", "mkv", "webm", "mov", "qt", "avi", "3gp", "3g2", "ts", "m2ts", "mts",
        "flv", "wmv", "asf", "mpg", "mpeg", "mpe", "ogv", "rm", "rmvb", "vob", "f4v", "divx"
    )

    private val audioExt = setOf(
        "mp3", "m4a", "aac", "wav", "flac", "ogg", "oga", "opus", "amr", "awb", "wma",
        "ape", "mid", "midi", "mka", "m4b", "aiff", "aif", "3ga", "ra"
    )

    private val imageExt = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "ico", "tif", "tiff"
    )

    fun extensionOf(name: String): String {
        val clean = name.substringBefore('?').substringAfterLast('/')
        if (!clean.contains('.')) return ""
        val ext = clean.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isEmpty() || ext.length > 6 || !ext.all { it.isLetterOrDigit() }) return ""
        return ext
    }

    fun kindOf(name: String, mime: String = ""): MediaKind {
        val ext = extensionOf(name)
        when (ext) {
            in videoExt -> return MediaKind.VIDEO
            in audioExt -> return MediaKind.AUDIO
            in imageExt -> return MediaKind.IMAGE
        }
        val m = mime.lowercase(Locale.US)
        if (m.startsWith("video/")) return MediaKind.VIDEO
        if (m.startsWith("audio/")) return MediaKind.AUDIO
        if (m.startsWith("image/")) return MediaKind.IMAGE
        return MediaKind.OTHER
    }

    /** MIME 只用于上传声明；电视机型普遍支持的后缀优先。 */
    fun mimeFor(name: String): String {
        val ext = extensionOf(name)
        if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return when (ext) {
            "mkv" -> "video/x-matroska"
            "ts", "m2ts", "mts" -> "video/mp2t"
            "flv" -> "video/x-flv"
            "rmvb", "rm" -> "video/vnd.rn-realvideo"
            "m4a", "m4b" -> "audio/mp4"
            "flac" -> "audio/flac"
            "opus" -> "audio/opus"
            "amr", "awb" -> "audio/amr"
            "wma" -> "audio/x-ms-wma"
            "ape" -> "audio/x-ape"
            "mka" -> "audio/x-matroska"
            else -> "application/octet-stream"
        }
    }

    /** 读取文件头若干字节，判断真实容器类型（拿不到文件名时的关键兜底）。 */
    fun kindOfFile(file: File): MediaKind {
        val head = readHead(file, 32) ?: return MediaKind.OTHER
        return sniff(head)
    }

    private fun readHead(file: File, size: Int): ByteArray? {
        return try {
            if (!file.isFile || file.length() < 8) return null
            file.inputStream().use { input ->
                val buf = ByteArray(size)
                var read = 0
                while (read < size) {
                    val n = input.read(buf, read, size - read)
                    if (n <= 0) break
                    read += n
                }
                if (read >= 8) buf.copyOf(read) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sniff(h: ByteArray): MediaKind {
        fun at(i: Int): Int = h[i].toInt() and 0xFF
        fun ascii(offset: Int, text: String): Boolean {
            if (h.size < offset + text.length) return false
            for (i in text.indices) {
                if (at(offset + i) != text[i].code) return false
            }
            return true
        }
        // 图片
        if (at(0) == 0xFF && at(1) == 0xD8) return MediaKind.IMAGE
        if (at(0) == 0x89 && ascii(1, "PNG")) return MediaKind.IMAGE
        if (ascii(0, "GIF8")) return MediaKind.IMAGE
        if (ascii(0, "BM")) return MediaKind.IMAGE
        if (ascii(0, "RIFF") && ascii(8, "WEBP")) return MediaKind.IMAGE
        if (ascii(4, "ftyp") && (ascii(8, "heic") || ascii(8, "heif") || ascii(8, "mif1"))) return MediaKind.IMAGE
        // 音频（先于通用容器判断）
        if (ascii(0, "ID3")) return MediaKind.AUDIO
        if (at(0) == 0xFF && (at(1) == 0xFB || at(1) == 0xF3 || at(1) == 0xF2 || at(1) == 0xFA)) return MediaKind.AUDIO
        if (ascii(0, "fLaC")) return MediaKind.AUDIO
        if (ascii(0, "OggS")) return MediaKind.AUDIO
        if (ascii(0, "RIFF") && ascii(8, "WAVE")) return MediaKind.AUDIO
        if (ascii(0, "#!AMR")) return MediaKind.AUDIO
        // ISO BMFF：M4A/M4B 是音频，其余（mp4/mov/3gp）按视频
        if (ascii(4, "ftyp")) {
            val brand = String(h, 8, 4, Charsets.US_ASCII).lowercase(Locale.US)
            if (brand.startsWith("m4a") || brand.startsWith("m4b") || brand == "f4a ") return MediaKind.AUDIO
            return MediaKind.VIDEO
        }
        if (ascii(0, "RIFF") && ascii(8, "AVI")) return MediaKind.VIDEO
        if (at(0) == 0x1A && at(1) == 0x45 && at(2) == 0xDF && at(3) == 0xA3) return MediaKind.VIDEO
        if (at(0) == 0x00 && at(1) == 0x00 && at(2) == 0x01 && (at(3) == 0xBA || at(3) == 0xB3)) return MediaKind.VIDEO
        if (at(0) == 0x47) return MediaKind.VIDEO // MPEG-TS 同步字节
        if (ascii(0, "%PDF")) return MediaKind.OTHER
        return MediaKind.OTHER
    }

    /**
     * 是否是内置看图能解码的图片。
     * 视频缩略图在部分服务器会 404 或返回占位字节，这里用 BitmapFactory 只读文件头，成本极低。
     */
    fun isDecodableImage(file: File): Boolean {
        if (!file.isFile || file.length() <= 0) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        return try {
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            bounds.outWidth > 0 && bounds.outHeight > 0
        } catch (_: Throwable) {
            false
        }
    }

    /** 播放时给本地文件补上正确后缀，部分电视机型的 MediaPlayer 依赖后缀选解析器。 */
    fun extensionForPlayback(name: String, file: File): String {
        val byName = extensionOf(name)
        if (byName.isNotEmpty()) return byName
        return when (kindOfFile(file)) {
            MediaKind.VIDEO -> "mp4"
            MediaKind.AUDIO -> "mp3"
            MediaKind.IMAGE -> "jpg"
            MediaKind.OTHER -> "bin"
        }
    }

    fun kindText(kind: MediaKind): String = when (kind) {
        MediaKind.IMAGE -> "图片"
        MediaKind.VIDEO -> "视频"
        MediaKind.AUDIO -> "音频"
        MediaKind.OTHER -> "文件"
    }
}
