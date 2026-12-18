package com.oldchat.tv.ui

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.oldchat.tv.R
import com.oldchat.tv.databinding.ItemDownloadBinding
import java.io.File
import java.util.Locale

data class DownloadEntry(
    val file: File,
    val name: String,
    val size: Long,
    val modified: Long
)

class DownloadAdapter(
    private val onOpen: (DownloadEntry) -> Unit,
    private val onSave: (DownloadEntry) -> Unit,
    private val onDelete: (DownloadEntry, Int) -> Unit
) : RecyclerView.Adapter<DownloadAdapter.VH>() {

    private val items = ArrayList<DownloadEntry>()

    fun submit(list: List<DownloadEntry>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        return VH(ItemDownloadBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    inner class VH(private val b: ItemDownloadBinding) : RecyclerView.ViewHolder(b.root) {
        init {
            b.root.focusScale(1.01f)
            b.btnSave.focusScale(1.03f)
            b.btnDelete.focusScale(1.03f)
            // 遥控器：行上确认键打开，右键依次进「保存」「删除」，左键退回行。
            b.root.nextFocusRightId = R.id.btn_save
            b.btnSave.nextFocusRightId = R.id.btn_delete
            b.btnDelete.nextFocusLeftId = R.id.btn_save
        }

        fun bind(entry: DownloadEntry) {
            val ext = entry.name.substringAfterLast('.', "").uppercase(Locale.US)
            b.tvBadge.text = if (ext.length in 1..4) ext else "FILE"
            b.tvBadge.background = GradientDrawable().apply {
                cornerRadius = 10f * b.root.resources.displayMetrics.density
                setColor(badgeColor(ext))
            }
            b.tvName.text = entry.name
            b.tvMeta.text = buildString {
                append(formatSize(entry.size))
                if (entry.modified > 0) {
                    append(" · ")
                    append(formatTime(entry.modified))
                }
            }
            b.root.setOnClickListener { onOpen(entry) }
            b.btnSave.setOnClickListener { onSave(entry) }
            b.btnDelete.setOnClickListener { onDelete(entry, bindingAdapterPosition) }
        }
    }

    companion object {
        /** 与官方客户端的文件类型色块一致：视频紫、安装包绿、图片蓝、压缩包橙、文档红/蓝。 */
        fun badgeColor(ext: String): Int = when (ext) {
            "MP4", "MKV", "AVI", "MOV", "WEBM", "TS", "FLV", "M4V" -> 0xFF7E57C2.toInt()
            "MP3", "M4A", "AAC", "WAV", "FLAC", "OGG", "AMR" -> 0xFFFB8C00.toInt()
            "JPG", "JPEG", "PNG", "GIF", "WEBP", "BMP", "HEIC" -> 0xFF29B6F6.toInt()
            "APK", "APKS", "XAPK" -> 0xFF43A047.toInt()
            "ZIP", "RAR", "7Z", "TAR", "GZ", "BZ2", "XZ" -> 0xFFF9A825.toInt()
            "PDF" -> 0xFFE53935.toInt()
            "DOC", "DOCX", "RTF" -> 0xFF1E88E5.toInt()
            "XLS", "XLSX", "CSV" -> 0xFF2E7D32.toInt()
            "PPT", "PPTX" -> 0xFFEF6C00.toInt()
            "TXT", "LOG", "MD", "JSON", "XML" -> 0xFF78909C.toInt()
            else -> 0xFF546E7A.toInt()
        }
    }
}
