package com.oldchat.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.oldchat.tv.R
import com.oldchat.tv.data.avatarMediaId
import com.oldchat.tv.data.avatarUrl
import com.oldchat.tv.data.cardInfoOf
import com.oldchat.tv.data.displayName
import com.oldchat.tv.data.fileInfoOf
import com.oldchat.tv.data.mediaRefOf
import com.oldchat.tv.data.messageIsVideo
import com.oldchat.tv.data.miniAppInfoOf
import com.oldchat.tv.data.moneyText
import com.oldchat.tv.data.parseMessageBody
import com.oldchat.tv.data.redPacketInfoOf
import com.oldchat.tv.data.redPacketText
import com.oldchat.tv.data.voiceDuration
import com.oldchat.tv.databinding.ItemMessageLeftBinding
import com.oldchat.tv.databinding.ItemMessageRightBinding
import com.oldchat.tv.databinding.ItemMessageSystemBinding
import org.json.JSONObject

class MessageAdapter(
    private val myUserId: Long,
    private var isGroup: Boolean,
    private val chatId: Long,
    private val onClick: (JSONObject) -> Unit,
    private val onLongClick: (JSONObject) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val items = ArrayList<JSONObject>()
    private var users: Map<Long, JSONObject> = emptyMap()

    fun submit(list: List<JSONObject>, usersMap: Map<Long, JSONObject>) {
        items.clear()
        items.addAll(list)
        users = usersMap
        notifyDataSetChanged()
    }

    fun replaceUsers(map: Map<Long, JSONObject>) {
        users = map
        notifyDataSetChanged()
    }

    fun setGroup(group: Boolean) {
        if (isGroup == group) return
        isGroup = group
        notifyDataSetChanged()
    }

    fun append(message: JSONObject) {
        val seq = message.optLong("seq", 0)
        val index = items.indexOfFirst { it.optLong("seq", 0) == seq }
        if (index >= 0) {
            items[index] = message
            notifyItemChanged(index)
        } else {
            items.add(message)
            notifyItemInserted(items.size - 1)
        }
    }

    fun appendAll(list: List<JSONObject>) {
        if (list.isEmpty()) return
        var added = false
        list.forEach { message ->
            val seq = message.optLong("seq", 0)
            if (items.none { it.optLong("seq", 0) == seq }) {
                items.add(message)
                added = true
            }
        }
        if (added) {
            items.sortBy { it.optLong("seq", 0) }
            notifyDataSetChanged()
        }
    }

    fun prepend(list: List<JSONObject>) {
        if (list.isEmpty()) return
        val existing = items.map { it.optLong("seq", 0) }.toHashSet()
        val fresh = list.filter { !existing.contains(it.optLong("seq", 0)) }.sortedBy { it.optLong("seq", 0) }
        if (fresh.isEmpty()) return
        items.addAll(0, fresh)
        notifyDataSetChanged()
    }

    fun update(message: JSONObject) {
        val seq = message.optLong("seq", 0)
        val index = items.indexOfFirst { it.optLong("seq", 0) == seq }
        if (index >= 0) {
            items[index] = message
            notifyItemChanged(index)
        }
    }

    fun firstSeq(): Long = items.firstOrNull()?.optLong("seq", 0) ?: 0
    fun lastSeq(): Long = items.lastOrNull()?.optLong("seq", 0) ?: 0
    fun loadedCount(): Int = items.size

    override fun getItemViewType(position: Int): Int {
        val m = items[position]
        if (m.optInt("type", 1) == 6) return 0
        return if (m.optLong("sender_id", 0) == myUserId) 2 else 1
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            0 -> SystemVH(ItemMessageSystemBinding.inflate(inflater, parent, false))
            2 -> MessageVH(ItemMessageRightBinding.inflate(inflater, parent, false).root, true)
            else -> MessageVH(ItemMessageLeftBinding.inflate(inflater, parent, false).root, false)
        }
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val message = items[position]
        when (holder) {
            is SystemVH -> holder.bind(message)
            is MessageVH -> holder.bind(message)
        }
    }

    inner class SystemVH(private val b: ItemMessageSystemBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(message: JSONObject) {
            b.tvSystem.text = if (message.optBoolean("deleted", false)) "该消息已撤回" else message.optString("body")
        }
    }

    inner class MessageVH(root: View, private val right: Boolean) : RecyclerView.ViewHolder(root) {
        private val v = MsgViews(root)

        init {
            root.isFocusable = true
            root.isClickable = true
            root.focusScale(1.02f)
        }

        fun bind(message: JSONObject) {
            bindContent(v, message, right)
            itemView.setOnClickListener { onClick(message) }
            itemView.setOnLongClickListener {
                onLongClick(message)
                true
            }
        }
    }

    private fun bindContent(v: MsgViews, m: JSONObject, right: Boolean) {
        val senderId = m.optLong("sender_id", 0)
        val user = users[senderId]
        val name = user?.displayName() ?: if (senderId > 0) "用户$senderId" else "系统"
        v.avatar.loadAvatar(
            user?.avatarMediaId() ?: 0,
            user?.avatarUrl().orEmpty(),
            name,
            0
        )
        v.tvSender.text = name
        v.tvSender.visibility = if (!right && isGroup) View.VISIBLE else View.GONE
        v.tvTime.text = formatTime(m.optLong("created_at", 0))

        v.tvQuote.visibility = View.GONE
        v.tvText.visibility = View.GONE
        v.ivImage.visibility = View.GONE
        v.tvFileCard.visibility = View.GONE
        v.llVoiceCard.visibility = View.GONE
        v.llRedPacket.visibility = View.GONE
        v.llCard.visibility = View.GONE
        v.llMiniapp.visibility = View.GONE
        v.tvText.alpha = 1f

        if (m.optBoolean("deleted", false)) {
            v.tvText.visibility = View.VISIBLE
            v.tvText.text = "该消息已撤回"
            v.tvText.alpha = 0.55f
            return
        }

        when (m.optInt("type", 1)) {
            1 -> {
                val parsed = parseMessageBody(1, m.optString("body"))
                v.tvText.visibility = View.VISIBLE
                v.tvText.text = parsed.text.ifBlank { " " }
                val quote = parsed.quote
                if (quote != null) {
                    v.tvQuote.visibility = View.VISIBLE
                    val who = quote.senderName.ifBlank { "消息" }
                    v.tvQuote.text = "引用 $who：${quote.text.take(40)}"
                }
            }
            2 -> {
                val mediaId = mediaRefOf(m, chatId)?.mediaId ?: 0
                if (messageIsVideo(m)) {
                    v.tvText.visibility = View.VISIBLE
                    v.tvText.text = "▶ 视频，点击播放"
                }
                if (mediaId > 0) {
                    v.ivImage.visibility = View.VISIBLE
                    v.ivImage.loadOcMedia(chatId, mediaId, "thumb")
                } else if (v.tvText.visibility != View.VISIBLE) {
                    v.tvText.visibility = View.VISIBLE
                    v.tvText.text = "[图片]"
                }
            }
            3 -> {
                v.llVoiceCard.visibility = View.VISIBLE
                val seconds = voiceDuration(m)
                v.tvVoice.text = if (seconds > 0) "语音 ${formatDuration(seconds)}" else "语音"
            }
            4 -> {
                val info = fileInfoOf(m)
                v.tvFileCard.visibility = View.VISIBLE
                val expired = info.expiresAt > 0 && System.currentTimeMillis() > info.expiresAt
                val video = messageIsVideo(m)
                v.tvFileCard.text = buildString {
                    append(if (video) "▶ 视频：" else "文件：").append(info.name)
                    if (info.size > 0) append("\n").append(formatSize(info.size))
                    if (expired) append("\n已过期")
                }
            }
            5 -> {
                v.llRedPacket.visibility = View.VISIBLE
                val info = redPacketInfoOf(m)
                v.tvRedPacket.text = if (info != null) {
                    buildString {
                        if (info.greeting.isNotBlank()) append(info.greeting).append("\n")
                        val money = moneyText(info.amount)
                        if (money.isNotBlank()) append(money)
                        if (info.count > 0) {
                            if (money.isNotBlank()) append(" · ")
                            append(info.count).append("个")
                        }
                    }.ifBlank { "点击查看红包" }
                } else {
                    redPacketText(m).ifBlank { "点击查看红包" }
                }
            }
            7 -> {
                val card = cardInfoOf(m.optString("body"))
                v.llCard.visibility = View.VISIBLE
                v.tvCardName.text = card?.name?.ifBlank { "名片" } ?: "名片"
                v.tvCardSub.text = if (card?.kind == "group") "群聊名片" else "用户名片"
            }
            8 -> {
                val mini = miniAppInfoOf(m.optString("body"))
                v.llMiniapp.visibility = View.VISIBLE
                v.tvMiniappName.text = mini?.title?.ifBlank { "小程序" } ?: "小程序"
                v.tvMiniappSub.text = (mini?.desc.orEmpty().ifBlank { mini?.appId.orEmpty() }) + "（仅展示）"
            }
            else -> {
                v.tvText.visibility = View.VISIBLE
                v.tvText.text = m.optString("body")
            }
        }
    }

    private class MsgViews(root: View) {
        val avatar: ImageView = root.findViewById(R.id.iv_avatar)
        val tvSender: TextView = root.findViewById(R.id.tv_sender)
        val tvTime: TextView = root.findViewById(R.id.tv_time)
        val tvQuote: TextView = root.findViewById(R.id.tv_quote)
        val tvText: TextView = root.findViewById(R.id.tv_text)
        val ivImage: ImageView = root.findViewById(R.id.iv_image)
        val tvFileCard: TextView = root.findViewById(R.id.tv_file_card)
        val llVoiceCard: View = root.findViewById(R.id.ll_voice_card)
        val tvVoice: TextView = root.findViewById(R.id.tv_voice)
        val llRedPacket: View = root.findViewById(R.id.ll_red_packet)
        val tvRedPacket: TextView = root.findViewById(R.id.tv_red_packet)
        val llCard: View = root.findViewById(R.id.ll_card)
        val tvCardName: TextView = root.findViewById(R.id.tv_card_name)
        val tvCardSub: TextView = root.findViewById(R.id.tv_card_sub)
        val llMiniapp: View = root.findViewById(R.id.ll_miniapp)
        val tvMiniappName: TextView = root.findViewById(R.id.tv_miniapp_name)
        val tvMiniappSub: TextView = root.findViewById(R.id.tv_miniapp_sub)
    }
}
