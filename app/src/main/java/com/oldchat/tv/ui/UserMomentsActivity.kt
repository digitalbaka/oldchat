package com.oldchat.tv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.oldchat.tv.data.ApiException
import com.oldchat.tv.data.MiniAppInfo
import com.oldchat.tv.data.MomentsRepo
import com.oldchat.tv.data.Session
import com.oldchat.tv.data.displayName
import com.oldchat.tv.data.momentMediaRefs
import com.oldchat.tv.data.userId
import com.oldchat.tv.databinding.ActivityUserMomentsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class UserMomentsActivity : AppCompatActivity() {

    companion object {
        fun start(context: Context, userId: Long, name: String) {
            context.startActivity(
                Intent(context, UserMomentsActivity::class.java)
                    .putExtra("user_id", userId)
                    .putExtra("name", name)
            )
        }
    }

    private lateinit var b: ActivityUserMomentsBinding
    private lateinit var adapter: MomentAdapter
    private var userId = 0L
    private var scope = ""
    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        userId = intent.getLongExtra("user_id", 0)
        val name = intent.getStringExtra("name").orEmpty()
        if (userId <= 0) {
            finish()
            return
        }
        scope = MomentsRepo.scopeUser(userId)
        b = ActivityUserMomentsBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.tvTitle.text = if (name.isBlank()) "朋友圈" else "$name 的朋友圈"
        b.btnBack.setOnClickListener { finish() }
        b.btnRefresh.setOnClickListener { load(true) }
        b.btnMore.setOnClickListener { loadMore() }

        adapter = MomentAdapter(
            myUserId = Session.userId,
            onAuthor = { m ->
                val authorId = m.optJSONObject("author")?.userId() ?: 0
                if (authorId > 0 && authorId != Session.userId) {
                    UserProfileActivity.start(this, authorId)
                }
            },
            onImage = { m, index, isVideo ->
                val ref = momentMediaRefs(m).getOrNull(index)
                if (ref != null) {
                    if (isVideo) {
                        VideoDialog(
                            host = this@UserMomentsActivity,
                            chatId = ref.chatId,
                            mediaId = ref.mediaId,
                            title = "朋友圈视频",
                            fileName = "",
                            isAudio = false
                        ).show()
                    } else {
                        ImageViewActivity.start(
                            this@UserMomentsActivity,
                            ref.chatId,
                            ref.mediaId,
                            allowVideoSniff = true
                        )
                    }
                }
            },
            onMiniApp = { _, info, coverRef, coverIsVideo ->
                when {
                    coverRef != null && coverIsVideo -> VideoDialog(
                        host = this@UserMomentsActivity,
                        chatId = coverRef.chatId,
                        mediaId = coverRef.mediaId,
                        title = info.title.ifBlank { info.displayName },
                        fileName = "",
                        isAudio = false
                    ).show()
                    coverRef != null -> ImageViewActivity.start(
                        this@UserMomentsActivity,
                        coverRef.chatId,
                        coverRef.mediaId,
                        allowVideoSniff = true
                    )
                    else -> showMiniAppCard(info)
                }
            },
            onLike = { m ->
                lifecycleScope.launch {
                    try {
                        val updated = withContext(Dispatchers.IO) { MomentsRepo.like(m.optLong("id", 0)) }
                        adapter.update(updated)
                    } catch (e: Exception) {
                        toast(e.message ?: "操作失败")
                    }
                }
            },
            onComment = { m -> comment(m, 0, "评论") },
            onDelete = { m ->
                showConfirm("删除动态", "确定删除这条朋友圈吗？") {
                    lifecycleScope.launch {
                        try {
                            withContext(Dispatchers.IO) { MomentsRepo.delete(m.optLong("id", 0)) }
                            load(true)
                        } catch (e: Exception) {
                            toast(e.message ?: "删除失败")
                        }
                    }
                }
            },
            onReply = { m, comment ->
                val author = comment.optJSONObject("author") ?: JSONObject()
                comment(m, author.userId(), "回复 ${author.displayName()}")
            }
        )
        b.rvMoments.layoutManager = LinearLayoutManager(this)
        b.rvMoments.adapter = adapter

        lifecycleScope.launch {
            val cached = withContext(Dispatchers.IO) { MomentsRepo.cached(scope) }
            if (cached.isNotEmpty()) {
                adapter.submit(cached)
                b.tvEmpty.visibility = View.GONE
                b.btnMore.isEnabled = true
            } else {
                load(false)
            }
        }
    }

    private fun load(refresh: Boolean) {
        if (loading) return
        loading = true
        b.btnMore.isEnabled = false
        b.btnMore.text = if (refresh) "刷新中…" else "加载中…"
        lifecycleScope.launch {
            try {
                val list = withContext(Dispatchers.IO) { MomentsRepo.load(scope, userId, refresh) }
                adapter.submit(list)
                b.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                val hasMore = MomentsRepo.canLoadMore(scope)
                b.btnMore.isEnabled = hasMore
                b.btnMore.text = if (hasMore) "加载更多" else "没有更多了"
            } catch (e: ApiException) {
                if (e.code != "UNAUTHORIZED") toast(e.message)
                b.btnMore.isEnabled = true
                b.btnMore.text = "加载更多"
            } catch (_: Exception) {
                toast("加载失败，请检查网络")
                b.btnMore.isEnabled = true
                b.btnMore.text = "加载更多"
            } finally {
                loading = false
            }
        }
    }

    private fun loadMore() {
        if (loading) return
        loading = true
        b.btnMore.isEnabled = false
        b.btnMore.text = "加载中…"
        lifecycleScope.launch {
            try {
                val pair = withContext(Dispatchers.IO) { MomentsRepo.loadMore(scope, userId) }
                adapter.append(pair.first)
                b.btnMore.isEnabled = pair.second
                b.btnMore.text = if (pair.second) "加载更多" else "没有更多了"
            } catch (e: Exception) {
                toast(e.message ?: "加载失败")
                b.btnMore.isEnabled = true
                b.btnMore.text = "加载更多"
            } finally {
                loading = false
            }
        }
    }

    private fun showMiniAppCard(info: MiniAppInfo) {
        val text = buildString {
            append(info.title.ifBlank { info.displayName })
            append("\n\n小程序：")
            append(info.name.ifBlank { info.appId.ifBlank { "未知" } })
            if (info.appId.isNotBlank()) append("（").append(info.appId).append("）")
            if (info.author.isNotBlank()) append("\n开发者：").append(info.author)
            if (info.version.isNotBlank()) append("\n版本：").append(info.version)
            if (info.desc.isNotBlank()) append("\n\n").append(info.desc)
            append("\n\n电视版仅展示小程序卡片，不提供小程序容器。")
        }
        AlertDialog.Builder(this)
            .setTitle("小程序卡片")
            .setMessage(text)
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun comment(moment: JSONObject, replyToUserId: Long, title: String) {
        showInputDialog(title, "", "说点什么…") { text ->
            if (text.isBlank()) return@showInputDialog
            lifecycleScope.launch {
                try {
                    val updated = withContext(Dispatchers.IO) {
                        MomentsRepo.comment(moment.optLong("id", 0), replyToUserId, text)
                    }
                    adapter.update(updated)
                } catch (e: Exception) {
                    toast(e.message ?: "评论失败")
                }
            }
        }
    }
}
