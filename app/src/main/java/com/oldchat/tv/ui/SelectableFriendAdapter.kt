package com.oldchat.tv.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.oldchat.tv.data.displayName
import com.oldchat.tv.data.userId
import com.oldchat.tv.databinding.ItemSelectableBinding
import org.json.JSONObject

class SelectableFriendAdapter(
    private val onToggle: (JSONObject) -> Unit
) : RecyclerView.Adapter<SelectableFriendAdapter.VH>() {

    private val items = ArrayList<JSONObject>()
    private val selected = LinkedHashSet<Long>()

    fun submit(list: List<JSONObject>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun selectedIds(): List<Long> = selected.toList()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        return VH(ItemSelectableBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    inner class VH(private val b: ItemSelectableBinding) : RecyclerView.ViewHolder(b.root) {
        init {
            b.root.focusScale(1.02f)
        }

        fun bind(friend: JSONObject) {
            val user = friend.optJSONObject("user") ?: JSONObject()
            val uid = user.userId()
            val remark = friend.optString("remark")
            val name = remark.ifBlank { user.displayName() }
            b.tvName.text = name
            b.tvSub.text = user.optString("username")
            b.cbSelected.isChecked = selected.contains(uid)
            b.ivAvatar.loadAvatar(
                user.optLong("avatar_media_id", 0),
                user.optString("avatar_url"),
                name,
                0
            )
            b.root.setOnClickListener {
                if (selected.contains(uid)) selected.remove(uid) else selected.add(uid)
                notifyItemChanged(bindingAdapterPosition)
                onToggle(friend)
            }
        }
    }
}
