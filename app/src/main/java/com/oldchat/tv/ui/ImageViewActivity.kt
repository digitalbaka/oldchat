package com.oldchat.tv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import com.oldchat.tv.R
import com.oldchat.tv.data.MediaRepo
import com.oldchat.tv.data.MediaTypes
import com.oldchat.tv.data.MediaKind
import com.oldchat.tv.databinding.ActivityImageViewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 全屏看图。
 *
 * 打开策略（严格按媒体类型，不靠“解码失败”反推视频）：
 * - 聊天图片消息（type=2）永远走这里，不会再被误判成视频；
 * - 只有文件名/MIME 明确是视频才转播放器；
 * - 朋友圈等拿不到类型信息的场景（allowVideoSniff=true）才用文件头魔数识别视频/音频。
 */
class ImageViewActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_CHAT_ID = "chat_id"
        private const val EXTRA_MEDIA_ID = "media_id"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_SNIFF = "allow_video_sniff"

        fun start(
            context: Context,
            chatId: Long,
            mediaId: Long,
            name: String = "",
            allowVideoSniff: Boolean = false
        ) {
            context.startActivity(
                Intent(context, ImageViewActivity::class.java)
                    .putExtra(EXTRA_CHAT_ID, chatId)
                    .putExtra(EXTRA_MEDIA_ID, mediaId)
                    .putExtra(EXTRA_NAME, name)
                    .putExtra(EXTRA_SNIFF, allowVideoSniff)
            )
        }
    }

    private lateinit var b: ActivityImageViewBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityImageViewBinding.inflate(layoutInflater)
        setContentView(b.root)
        val chatId = intent.getLongExtra(EXTRA_CHAT_ID, 0)
        val mediaId = intent.getLongExtra(EXTRA_MEDIA_ID, 0)
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
        val allowSniff = intent.getBooleanExtra(EXTRA_SNIFF, false)

        b.root.isFocusable = true
        b.root.requestFocus()
        b.root.setOnClickListener { finish() }
        b.ivFull.setOnClickListener { finish() }
        b.tvInfo.text = "确认键 / 返回键 退出"

        if (mediaId <= 0) {
            showError("图片不存在（缺少媒体 ID）")
            return
        }
        val explicitVideo = MediaTypes.kindOf(name) == MediaKind.VIDEO
        b.tvInfo.text = "正在加载…"
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching { MediaRepo.file(chatId, mediaId, "orig") }.getOrNull()
            }
            if (isFinishing || isDestroyed) return@launch
            if (file == null) {
                showError("无法获取图片文件：${mediaFailureText(MediaRepo.lastError(mediaId, "orig"))}")
                return@launch
            }
            val kind = when {
                explicitVideo -> MediaKind.VIDEO
                allowSniff -> withContext(Dispatchers.IO) { MediaTypes.kindOfFile(file) }
                else -> MediaKind.IMAGE
            }
            when (kind) {
                MediaKind.VIDEO -> openPlayer(chatId, mediaId, name, isAudio = false)
                MediaKind.AUDIO -> openPlayer(chatId, mediaId, name, isAudio = true)
                else -> showImage(file, name)
            }
        }
    }

    private suspend fun showImage(file: File, name: String) {
        val decodable = withContext(Dispatchers.IO) { MediaTypes.isDecodableImage(file) }
        if (!decodable) {
            showError("该媒体无法作为图片显示。\n协议里这条消息是图片，但文件不是 jpg/png 等可解码格式，可能已损坏或格式不受支持。")
            return
        }
        b.ivFull.visibility = View.VISIBLE
        b.ivFull.load(file) {
            placeholder(R.drawable.bg_image_placeholder)
            error(R.drawable.bg_image_placeholder)
            crossfade(false)
            listener(onError = { _, result ->
                showError("图片加载失败：${result.throwable.message ?: "未知错误"}")
            })
        }
        b.tvInfo.text = buildString {
            if (name.isNotBlank()) append(name).append("    ")
            append("确认键 / 返回键 退出")
        }
    }

    private fun openPlayer(chatId: Long, mediaId: Long, name: String, isAudio: Boolean) {
        b.ivFull.visibility = View.GONE
        b.tvInfo.visibility = View.GONE
        val dialog = VideoDialog(
            host = this,
            chatId = chatId,
            mediaId = mediaId,
            title = if (isAudio) "音频播放" else "视频播放",
            fileName = name,
            isAudio = isAudio,
            onClosed = { finish() }
        )
        dialog.show()
        b.root.setOnClickListener(null)
    }

    private fun showError(message: String) {
        b.ivFull.visibility = View.GONE
        b.tvInfo.visibility = View.VISIBLE
        b.tvInfo.text = message
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            finish()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
