package com.oldchat.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.oldchat.tv.data.avatarMediaId
import com.oldchat.tv.data.avatarUrl
import com.oldchat.tv.databinding.ItemMemberBinding
import org.json.JSONObject

data class MemberRow(
    val member: JSONObject,
    val user: JSONObject?,
    val name: String,
    val sub: String,
    val role: Int,
    val avatarMediaId: Long,
    val avatarUrl: String
)

class MemberAdapter(private val onClick: (MemberRow) -> Unit) : RecyclerView.Adapter<MemberAdapter.VH>() {

    private val items = ArrayList<MemberRow>()

    fun submit(list: List<MemberRow>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        return VH(ItemMemberBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    inner class VH(private val b: ItemMemberBinding) : RecyclerView.ViewHolder(b.root) {
        init {
            b.root.focusScale(1.02f)
        }

        fun bind(row: MemberRow) {
            b.tvName.text = row.name
            b.tvSub.text = row.sub
            val roleText = when (row.role) {
                3 -> "群主"
                2 -> "管理员"
                else -> ""
            }
            if (roleText.isBlank()) {
                b.tvRole.visibility = View.GONE
            } else {
                b.tvRole.visibility = View.VISIBLE
                b.tvRole.text = roleText
            }
            b.ivAvatar.loadAvatar(row.avatarMediaId, row.avatarUrl, row.name, 0)
            b.root.setOnClickListener { onClick(row) }
        }
    }
}
