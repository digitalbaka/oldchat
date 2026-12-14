package com.oldchat.tv.ui

import android.app.Dialog
import android.app.ProgressDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.oldchat.tv.R
import com.oldchat.tv.data.MediaRepo
import com.oldchat.tv.databinding.DialogVideoBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 电视端全屏视频播放器：不引入新依赖，基于系统 VideoView。
 * 遥控器：确认键播放/暂停，左右键快退/快进 10 秒，返回键关闭。
 */
class VideoDialog(
    private val activity: AppCompatActivity,
    private val file: File,
    private val title: String
) : Dialog(activity, R.style.Theme_OldChatTv_Video) {

    private lateinit var b: DialogVideoBinding
    private var prepared = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = DialogVideoBinding.inflate(layoutInflater)
        setContentView(b.root)
        window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        b.tvVideoTitle.text = title.ifBlank { "视频" }
        b.tvVideoStatus.visibility = View.VISIBLE
        b.tvVideoStatus.text = "正在加载视频…"
        b.vvVideo.setVideoPath(file.absolutePath)
        b.vvVideo.setOnPreparedListener { mp ->
            prepared = true
            b.tvVideoStatus.visibility = View.GONE
            b.vvVideo.start()
        }
        b.vvVideo.setOnCompletionListener {
            b.tvVideoStatus.visibility = View.VISIBLE
            b.tvVideoStatus.text = "播放结束，按返回键关闭"
        }
        b.vvVideo.setOnErrorListener { _, what, extra ->
            b.tvVideoStatus.visibility = View.VISIBLE
            b.tvVideoStatus.text = "该视频格式无法播放（$what/$extra）\n按返回键关闭"
            true
        }
        b.rootVideo.requestFocus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    togglePlay()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    seekBy(-10_000)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    seekBy(10_000)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    b.vvVideo.start()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    b.vvVideo.pause()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun togglePlay() {
        if (!prepared) return
        if (b.vvVideo.isPlaying) {
            b.vvVideo.pause()
            b.tvVideoStatus.visibility = View.VISIBLE
            b.tvVideoStatus.text = "已暂停，按确认键继续"
        } else {
            b.vvVideo.start()
            b.tvVideoStatus.visibility = View.GONE
        }
    }

    private fun seekBy(deltaMs: Int) {
        if (!prepared) return
        val duration = runCatching { b.vvVideo.duration }.getOrDefault(0)
        if (duration <= 0) return
        val target = (b.vvVideo.currentPosition + deltaMs).coerceIn(0, duration)
        b.vvVideo.seekTo(target)
    }
}

object VideoPlayer {

    fun isVideoFile(file: File): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
        } catch (_: Exception) {
            false
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** 下载聊天/朋友圈的 orig 文件后全屏播放。 */
    fun playMedia(activity: AppCompatActivity, chatId: Long, mediaId: Long, title: String) {
        if (mediaId <= 0) {
            activity.toast("视频不可用")
            return
        }
        activity.lifecycleScope.launch {
            val pd = ProgressDialog.show(activity, null, "正在加载视频…", true, false)
            val file = withContext(Dispatchers.IO) { MediaRepo.file(chatId, mediaId, "orig") }
            pd.dismiss()
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (file == null) {
                activity.toast("视频已过期或下载失败")
                return@launch
            }
            playFile(activity, file, title)
        }
    }

    fun playFile(activity: AppCompatActivity, file: File, title: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!file.isFile || file.length() <= 0) {
            activity.toast("视频文件不存在")
            return
        }
        VideoDialog(activity, file, title).show()
    }

    /** 语音等系统播放器不支持时，交给外部应用兜底。 */
    fun openExternal(activity: AppCompatActivity, file: File, mime: String) {
        try {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
            activity.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (_: ActivityNotFoundException) {
            activity.toast("没有可用的外部播放器")
        } catch (_: Exception) {
            activity.toast("无法打开外部播放器")
        }
    }
}
