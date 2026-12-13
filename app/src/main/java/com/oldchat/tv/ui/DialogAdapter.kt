package com.oldchat.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.oldchat.tv.databinding.ItemDialogBinding

data class DialogRow(
    val chatId: Long,
    val title: String,
    val preview: String,
    val time: Long,
    val unread: Int,
    val mentions: Int,
    val muted: Boolean,
    val pinned: Boolean,
    val isGroup: Boolean,
    val avatarMediaId: Long,
    val avatarUrl: String,
    val avatarChatId: Long,
    val peerUserId: Long
)

class DialogAdapter(
    private val onClick: (DialogRow) -> Unit,
    private val onLongClick: (DialogRow) -> Unit
) : RecyclerView.Adapter<DialogAdapter.VH>() {

    private val items = ArrayList<DialogRow>()

    fun submit(list: List<DialogRow>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemDialogBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    inner class VH(private val b: ItemDialogBinding) : RecyclerView.ViewHolder(b.root) {
        init {
            b.root.focusScale(1.02f)
        }

        fun bind(row: DialogRow) {
            b.tvTitle.text = row.title
            val prefix = buildString {
                if (row.pinned) append("[置顶] ")
                if (row.muted) append("[免打扰] ")
            }
            b.tvPreview.text = prefix + row.preview
            b.tvTime.text = formatTime(row.time)
            if (row.unread > 0) {
                b.tvUnread.visibility = View.VISIBLE
                b.tvUnread.text = if (row.mentions > 0) "@${row.unread}" else row.unread.toString()
            } else {
                b.tvUnread.visibility = View.GONE
            }
            b.ivAvatar.loadAvatar(row.avatarMediaId, row.avatarUrl, row.title, row.avatarChatId)
            b.root.setOnClickListener { onClick(row) }
            b.root.setOnLongClickListener {
                onLongClick(row)
                true
            }
        }
    }
}
