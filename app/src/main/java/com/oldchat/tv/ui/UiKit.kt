package com.oldchat.tv.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import coil.load
import com.oldchat.tv.R
import com.oldchat.tv.data.MediaRepo
import com.oldchat.tv.data.MediaTypes
import com.oldchat.tv.data.parseOcMedia
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.max

// ---------------- 尺寸 / 提示 ----------------

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

fun Context.toast(msg: String) {
    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}

fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return c as? Activity
}

/** 遥控器焦点反馈：聚焦时轻微放大。 */
fun View.focusScale(scale: Float = 1.05f) {
    setOnFocusChangeListener { v, hasFocus ->
        v.animate().cancel()
        v.animate().scaleX(if (hasFocus) scale else 1f).scaleY(if (hasFocus) scale else 1f).setDuration(120).start()
    }
}

fun ViewGroup.applyFocusScale(scale: Float = 1.05f) {
    for (i in 0 until childCount) {
        val child = getChildAt(i)
        if (child.isFocusable) child.focusScale(scale)
    }
}

// ---------------- 时间 / 大小 ----------------

fun formatTime(ms: Long): String {
    if (ms <= 0) return ""
    val now = Calendar.getInstance()
    val target = Calendar.getInstance().apply { timeInMillis = ms }
    val sameDay = now.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
        now.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR)
    if (sameDay) return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
    val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    val isYesterday = yesterday.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
        yesterday.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR)
    if (isYesterday) return "昨天 " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
    if (now.get(Calendar.YEAR) == target.get(Calendar.YEAR)) {
        return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
    }
    return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(ms))
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes >= 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    bytes > 0 -> "$bytes B"
    else -> ""
}

fun formatDuration(seconds: Int): String {
    val s = seconds.coerceAtLeast(0)
    return if (s >= 60) "${s / 60}分${s % 60}秒" else "${s}秒"
}

/** 把 media.getUrls / 下载失败的错误码翻译成可读提示，避免只给一个笼统的“下载失败”。 */
fun mediaFailureText(code: String?): String = when (code) {
    "FILE_EXPIRED" -> "文件已过期（服务器只保留约 7 天），需要发送者重新发送"
    "MEDIA_NOT_FOUND" -> "服务器上找不到该文件，可能已被删除"
    "PERMISSION_DENIED" -> "没有该文件的访问权限（可能已退出群聊）"
    "MEDIA_UNAVAILABLE" -> "该文件当前不可访问，请稍后让发送者重新发送"
    "NO_URL" -> "服务器没有返回下载地址"
    "DOWNLOAD_FAILED" -> "下载中断，请检查电视网络后重试"
    "NETWORK" -> "网络异常，请检查电视网络后重试"
    "RATE_LIMITED", "CACHE_REUSE_REQUIRED" -> "请求过于频繁，请稍后再试"
    "UNAUTHORIZED" -> "登录已失效，请返回重新登录"
    null -> "未知原因"
    else -> "错误码 $code"
}

// ---------------- 头像 ----------------

private val avatarColors = intArrayOf(
    0xFF3F6E8C.toInt(), 0xFF5B6E8C.toInt(), 0xFF6E5B8C.toInt(), 0xFF8C5B6E.toInt(),
    0xFF4C7A5E.toInt(), 0xFF7A6B4C.toInt(), 0xFF4C6E7A.toInt(), 0xFF7A4C57.toInt()
)

fun avatarBitmap(name: String, sizePx: Int): Bitmap {
    val size = max(1, sizePx)
    val text = name.trim().ifBlank { "?" }
    val color = avatarColors[(text.hashCode() and 0x7fffffff) % avatarColors.size]
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(color)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = Color.WHITE
        textSize = size * 0.44f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    val ch = text.substring(0, 1).uppercase()
    val y = size / 2f - (paint.descent() + paint.ascent()) / 2f
    canvas.drawText(ch, size / 2f, y, paint)
    return bmp
}

private fun ImageView.avatarSizePx(): Int {
    if (width > 0) return width
    if (layoutParams.width > 0) return layoutParams.width
    return context.dp(56)
}

fun ImageView.showAvatarFallback(name: String) {
    setImageDrawable(null)
    setImageBitmap(avatarBitmap(name, avatarSizePx()))
}

/**
 * 头像统一入口：media_id 优先，其次 ocmedia:// 引用，最后是普通 http 链接。
 * 列表头像一律 thumb，且本地永久缓存。
 */
