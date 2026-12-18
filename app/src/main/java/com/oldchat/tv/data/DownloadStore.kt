package com.oldchat.tv.data

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * 已下载文件目录（聊天里点开的文件消息下载到这里）。
 *
 * 外部应用专属目录 `Android/data/<pkg>/files/Download` 优先：FileProvider 已声明该路径，
 * 既能让系统应用打开，也无需申请存储权限；外部存储不可用时回落到内部 `filesDir/downloads`。
 */
object DownloadStore {

    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun dir(): File? {
        val context = appContext ?: return null
        val candidates = ArrayList<File>()
        runCatching { context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) }
            .getOrNull()?.let { candidates.add(it) }
        candidates.add(File(context.filesDir, "downloads"))
        for (dir in candidates) {
            if (dir.isDirectory || dir.mkdirs()) return dir
        }
        return null
    }

    /** 已下载文件，按修改时间倒序。 */
    fun list(): List<File> {
        val dir = dir() ?: return emptyList()
        return dir.listFiles()
            ?.filter { it.isFile && it.length() > 0 }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    fun totalBytes(): Long = list().sumOf { it.length() }

    fun delete(file: File): Boolean {
        val dir = dir() ?: return false
        if (file.parentFile?.canonicalPath != dir.canonicalPath) return false
        return runCatching { file.isFile && file.delete() }.getOrDefault(false)
    }

    fun clearAll(): Int {
        var removed = 0
        list().forEach { if (delete(it)) removed++ }
        return removed
    }

    /** 同名文件已存在且大小一致时直接复用，否则追加 (n) 避免覆盖。 */
    fun uniqueTarget(name: String, size: Long): File? {
        val dir = dir() ?: return null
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
}
