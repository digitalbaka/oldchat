package com.oldchat.tv.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import com.oldchat.tv.data.MediaRepo
import com.oldchat.tv.data.MediaTypes
import com.oldchat.tv.databinding.DialogVideoPlayerBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * 应用内置全屏播放器（视频 / 音频共用）。
 *
 * 播放器选型与 yhtv 保持一致：先把媒体按 (media_id, kind) 缓存落盘，再用系统 VideoView 播放本地文件。
 * 老电视的 vendor MediaPlayer 不接受 loopback http 流，本地文件路径最稳；同时给文件补上真实后缀，
 * 让只按后缀选解析器的机型也能识别容器。
 *
 * 遥控器：确定键 播放/暂停，左右键 快退/快进 10 秒，返回键 退出。
 * 播放失败会停留在界面上写明 what/extra 与容器后缀，不静默失败。
 */
class VideoDialog(
    private val host: Activity,
    private val chatId: Long,
    private val mediaId: Long,
    private val title: String,
    private val fileName: String,
    private val isAudio: Boolean,
    private val durationHintMs: Long = 0,
    private val onClosed: () -> Unit = {}
) : Dialog(host, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {

    companion object {
        private const val SEEK_STEP_MS = 10_000
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var b: DialogVideoPlayerBinding
    private var playing = false
    private var pausedManually = false
    private var prepared = false
    private var durationMs = 0
    private var playCopy: File? = null
    private var sourceFile: File? = null
    private var loadStarted = false
    private var retriedWithCopy = false
    private var released = false

    private val tick = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        b = DialogVideoPlayerBinding.inflate(LayoutInflater.from(host))
        setContentView(b.root)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            decorView.setBackgroundColor(Color.BLACK)
        }
        setCanceledOnTouchOutside(false)

        b.tvTitle.text = title.ifBlank { if (isAudio) "音频播放" else "视频播放" }
        b.tvType.text = if (isAudio) "音频" else "视频"
        b.llAudioCover.visibility = if (isAudio) View.VISIBLE else View.GONE
        b.tvAudioName.text = fileName.ifBlank { title }
        b.pbProgress.isIndeterminate = true
        // 音频也必须保持 VideoView 可见：VideoView 只有拿到 Surface 后才会真正 setDataSource，
        // 之前 INVISIBLE 会让 MP3 / 语音永远停在「正在打开…」。
        b.vvPlayer.visibility = View.VISIBLE

        b.vvPlayer.setOnPreparedListener { mp ->
            prepared = true
            durationMs = max(mp.duration, 0)
            b.pbProgress.isIndeterminate = false
            b.pbProgress.max = max(durationMs, 1000)
            b.tvState.visibility = View.GONE
            mp.isLooping = false
            b.vvPlayer.start()
            playing = true
            pausedManually = false
            b.vvPlayer.setMediaController(null)
            handler.post(tick)
        }
        b.vvPlayer.setOnErrorListener { _, what, extra ->
            if (!retriedWithCopy && sourceFile != null) {
                // 第一次失败：可能是硬链接/路径或 Surface 时序问题，换一份真实副本再试一次。
                retriedWithCopy = true
                retryWithCopy()
            } else {
                fail("无法播放该${if (isAudio) "音频" else "视频"}格式（${fileExtension()}）。\n系统解码器返回 what=$what extra=$extra。\n可转码为 MP4(H.264)/AAC 后重新发送。")
            }
            true
        }
        b.vvPlayer.setOnCompletionListener {
            playing = false
            pausedManually = false
            showState("播放结束，按确定键重播")
        }
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // 必须等 Dialog 窗口 attach 之后再 setVideoPath：缓存命中时如果在 onCreate 里同步 prepare，
        // 部分电视 vendor MediaPlayer 还没有 Surface 就回 -10102，表现就是「视频只能播放一次」。
        if (loadStarted) return
        loadStarted = true
        b.vvPlayer.post { if (isShowing) startLoad() }
    }

    override fun onStop() {
        super.onStop()
        if (prepared) {
            runCatching { b.vvPlayer.pause() }
            playing = false
            pausedManually = true
        }
    }

    override fun onBackPressed() {
        dismiss()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && handleKey(event.keyCode)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun handleKey(keyCode: Int): Boolean {
        if (!prepared) {
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                dismiss()
                return true
            }
            return false
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                togglePlay()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                seekBy(-SEEK_STEP_MS)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                seekBy(SEEK_STEP_MS)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_STOP -> {
                dismiss()
                return true
            }
        }
        return false
    }

    private fun togglePlay() {
        val atEnd = durationMs > 0 && b.vvPlayer.currentPosition >= durationMs - 500
        if (b.vvPlayer.isPlaying) {
            b.vvPlayer.pause()
            playing = false
            pausedManually = true
            flash("已暂停")
        } else {
            if (atEnd) b.vvPlayer.seekTo(0)
            b.vvPlayer.start()
            playing = true
            pausedManually = false
            flash(if (atEnd) "重新播放" else "正在播放")
        }
    }

    private fun seekBy(deltaMs: Int) {
        val dur = if (durationMs > 0) durationMs else 0
        var target = b.vvPlayer.currentPosition + deltaMs
        if (target < 0) target = 0
        if (dur > 0 && target > dur) target = dur
        b.vvPlayer.seekTo(target)
        flash(if (deltaMs < 0) "快退 10 秒" else "快进 10 秒")
    }

    private fun startLoad() {
        if (released) return
        if (mediaId <= 0) {
            fail("缺少媒体 ID，无法播放。")
            return
        }
        val cached = MediaRepo.cachedOrNull(mediaId, "orig")
        if (cached != null) {
            showState("正在打开…")
            startPlay(cached)
            return
        }
        b.pbProgress.isIndeterminate = true
        val hint = if (durationHintMs > 0) "（时长 ${formatMs(durationHintMs)}）" else ""
        showState("缓冲中…$hint\n首次播放会先下载到本地媒体缓存")
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching { MediaRepo.file(chatId, mediaId, "orig") }.getOrNull()
            }
            if (released || !isShowing) return@launch
            if (file == null) {
                fail(
                    "无法获取${if (isAudio) "音频" else "视频"}文件：${mediaFailureText(MediaRepo.lastError(mediaId, "orig"))}。\n" +
                        "文件消息有效期约 7 天，过期后需重新发送。"
                )
            } else {
                startPlay(file)
            }
        }
    }

    private fun retryWithCopy() {
        sourceFile?.let { src ->
            val dir = File(host.cacheDir, "player").apply { mkdirs() }
            val copy = File(dir, "retry_${System.nanoTime()}.${MediaTypes.extensionForPlayback(fileName, src)}")
            runCatching { src.copyTo(copy, overwrite = true) }
            if (copy.isFile && copy.length() > 0) {
                playCopy?.delete()
                playCopy = copy
                showState("正在重新加载…")
                b.vvPlayer.post { if (isShowing) startPlay(copy) }
            }
        }
    }

    private fun startPlay(source: File) {
        if (released) return
        sourceFile = source
        showState("正在打开…")
        val playable = preparePlayableFile(source)
        val ext = playable.extension.ifBlank { MediaTypes.extensionForPlayback(fileName, source) }
        b.tvType.text = when {
            isAudio -> "音频 · $ext"
            else -> "视频 · $ext"
        }
        try {
            b.vvPlayer.setVideoPath(playable.absolutePath)
        } catch (e: Exception) {
            fail("无法读取媒体文件：${e.message ?: "未知错误"}")
        }
    }

    /**
     * 缓存文件名是 `<media_id>_orig`，没有后缀。部分电视机型会因此拒绝解析，
     * 这里用硬链接补一个带后缀的临时名（失败则复制），播放结束即清理。
     */
    private fun preparePlayableFile(source: File): File {
        val ext = MediaTypes.extensionForPlayback(fileName, source)
        if (source.extension.equals(ext, ignoreCase = true) && ext.isNotBlank()) return source
        val dir = File(host.cacheDir, "player").apply { mkdirs() }
        runCatching { dir.listFiles()?.forEach { if (it.name.startsWith("play_")) it.delete() } }
        val target = File(dir, "play_${mediaId}_${System.nanoTime()}.$ext")
        val linked = runCatching {
            android.system.Os.link(source.absolutePath, target.absolutePath)
            true
        }.getOrDefault(false)
        if (!linked) {
            runCatching { source.copyTo(target, overwrite = true) }
                .onFailure {
                    return source
                }
        }
        if (target.isFile && target.length() > 0) {
            playCopy = target
            return target
        }
        return source
    }

    private fun fileExtension(): String {
        if (fileName.isNotBlank()) {
            val ext = MediaTypes.extensionOf(fileName)
            if (ext.isNotBlank()) return ext
        }
        return playCopy?.extension?.takeIf { it.isNotBlank() } ?: "未知"
    }

    private fun updateProgress() {
        if (!prepared) return
        val pos = b.vvPlayer.currentPosition.coerceAtLeast(0)
        val dur = if (durationMs > 0) durationMs else b.vvPlayer.duration
        if (dur > 0) {
            b.pbProgress.max = dur
            b.pbProgress.progress = pos.coerceAtMost(dur)
            b.tvTime.text = "${formatMs(pos.toLong())} / ${formatMs(dur.toLong())}"
        } else {
            b.tvTime.text = formatMs(pos.toLong())
        }
    }

    private fun formatMs(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    private fun fail(message: String) {
        prepared = false
        playing = false
        b.pbProgress.isIndeterminate = false
        b.pbProgress.progress = 0
        b.tvTime.text = ""
        showState(message)
    }

    private fun showState(text: String) {
        b.tvState.visibility = View.VISIBLE
        b.tvState.text = text
    }

    private val hideState = Runnable { b.tvState.visibility = View.GONE }

    private fun flash(text: String) {
        if (!prepared) return
        b.tvState.visibility = View.VISIBLE
        b.tvState.text = text
        handler.removeCallbacks(hideState)
        handler.postDelayed(hideState, 900)
    }

    fun releasePlayer() {
        if (released) return
        released = true
        handler.removeCallbacksAndMessages(null)
        if (this::b.isInitialized) runCatching { b.vvPlayer.stopPlayback() }
        playCopy?.delete()
        playCopy = null
        scope.cancel()
        onClosed()
    }

    override fun dismiss() {
        super.dismiss()
        releasePlayer()
    }
}
