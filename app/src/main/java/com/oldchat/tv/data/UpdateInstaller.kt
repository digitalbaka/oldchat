package com.oldchat.tv.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.oldchat.tv.App
import com.oldchat.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

/**
 * 更新包下载与安装。
 *
 * 安装包落盘在 MediaRepo 的媒体目录里（与图片/语音共用约 100MB 预算），
 * 下载完成后交给系统安装界面处理；被「忽略更新」的版本号写入 kv，同版本不再自动弹窗。
 */
object UpdateInstaller {

    private const val IGNORE_CODE = "update_ignore_code"

    /** 被用户忽略的版本号；自动检查时最新版本不超过它就不再弹窗。 */
    fun ignoredCode(): Long = Db.kvGetLong(IGNORE_CODE, 0)

    fun ignore(code: Long) {
        if (code > 0) Db.kvPutLong(IGNORE_CODE, code)
    }

    /** 是否已允许「安装未知应用」（Android 8.0 以下默认允许）。 */
    fun canInstall(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(true)
    }

    fun openInstallSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                )
            )
        }
    }

    /**
     * 下载安装包到本地缓存，[onProgress] 回调 0..100；服务端未给出总大小时回调 -1。
     * 返回可安装的 apk 文件，失败返回 null。
     */
    suspend fun download(info: UpdateInfo, onProgress: (Int) -> Unit): File? =
        withContext(Dispatchers.IO) {
            val url = absoluteUrl(info.downloadUrl)
            if (url.isBlank()) return@withContext null
            val target = MediaRepo.updateApkFile()
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, ".tmp_update.apk")
            tmp.delete()
            val candidates = buildList {
                add(url)
                if (url.startsWith("https://")) add("http://" + url.removePrefix("https://"))
            }
            val ok = candidates.any { candidate ->
                runCatching { fetch(candidate, tmp, onProgress) }.getOrDefault(false)
            }
            if (!ok || tmp.length() <= 0) {
                tmp.delete()
                return@withContext null
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            // 安装包也算进 100MB 预算，超出时按最近使用清理媒体。
            MediaRepo.onExternalFileChanged()
            target
        }

    /** 拉起系统安装界面，返回错误提示；成功返回 null。 */
    fun install(context: Context, apk: File): String? {
        if (!apk.isFile || apk.length() <= 0) return "安装包不存在，请重新下载"
        // Android 7.0 起禁止 file:// 跨应用共享，必须走 FileProvider；更老的电视用 file://，
        // 因为老系统的安装器对 content:// 支持并不可靠。
        val uri: Uri
        var flags = Intent.FLAG_ACTIVITY_NEW_TASK
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            uri = runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
            }.getOrNull() ?: return "无法生成安装包访问地址"
            flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
        } else {
            uri = Uri.fromFile(apk)
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(flags)
        return try {
            context.startActivity(intent)
            null
        } catch (e: Exception) {
            "无法启动安装程序：${e.message ?: "系统限制了安装"}。可复制下载链接到其它设备安装。"
        }
    }

    private fun fetch(url: String, target: File, onProgress: (Int) -> Unit): Boolean {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "OldChatTV/${BuildConfig.VERSION_NAME}")
            .build()
        // oc.mcl0.cn 使用 Let's Encrypt 证书链，老电视用内置根证书的客户端下载。
        TlsTrust.client(App.instance).newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return false
            val body = resp.body ?: return false
            val total = body.contentLength()
            if (total <= 0) onProgress(-1)
            target.outputStream().use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var sum = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        sum += read
                        if (total > 0) onProgress(((sum * 100) / total).toInt().coerceIn(0, 100))
                    }
                }
            }
            return target.length() > 0
        }
    }

    /** 服务端可能返回相对地址，统一补全主机。 */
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
}
