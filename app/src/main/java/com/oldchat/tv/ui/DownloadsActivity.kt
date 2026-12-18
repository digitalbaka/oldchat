package com.oldchat.tv.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.oldchat.tv.data.DownloadStore
import com.oldchat.tv.data.MediaTypes
import com.oldchat.tv.databinding.ActivityDownloadsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 下载文件管理：列出聊天里下载落盘的文件，支持打开、另存到用户选择的位置、单个删除与全部删除。
 * 另存走系统文件选择器（ACTION_CREATE_DOCUMENT），不申请任何存储权限；电视没有选择器时给出明确提示。
 */
class DownloadsActivity : AppCompatActivity() {

    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, DownloadsActivity::class.java))
        }
    }

    private lateinit var b: ActivityDownloadsBinding
    private lateinit var adapter: DownloadAdapter
    private var pendingSave: File? = null

    private val saveLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val file = pendingSave
            pendingSave = null
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val uri = result.data?.data ?: return@registerForActivityResult
            if (file == null || !file.isFile) {
                toast("源文件已不存在")
                reload()
                return@registerForActivityResult
            }
            copyTo(uri, file)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityDownloadsBinding.inflate(layoutInflater)
        setContentView(b.root)

        adapter = DownloadAdapter(
            onOpen = { entry -> openLocalFile(entry.file) },
            onSave = { entry -> save(entry) },
            onDelete = { entry, position -> delete(entry, position) }
        )
        b.rvDownloads.layoutManager = LinearLayoutManager(this)
        b.rvDownloads.adapter = adapter
        b.btnBack.setOnClickListener { finish() }
        b.btnDeleteAll.setOnClickListener { confirmDeleteAll() }

        reload(focusPosition = 0)
    }

    override fun onResume() {
        super.onResume()
        // 从系统文件选择器回来或文件被外部改动后，重新扫一遍目录（保留当前焦点）。
        reload()
    }

    private fun reload(focusPosition: Int? = null) {
        val keep = focusPosition ?: focusedPosition()
        val files = DownloadStore.list()
        val entries = files.map { DownloadEntry(it, it.name, it.length(), it.lastModified()) }
        adapter.submit(entries)
        val empty = entries.isEmpty()
        b.cardSummary.visibility = if (empty) View.GONE else View.VISIBLE
        b.tvEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        b.tvSummaryTitle.text = "已下载 ${entries.size} 个文件"
        b.tvSummarySub.text =
            "共占用 ${formatSize(files.sumOf { it.length() })} · 确认键打开，按右键进入「保存 / 删除」"
        b.btnDeleteAll.isEnabled = !empty
        b.btnDeleteAll.alpha = if (empty) 0.45f else 1f

        b.rvDownloads.post {
            if (isFinishing || isDestroyed) return@post
            if (empty) {
                b.btnBack.requestFocus()
                return@post
            }
            focusItem((keep ?: 0).coerceIn(0, entries.size - 1))
        }
    }

    /** 当前焦点所在行的位置（焦点可能在行的「保存」「删除」按钮上，需要向上找到行）。 */
    private fun focusedPosition(): Int? {
        var view: View? = currentFocus ?: return null
        while (view != null && view !== b.rvDownloads) {
            val position = b.rvDownloads.getChildAdapterPosition(view)
            if (position != RecyclerView.NO_POSITION) return position
            view = view.parent as? View
        }
        return null
    }

    /** 遥控器焦点落到指定行；行还没完成布局时再补一次。 */
    private fun focusItem(position: Int) {
        (b.rvDownloads.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(position, 0)
        b.rvDownloads.post {
            val holder = b.rvDownloads.findViewHolderForAdapterPosition(position)
            if (holder != null) {
                holder.itemView.requestFocus()
            } else {
                b.rvDownloads.postDelayed({
                    b.rvDownloads.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
                }, 60)
            }
        }
    }

    private fun save(entry: DownloadEntry) {
        val file = entry.file
        if (!file.isFile) {
            toast("源文件已不存在")
            reload()
            return
        }
        val mime = MediaTypes.mimeFor(file.name).takeIf { it != "application/octet-stream" } ?: "*/*"
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mime)
            .putExtra(Intent.EXTRA_TITLE, file.name)
        if (intent.resolveActivity(packageManager) == null) {
            showNoPicker(file)
            return
        }
        pendingSave = file
        try {
            saveLauncher.launch(intent)
        } catch (_: Exception) {
            pendingSave = null
            showNoPicker(file)
        }
    }

    /** 电视上没有系统文件选择器时，明确告知当前位置与可行的替代方式。 */
    private fun showNoPicker(file: File) {
        AlertDialog.Builder(this)
            .setTitle("无法另存")
            .setMessage(
                "当前电视没有可用的系统文件选择器（ACTION_CREATE_DOCUMENT）。\n\n" +
                    "文件仍保存在：\n${file.absolutePath}\n\n" +
                    "可以插入 U 盘，在支持文件管理器的设备上从该目录导出。"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun copyTo(uri: Uri, file: File) {
        val pd = ProgressDialogCompat(this).apply {
            setMessage("正在保存 ${file.name}…")
            show()
        }
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val out = contentResolver.openOutputStream(uri) ?: return@runCatching false
                    out.use { o -> file.inputStream().use { input -> input.copyTo(o, 64 * 1024) } }
                    true
                }.getOrDefault(false)
            }
            pd.dismiss()
            if (isFinishing || isDestroyed) return@launch
            toast(if (ok) "已保存到所选位置" else "保存失败，请重试")
        }
    }

    private fun delete(entry: DownloadEntry, position: Int) {
        val ok = DownloadStore.delete(entry.file)
        toast(if (ok) "已删除 ${entry.name}" else "删除失败")
        reload(focusPosition = position.coerceAtLeast(0))
    }

    private fun confirmDeleteAll() {
        val files = DownloadStore.list()
        if (files.isEmpty()) {
            toast("没有可删除的文件")
            return
        }
        val total = files.sumOf { it.length() }
        showConfirm(
            "全部删除",
            "将删除已下载的 ${files.size} 个文件（共 ${formatSize(total)}）。\n此操作不可恢复，确定删除吗？",
            "全部删除"
        ) {
            val removed = DownloadStore.clearAll()
            toast("已删除 $removed 个文件")
            reload()
        }
    }
}
