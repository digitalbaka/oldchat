package com.oldchat.tv.ui

import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.oldchat.tv.R
import com.oldchat.tv.data.MediaKind
import com.oldchat.tv.data.MediaRepo
import com.oldchat.tv.data.MediaTypes
import com.oldchat.tv.data.avatarMediaId
import com.oldchat.tv.data.avatarUrl
import com.oldchat.tv.data.displayName
import com.oldchat.tv.data.momentVideoIndexes
import com.oldchat.tv.data.parseOcMedia
import com.oldchat.tv.data.userId
import com.oldchat.tv.data.visibilityText
import com.oldchat.tv.databinding.ItemMomentBinding
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class MomentAdapter(
    private val myUserId: Long,
    private val onAuthor: (JSONObject) -> Unit,
    private val onImage: (JSONObject, Int, Boolean) -> Unit,
    private val onLike: (JSONObject) -> Unit,
    private val onComment: (JSONObject) -> Unit,
    private val onDelete: (JSONObject) -> Unit,
    private val onReply: (JSONObject, JSONObject) -> Unit
) : RecyclerView.Adapter<MomentAdapter.VH>() {

    private val items = ArrayList<JSONObject>()

    fun submit(list: List<JSONObject>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun append(list: List<JSONObject>) {
        if (list.isEmpty()) return
        val start = items.size
        items.addAll(list)
        notifyItemRangeInserted(start, list.size)
    }

    fun update(moment: JSONObject?) {
        if (moment == null) return
        val id = moment.optLong("id", 0)
        val index = items.indexOfFirst { it.optLong("id", 0) == id }
        if (index >= 0) {
            items[index] = moment
            notifyItemChanged(index)
        }
    }

    fun remove(id: Long) {
        val index = items.indexOfFirst { it.optLong("id", 0) == id }
        if (index >= 0) {
            items.removeAt(index)
            notifyItemRemoved(index)
        }
    }

    fun itemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        return VH(ItemMomentBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    inner class VH(private val b: ItemMomentBinding) : RecyclerView.ViewHolder(b.root) {
        init {
            b.rowAuthor.focusScale(1.01f)
            b.btnLike.focusScale(1.04f)
            b.btnComment.focusScale(1.04f)
            b.btnDelete.focusScale(1.04f)
        }

        fun bind(m: JSONObject) {
            val ctx = b.root.context
            val author = m.optJSONObject("author") ?: JSONObject()
            val authorName = author.displayName()
            b.tvAuthor.text = authorName
            b.tvTime.text = formatTime(m.optLong("created_at", 0))
            b.ivAvatar.loadAvatar(author.avatarMediaId(), author.avatarUrl(), authorName, 0)
            val visibility = m.optInt("visibility", 0)
            b.tvVisibility.text = if (visibility == 0) "" else visibilityText(visibility)

            val body = m.optString("body")
            if (body.isBlank()) {
                b.tvBody.visibility = View.GONE
            } else {
                b.tvBody.visibility = View.VISIBLE
                b.tvBody.text = body
            }

            val location = m.optString("location")
            if (location.isBlank()) {
                b.tvLocation.visibility = View.GONE
            } else {
                b.tvLocation.visibility = View.VISIBLE
                b.tvLocation.text = "📍 $location"
            }

            b.rowAuthor.setOnClickListener { onAuthor(m) }
            bindImages(m)
            bindActions(m)
            bindComments(m)
        }

        private fun bindImages(m: JSONObject) {
            val ctx = b.root.context
            b.gridImages.removeAllViews()
            val refs = ArrayList<Triple<Long, Long, String>>()
            val mediaIds = m.optJSONArray("media_ids")
            if (mediaIds != null) {
                for (i in 0 until mediaIds.length()) {
                    val id = mediaIds.optLong(i, 0)
                    if (id > 0) refs.add(Triple(0L, id, "thumb"))
                }
            }
            if (refs.isEmpty()) {
                val urls = m.optJSONArray("media_urls")
                if (urls != null) {
                    for (i in 0 until urls.length()) {
                        val ref = parseOcMedia(urls.optString(i), 0) ?: continue
                        refs.add(Triple(ref.chatId, ref.mediaId, "thumb"))
                    }
                }
            }
            if (refs.isEmpty()) {
                b.gridImages.visibility = View.GONE
                return
            }
            b.gridImages.visibility = View.VISIBLE
            val videoHints = momentVideoIndexes(m)
            val size = ctx.dp(148)
            refs.take(9).forEachIndexed { index, ref ->
                val frame = FrameLayout(ctx).apply {
                    layoutParams = GridLayout.LayoutParams().apply {
                        width = size
                        height = size
                        setMargins(ctx.dp(3), ctx.dp(3), ctx.dp(3), ctx.dp(3))
                    }
                }
                val iv = ImageView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundResource(R.drawable.bg_image_placeholder)
                    isFocusable = true
                    isClickable = true
                    focusScale(1.05f)
                }
                val play = TextView(ctx).apply {
                    text = "▶"
                    textSize = 22f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setBackgroundColor(0x66000000)
                    layoutParams = FrameLayout.LayoutParams(ctx.dp(44), ctx.dp(44), Gravity.CENTER)
                    isFocusable = false
                    isClickable = false
                    visibility = if (videoHints.contains(index)) View.VISIBLE else View.GONE
                }
                frame.addView(iv)
                frame.addView(play)
                iv.loadOcMedia(ref.first, ref.second, ref.third)
                iv.setOnClickListener { onImage(m, index, play.visibility == View.VISIBLE) }
                // 朋友圈协议没有媒体类型字段：只有服务端显式标注或缩略图本身是视频容器时才打 ▶
                if (!videoHints.contains(index)) {
                    val owner = ctx.findActivity() as? LifecycleOwner
                    owner?.lifecycleScope?.launch {
                        val file = runCatching { MediaRepo.file(ref.first, ref.second, ref.third) }.getOrNull()
                        if (file != null && MediaTypes.kindOfFile(file) == MediaKind.VIDEO) {
                            play.visibility = View.VISIBLE
                        }
                    }
                }
                b.gridImages.addView(frame)
            }
        }

        private fun bindActions(m: JSONObject) {
            val liked = m.optBoolean("liked", false)
            val likeCount = m.optInt("like_count", 0)
            b.btnLike.text = if (liked) "已赞 $likeCount" else "赞 $likeCount"
            b.btnLike.setTextColor(
                ContextCompat.getColor(b.root.context, if (liked) R.color.accent else R.color.text_primary)
            )
            b.btnLike.setOnClickListener { onLike(m) }
            b.btnComment.text = "评论 ${m.optInt("comment_count", 0)}"
            b.btnComment.setOnClickListener { onComment(m) }
            val authorId = m.optJSONObject("author")?.userId() ?: 0
            if (authorId == myUserId && myUserId > 0) {
                b.btnDelete.visibility = View.VISIBLE
                b.btnDelete.setOnClickListener { onDelete(m) }
            } else {
                b.btnDelete.visibility = View.GONE
            }
        }

        private fun bindComments(m: JSONObject) {
            val ctx = b.root.context
            b.llComments.removeAllViews()
            val comments = m.optJSONArray("comments") ?: JSONArray()
            if (comments.length() == 0) return
            for (i in 0 until comments.length()) {
                val c = comments.optJSONObject(i) ?: continue
                val author = c.optJSONObject("author") ?: JSONObject()
                val name = author.displayName()
                val replyTo = c.optLong("reply_to_user_id", 0)
                val prefix = if (replyTo > 0 && replyTo != (m.optJSONObject("author")?.userId() ?: 0)) "回复：" else ""
                val tv = TextView(ctx).apply {
                    text = "$name：$prefix${c.optString("body")}"
                    textSize = 13f
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    setBackgroundResource(R.drawable.bg_item_focus)
                    setPadding(ctx.dp(10), ctx.dp(7), ctx.dp(10), ctx.dp(7))
                    gravity = Gravity.START
                    isFocusable = true
                    isClickable = true
                    typeface = Typeface.DEFAULT
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = ctx.dp(4) }
                    focusScale(1.01f)
                }
                tv.setOnClickListener { onReply(m, c) }
                b.llComments.addView(tv)
            }
        }
    }
}
