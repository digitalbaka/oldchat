package com.oldchat.tv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import com.oldchat.tv.data.MediaRepo
import com.oldchat.tv.databinding.ActivityImageViewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ImageViewActivity : AppCompatActivity() {

    companion object {
        fun start(context: Context, chatId: Long, mediaId: Long) {
            context.startActivity(
                Intent(context, ImageViewActivity::class.java)
                    .putExtra("chat_id", chatId)
                    .putExtra("media_id", mediaId)
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val b = ActivityImageViewBinding.inflate(layoutInflater)
        setContentView(b.root)
        val chatId = intent.getLongExtra("chat_id", 0)
        val mediaId = intent.getLongExtra("media_id", 0)
        b.root.setOnClickListener { finish() }
        b.ivFull.setOnClickListener { finish() }
        b.tvInfo.text = "正在加载…"
        b.root.requestFocus()
        b.root.isFocusable = true
        if (mediaId <= 0) {
            b.tvInfo.text = "图片不存在"
            return
        }
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) { MediaRepo.file(chatId, mediaId, "orig") }
            if (isFinishing || isDestroyed) return@launch
            if (file == null) {
                b.tvInfo.text = "图片已过期或下载失败，按返回键退出"
                return@launch
            }
            // 协议没有单独的视频类型，媒体文件可能实际是视频：这里兜底识别并播放。
            if (VideoPlayer.isVideoFile(file)) {
                VideoDialog(this@ImageViewActivity, file, "视频").apply {
                    setOnDismissListener { finish() }
                    show()
                }
                return@launch
            }
            b.ivFull.load(file) {
                crossfade(false)
                listener(
                    onSuccess = { _, _ -> b.tvInfo.text = "确认键 / 返回键 退出" },
                    onError = { _, _ -> b.tvInfo.text = "图片格式无法显示，按返回键退出" }
                )
            }
        }
    }
}
