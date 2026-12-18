package com.oldchat.tv.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.oldchat.tv.R
import com.oldchat.tv.data.MediaKind
import com.oldchat.tv.data.MediaTypes
import com.oldchat.tv.databinding.ItemDownloadBinding
import java.io.File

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
            // 遥控器：行的确认键打开文件，按右键依次进入「保存」「删除」，左键退回行。
            b.root.nextFocusRightId = R.id.btn_save
            b.btnSave.nextFocusRightId = R.id.btn_delete
            b.btnDelete.nextFocusLeftId = R.id.btn_save
        }

        fun bind(entry: DownloadEntry) {
            b.tvIcon.text = when (MediaTypes.kindOf(entry.name)) {
                MediaKind.VIDEO -> "🎬"
                MediaKind.AUDIO -> "🎵"
                MediaKind.IMAGE -> "🖼"
                MediaKind.OTHER -> "📄"
            }
            b.tvName.text = entry.name
            b.tvMeta.text = buildString {
                append(formatSize(entry.size))
                append(" · ")
                append(formatTime(entry.modified))
            }
            b.root.setOnClickListener { onOpen(entry) }
            b.btnSave.setOnClickListener { onSave(entry) }
            b.btnDelete.setOnClickListener { onDelete(entry, bindingAdapterPosition) }
        }
    }
}
