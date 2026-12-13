package com.oldchat.tv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.oldchat.tv.R
import com.oldchat.tv.databinding.ActivityImageViewBinding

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
        b.ivFull.loadOcMedia(chatId, mediaId, "orig")
        b.root.setOnClickListener { finish() }
        b.ivFull.setOnClickListener { finish() }
        b.tvInfo.text = "确认键 / 返回键 退出"
        b.root.requestFocus()
        b.root.isFocusable = true
        if (mediaId <= 0) {
            b.tvInfo.text = "图片不存在"
        }
    }
}
