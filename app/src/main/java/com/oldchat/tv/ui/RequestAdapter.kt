package com.oldchat.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.oldchat.tv.data.avatarMediaId
import com.oldchat.tv.data.avatarUrl
import com.oldchat.tv.data.displayName
import com.oldchat.tv.databinding.ItemRequestBinding
import org.json.JSONObject

class RequestAdapter(private val onClick: (JSONObject) -> Unit) : RecyclerView.Adapter<RequestAdapter.VH>() {

    private val items = ArrayList<JSONObject>()

    fun submit(list: List<JSONObject>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        return VH(ItemRequestBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    inner class VH(private val b: ItemRequestBinding) : RecyclerView.ViewHolder(b.root) {
        init {
            b.root.focusScale(1.02f)
        }

        fun bind(request: JSONObject) {
            val user = request.optJSONObject("from_user") ?: JSONObject()
            val name = user.displayName()
            b.tvName.text = name
            b.tvSub.text = "请求加你为好友"
            b.tvTime.text = formatTime(request.optLong("created_at", 0))
            val status = request.optInt("status", 0)
            b.tvStatus.text = when (status) {
                1 -> "已同意"
                2 -> "已拒绝"
                else -> "待处理"
            }
            b.tvStatus.visibility = View.VISIBLE
            b.ivAvatar.loadAvatar(user.avatarMediaId(), user.avatarUrl(), name, 0)
            b.root.setOnClickListener { onClick(request) }
        }
    }
}