fun ImageView.loadAvatar(mediaId: Long, url: String, name: String, chatIdForMedia: Long = 0) {
    var ref = if (mediaId > 0) com.oldchat.tv.data.OcMediaRef(chatIdForMedia, mediaId, "thumb") else null
    if (ref == null) ref = parseOcMedia(url, chatIdForMedia)
    if (ref == null) {
        if (url.startsWith("http://") || url.startsWith("https://")) {
            val tag = "avatar-url:$url"
            setTag(R.id.tag_media, tag)
            showAvatarFallback(name)
            load(url) {
                crossfade(false)
                listener(onSuccess = { _, _ -> }, onError = { _, _ ->
                    if (getTag(R.id.tag_media) == tag) showAvatarFallback(name)
                })
            }
            return
        }
        showAvatarFallback(name)
        return
    }
    val r = ref
    val tag = "avatar:${r.chatId}:${r.mediaId}"
    setTag(R.id.tag_media, tag)
    showAvatarFallback(name)
    val owner = context.findActivity() as? LifecycleOwner ?: return
    owner.lifecycleScope.launch {
        val file = runCatching { MediaRepo.file(r.chatId, r.mediaId, "thumb") }.getOrNull()
        if (getTag(R.id.tag_media) != tag) return@launch
        if (file != null) {
            load(file) {
                crossfade(false)
                listener(onSuccess = { _, _ -> }, onError = { _, _ ->
                    if (getTag(R.id.tag_media) == tag) showAvatarFallback(name)
                })
            }
        }
    }
}

/** 聊天图片 / 朋友圈配图：默认 thumb，点开大图再 orig。 */
fun ImageView.loadOcMedia(chatId: Long, mediaId: Long, kind: String = "thumb") {
    val tag = "media:$chatId:$mediaId:$kind"
    setTag(R.id.tag_media, tag)
    if (mediaId <= 0) {
        setImageResource(R.drawable.bg_image_placeholder)
        return
    }
    setImageResource(R.drawable.bg_image_placeholder)
    val owner = context.findActivity() as? LifecycleOwner ?: return
    owner.lifecycleScope.launch {
        val file = runCatching { MediaRepo.file(chatId, mediaId, kind) }.getOrNull()
        if (getTag(R.id.tag_media) != tag) return@launch
        if (file != null) {
            load(file) {
                crossfade(false)
                placeholder(R.drawable.bg_image_placeholder)
                error(R.drawable.bg_image_placeholder)
            }
        } else {
            setImageResource(R.drawable.bg_image_placeholder)
        }
    }
}

/**
 * 用系统应用打开本地文件：FileProvider 授权该文件，按扩展名给 MIME；
 * 电视上没有可处理该格式的应用时明确提示，不静默失败。
 */
fun Context.openLocalFile(file: File) {
    if (!file.isFile) {
        toast("文件已不存在")
        return
    }
    val uri = runCatching {
        FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
    }.getOrNull()
    if (uri == null) {
        toast("无法生成文件访问地址")
        return
    }
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, MediaTypes.mimeFor(file.name))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (intent.resolveActivity(packageManager) == null) {
        toast("已下载，但电视上没有可打开该格式的应用")
        return
    }
    try {
        startActivity(intent)
    } catch (e: Exception) {
        toast("无法打开：${e.message ?: "没有可用应用"}")
    }
}

// ---------------- 通用对话框 ----------------

fun Context.showConfirm(title: String, message: String, positive: String = "确定", onOk: () -> Unit) {
    AlertDialog.Builder(this)
        .setTitle(title)
        .setMessage(message)
        .setPositiveButton(positive) { _, _ -> onOk() }
        .setNegativeButton("取消", null)
        .show()
}

fun Context.showActions(title: String, items: List<String>, onPick: (Int) -> Unit) {
    if (items.isEmpty()) return
    AlertDialog.Builder(this)
        .setTitle(title)
        .setItems(items.toTypedArray()) { _, which -> onPick(which) }
        .setNegativeButton("取消", null)
        .show()
}

fun Context.showSingleChoice(title: String, items: List<String>, checked: Int, onPick: (Int) -> Unit) {
    val labels = items.mapIndexed { index, s -> if (index == checked) "✓ $s" else "   $s" }
    AlertDialog.Builder(this)
        .setTitle(title)
        .setItems(labels.toTypedArray()) { _, which -> onPick(which) }
        .setNegativeButton("取消", null)
        .show()
}

fun Context.showInputDialog(
    title: String,
    initial: String = "",
    hint: String = "",
    multiline: Boolean = false,
    positive: String = "保存",
    onOk: (String) -> Unit
) {
    val input = EditText(this).apply {
        setText(initial)
        this.hint = hint
        setPadding(dp(20), dp(14), dp(20), dp(14))
        if (multiline) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 5
            minLines = 2
        } else {
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
        }
        setTextColor(Color.WHITE)
        setHintTextColor(0xFF9AA3AD.toInt())
        requestFocus()
    }
    AlertDialog.Builder(this)
        .setTitle(title)
        .setView(input)
        .setPositiveButton(positive) { _, _ -> onOk(input.text.toString().trim()) }
        .setNegativeButton("取消", null)
        .show()
}
