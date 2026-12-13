package com.oldchat.tv.ui

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.oldchat.tv.databinding.ItemGalleryImageBinding

data class GalleryImage(
    val uri: Uri,
    val name: String,
    val mime: String,
    val takenAt: Long
)

class GalleryAdapter(
    private val multiSelect: Boolean,
    private val maxSelect: Int,
    private val onClick: (GalleryImage) -> Unit,
    private val onSelectionChanged: () -> Unit
) : RecyclerView.Adapter<GalleryAdapter.VH>() {

    private val items = ArrayList<GalleryImage>()
    private val selected = LinkedHashSet<String>()

    fun submit(list: List<GalleryImage>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun selectedItems(): List<GalleryImage> = items.filter { selected.contains(it.uri.toString()) }

    fun selectionCount(): Int = selected.size

    fun toggleAll(list: List<GalleryImage>) {
        selected.clear()
        list.take(maxSelect).forEach { selected.add(it.uri.toString()) }
        notifyDataSetChanged()
        onSelectionChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        return VH(ItemGalleryImageBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    inner class VH(private val b: ItemGalleryImageBinding) : RecyclerView.ViewHolder(b.root) {
        init {
            b.root.focusScale(1.05f)
        }

        fun bind(image: GalleryImage) {
            b.ivThumb.load(image.uri) { crossfade(false) }
            val key = image.uri.toString()
            val checked = selected.contains(key)
            b.tvCheck.visibility = if (checked) View.VISIBLE else View.GONE
            b.root.setOnClickListener {
                if (multiSelect) {
                    if (selected.contains(key)) {
                        selected.remove(key)
                    } else {
                        if (selected.size >= maxSelect) {
                            b.root.context.toast("最多选择 $maxSelect 张")
                            return@setOnClickListener
                        }
                        selected.add(key)
                    }
                    notifyItemChanged(bindingAdapterPosition)
                    onSelectionChanged()
                } else {
                    onClick(image)
                }
            }
            if (!multiSelect) {
                b.root.setOnLongClickListener {
                    onClick(image)
                    true
                }
            }
        }
    }
}
