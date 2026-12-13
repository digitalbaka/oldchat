package com.oldchat.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.oldchat.tv.databinding.ItemFriendBinding

data class ContactItem(
    val userId: Long,
    val chatId: Long,
    val name: String,
    val sub: String,
    val avatarMediaId: Long,
    val avatarUrl: String,
    val avatarChatId: Long,
    val online: Boolean,
    val isGroup: Boolean,
    val tag: String
)

class ContactAdapter(
    private val onClick: (ContactItem) -> Unit,
    private val onLongClick: (ContactItem) -> Unit
) : RecyclerView.Adapter<ContactAdapter.VH>() {

    private val items = ArrayList<ContactItem>()

    fun submit(list: List<ContactItem>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        return VH(ItemFriendBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    inner class VH(private val b: ItemFriendBinding) : RecyclerView.ViewHolder(b.root) {
        init {
            b.root.focusScale(1.02f)
        }

        fun bind(item: ContactItem) {
            b.tvName.text = item.name
            b.tvSub.text = item.sub
            b.tvOnline.visibility = if (item.online) View.VISIBLE else View.GONE
            if (item.tag.isBlank()) {
                b.tvTag.visibility = View.GONE
            } else {
                b.tvTag.visibility = View.VISIBLE
                b.tvTag.text = item.tag
            }
            b.ivAvatar.loadAvatar(item.avatarMediaId, item.avatarUrl, item.name, item.avatarChatId)
            b.root.setOnClickListener { onClick(item) }
            b.root.setOnLongClickListener {
                onLongClick(item)
                true
            }
        }
    }
}
