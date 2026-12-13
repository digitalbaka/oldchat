package com.oldchat.tv.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.oldchat.tv.databinding.ItemFileBinding
import java.io.File

data class FileEntry(
    val file: File,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val isImage: Boolean
)

class FileAdapter(private val onClick: (FileEntry) -> Unit) : RecyclerView.Adapter<FileAdapter.VH>() {

    private val items = ArrayList<FileEntry>()

    fun submit(list: List<FileEntry>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        return VH(ItemFileBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    inner class VH(private val b: ItemFileBinding) : RecyclerView.ViewHolder(b.root) {
        init {
            b.root.focusScale(1.02f)
        }

        fun bind(entry: FileEntry) {
            b.tvIcon.text = when {
                entry.isDir -> "📁"
                entry.isImage -> "🖼"
                else -> "📄"
            }
            b.tvName.text = entry.name
            b.tvMeta.text = if (entry.isDir) "文件夹" else formatSize(entry.size)
            b.root.setOnClickListener { onClick(entry) }
        }
    }
}
