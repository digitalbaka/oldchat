package com.oldchat.tv.ui

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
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
import coil.load
import com.oldchat.tv.R
import com.oldchat.tv.data.MediaKind
import com.oldchat.tv.data.MediaRepo
import com.oldchat.tv.data.MediaTypes
import com.oldchat.tv.data.MiniAppInfo
import com.oldchat.tv.data.OcMediaRef
import com.oldchat.tv.data.avatarMediaId
import com.oldchat.tv.data.avatarUrl
import com.oldchat.tv.data.displayName
import com.oldchat.tv.data.momentMiniAppOf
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
    private val onMiniApp: (JSONObject, MiniAppInfo, OcMediaRef?, Boolean) -> Unit,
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
            b.root.tag = m.optLong("id", 0)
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
            bindMiniApp(m)
            bindImages(m)
            bindActions(m)
            bindComments(m)
        }

        /**
         * 朋友圈小程序卡片（协议字段 `miniapp`）。
         * 字段与官方 Web 客户端一致：app_id / name / title / desc / icon / image / author / version_name。
         * 封面可能是视频（视频类小程序卡片），探测到视频就显示 ▶ 并在点击时走内置播放器。
         */
        private fun bindMiniApp(m: JSONObject) {
            b.llMiniapp.removeAllViews()
            val info = momentMiniAppOf(m)
            if (info == null) {
                b.llMiniapp.visibility = View.GONE
                return
            }
            b.llMiniapp.visibility = View.VISIBLE
            val ctx = b.root.context
            val momentId = m.optLong("id", 0)
            val appName = info.name.ifBlank { info.appId.ifBlank { "小程序" } }
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = ctx.dp(10) }
                setBackgroundResource(R.drawable.bg_item_focus)
                setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(12), ctx.dp(10))
                isFocusable = true
                isClickable = true
                focusScale(1.01f)
            }

            val header = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val icon = ImageView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(ctx.dp(30), ctx.dp(30))
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundResource(R.drawable.bg_avatar)
            }
            icon.loadCardImage(info.icon, 0)
            header.addView(icon)
            header.addView(TextView(ctx).apply {
                text = appName
                textSize = 13f
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply { marginStart = ctx.dp(8) }
            })
            if (info.version.isNotBlank()) {
                header.addView(TextView(ctx).apply {
                    text = "v${info.version}"
                    textSize = 11f
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                })
            }
            card.addView(header)

            card.addView(TextView(ctx).apply {
                text = info.title.ifBlank { appName }
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = ctx.dp(7) }
            })

            if (info.desc.isNotBlank()) {
                card.addView(TextView(ctx).apply {
                    text = info.desc
                    textSize = 13f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = ctx.dp(4) }
                })
            }

            var coverIsVideo = false
            val coverRef = mediaRefOfCardValue(info.image)
            if (coverRef != null) {
                val frame = FrameLayout(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        ctx.dp(160)
                    ).apply { topMargin = ctx.dp(8) }
                }
                val cover = ImageView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundResource(R.drawable.bg_image_placeholder)
                }
                cover.loadCardImage(info.image, 0)
                frame.addView(cover)
                val badge = TextView(ctx).apply {
                    text = "▶"
                    textSize = 26f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setBackgroundColor(0x66000000)
                    layoutParams = FrameLayout.LayoutParams(ctx.dp(54), ctx.dp(54), Gravity.CENTER)
                    visibility = View.GONE
                }
                frame.addView(badge)
                card.addView(frame)
                val owner = ctx.findActivity() as? LifecycleOwner
                owner?.lifecycleScope?.launch {
                    val file = runCatching { MediaRepo.file(coverRef.chatId, coverRef.mediaId, "thumb") }
                        .getOrNull() ?: return@launch
                    if (MediaTypes.kindOfFile(file) == MediaKind.VIDEO && b.root.tag == momentId) {
                        coverIsVideo = true
                        badge.visibility = View.VISIBLE
                    }
                }
            }

            card.addView(TextView(ctx).apply {
                text = "小程序 · $appName    详情 ›"
                textSize = 12f
                setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = ctx.dp(8) }
            })

            card.setOnClickListener {
                onMiniApp(m, info, coverRef, coverIsVideo)
            }
            b.llMiniapp.addView(card)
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

/** 小程序卡片里的 icon / image 可能是 ocmedia:// 引用、纯数字 media_id 或 http(s) 地址。 */
private fun mediaRefOfCardValue(raw: String): OcMediaRef? {
    if (raw.isBlank()) return null
    parseOcMedia(raw, 0)?.let { return it }
    val id = raw.toLongOrNull()
    return if (id != null && id > 0) OcMediaRef(0, id, "thumb") else null
}

private fun ImageView.loadCardImage(raw: String, chatId: Long) {
    if (raw.isBlank()) return
    val ref = parseOcMedia(raw, chatId)
    if (ref != null) {
        loadOcMedia(ref.chatId, ref.mediaId, "thumb")
        return
    }
    val id = raw.toLongOrNull()
    if (id != null && id > 0) {
        loadOcMedia(chatId, id, "thumb")
        return
    }
    if (raw.startsWith("http://") || raw.startsWith("https://")) {
        load(raw) {
            placeholder(R.drawable.bg_image_placeholder)
            error(R.drawable.bg_image_placeholder)
            crossfade(false)
        }
    }
}
