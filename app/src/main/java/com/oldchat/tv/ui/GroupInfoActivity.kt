package com.oldchat.tv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.oldchat.tv.data.ApiException
import com.oldchat.tv.data.ChatRepo
import com.oldchat.tv.data.Db
import com.oldchat.tv.data.Session
import com.oldchat.tv.data.avatarMediaId
import com.oldchat.tv.data.avatarUrl
import com.oldchat.tv.data.displayName
import com.oldchat.tv.data.userId
import com.oldchat.tv.databinding.ActivityGroupInfoBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class GroupInfoActivity : AppCompatActivity() {

    companion object {
        fun start(context: Context, chatId: Long, title: String = "") {
            context.startActivity(
                Intent(context, GroupInfoActivity::class.java)
                    .putExtra("chat_id", chatId)
                    .putExtra("title", title)
            )
        }
    }

    private lateinit var b: ActivityGroupInfoBinding
    private var chatId = 0L
    private var initialTitle = ""
    private var dialog: JSONObject? = null
    private var groupInfo: JSONObject? = null
    private var members: List<JSONObject> = emptyList()
    private var online = 0
    private lateinit var memberAdapter: MemberAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        chatId = intent.getLongExtra("chat_id", 0)
        initialTitle = intent.getStringExtra("title").orEmpty()
        if (chatId <= 0) {
            finish()
            return
        }
        b = ActivityGroupInfoBinding.inflate(layoutInflater)
        setContentView(b.root)
        memberAdapter = MemberAdapter { row ->
            val uid = row.member.optLong("user_id", 0)
            if (uid > 0 && uid != Session.userId) {
                UserProfileActivity.start(this, uid)
            }
        }
        b.rvMembers.layoutManager = LinearLayoutManager(this)
        b.rvMembers.adapter = memberAdapter

        b.btnBack.setOnClickListener { finish() }
        b.btnShare.setOnClickListener { shareGroup() }
        b.btnJoin.setOnClickListener { joinGroup() }
        b.btnMute.setOnClickListener { toggleMute() }
        b.btnFold.setOnClickListener { toggleFold() }
        b.btnLeave.setOnClickListener {
            showConfirm("退出群聊", "确定退出该群聊吗？本地会话记录也会清除。", "退出") {
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) { ChatRepo.leaveGroup(chatId) }
                        toast("已退出群聊")
                        finish()
                    } catch (e: Exception) {
                        toast(e.message ?: "退出失败")
                    }
                }
            }
        }
        loadCache()
        refresh()
    }

    private fun loadCache() {
        lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) {
                Triple(ChatRepo.dialog(chatId), ChatRepo.cachedGroupInfo(chatId), Db.membersAll(chatId))
            }
            dialog = data.first
            groupInfo = data.second
            members = data.third
            renderHeader()
            renderMembers()
        }
    }

    private fun refresh() {
        lifecycleScope.launch {
            try {
                groupInfo = withContext(Dispatchers.IO) { ChatRepo.fetchGroupInfo(chatId) }
                dialog = ChatRepo.dialog(chatId)
                renderHeader()
            } catch (e: ApiException) {
                if (e.code != "UNAUTHORIZED") b.tvStatus.text = e.message
            } catch (_: Exception) {
            }
            try {
                members = withContext(Dispatchers.IO) { ChatRepo.loadMembers(chatId, force = true) }
                renderMembers()
            } catch (_: Exception) {
            }
            online = withContext(Dispatchers.IO) { ChatRepo.onlineCount(chatId) }
            renderHeader()
        }
    }

    private fun renderHeader() {
        val chat = groupInfo?.optJSONObject("chat") ?: dialog ?: JSONObject()
        val title = chat.optString("title")
            .ifBlank { dialog?.optString("title").orEmpty() }
            .ifBlank { initialTitle }
            .ifBlank { "群聊$chatId" }
        b.tvName.text = title
        val avatarId = chat.optLong("avatar_media_id", dialog?.optLong("avatar_media_id", 0) ?: 0)
        val avatarUrl = chat.optString("avatar_url").ifBlank { dialog?.optString("avatar_url").orEmpty() }
        b.ivAvatar.loadAvatar(avatarId, avatarUrl, title, chatId)

        val count = chat.optInt("member_count", dialog?.optInt("member_count", 0) ?: 0)
        val myRole = chat.optInt("my_role", groupInfo?.optInt("my_role", 0) ?: 0)
        b.tvMeta.text = buildString {
            append("群聊")
            if (count > 0) append(" · ").append(count).append("人")
            if (online > 0) append(" · ").append(online).append("在线")
            when (myRole) {
                2 -> append(" · 我是群主")
                1 -> append(" · 我是管理员")
            }
        }
        val announcement = chat.optString("announcement")
        if (announcement.isBlank()) {
            b.tvAnnouncement.visibility = View.GONE
        } else {
            b.tvAnnouncement.visibility = View.VISIBLE
            b.tvAnnouncement.text = "群公告：$announcement"
        }

        val joined = dialog != null && dialog?.optInt("type", 1) == 2
        b.btnJoin.visibility = if (joined) View.GONE else View.VISIBLE
        b.btnMute.visibility = if (joined) View.VISIBLE else View.GONE
        b.btnFold.visibility = if (joined) View.VISIBLE else View.GONE
        b.btnLeave.visibility = if (joined) View.VISIBLE else View.GONE
        b.btnMute.text = "免打扰：${if (dialog?.optBoolean("muted", false) == true) "开" else "关"}"
        b.btnFold.text = "折叠：${if (dialog?.optBoolean("folded", false) == true) "开" else "关"}"
        if (!joined) b.tvMembersEmpty.text = "加入群聊后可查看成员"
    }

    private fun renderMembers() {
        lifecycleScope.launch {
            val ids = members.map { it.optLong("user_id", 0) }.filter { it > 0 }
            val users = withContext(Dispatchers.IO) { Db.usersGet(ids) }
            val now = System.currentTimeMillis()
            val rows = members.map { m ->
                val uid = m.optLong("user_id", 0)
                val u = users[uid]
                val groupNick = m.optString("group_nick")
                val name = groupNick.ifBlank { u?.displayName() ?: "用户$uid" }
                val sub = buildString {
                    val uname = u?.optString("username").orEmpty()
                    if (uname.isNotBlank()) append(uname)
                    if (m.optLong("ban_until", 0) > now) {
                        if (isNotEmpty()) append(" · ")
                        append("禁言中")
                    }
                }
                MemberRow(
                    member = m,
                    user = u,
                    name = name,
                    sub = sub,
                    role = m.optInt("role", 0),
                    avatarMediaId = u?.avatarMediaId() ?: 0,
                    avatarUrl = u?.avatarUrl().orEmpty()
                )
            }.sortedWith(compareByDescending<MemberRow> { it.role }.thenBy { it.name })
            memberAdapter.submit(rows)
            if (rows.isEmpty()) {
                b.tvMembersEmpty.visibility = View.VISIBLE
                if (dialog == null) b.tvMembersEmpty.text = "加入群聊后可查看成员"
            } else {
                b.tvMembersEmpty.visibility = View.GONE
            }
        }
    }

    private fun joinGroup() {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { ChatRepo.joinGroup(chatId) }
                dialog = ChatRepo.dialog(chatId)
                if (dialog != null) {
                    b.tvStatus.text = "已加入群聊"
                    renderHeader()
                    refresh()
                } else {
                    b.tvStatus.text = "已提交加入申请，等待审核"
                    renderHeader()
                }
            } catch (e: ApiException) {
                b.tvStatus.text = e.message
            } catch (_: Exception) {
                b.tvStatus.text = "加入失败，请检查网络"
            }
        }
    }

    private fun toggleMute() {
        val muted = dialog?.optBoolean("muted", false) == true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { ChatRepo.setDialogSettings(chatId, !muted, null) }
                dialog = ChatRepo.dialog(chatId)
                renderHeader()
                toast(if (muted) "已取消免打扰" else "已设为免打扰")
            } catch (e: Exception) {
                toast(e.message ?: "操作失败")
            }
        }
    }

    private fun toggleFold() {
        val folded = dialog?.optBoolean("folded", false) == true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { ChatRepo.setDialogSettings(chatId, null, !folded) }
                dialog = ChatRepo.dialog(chatId)
                renderHeader()
                toast(if (folded) "已取消折叠" else "已折叠会话")
            } catch (e: Exception) {
                toast(e.message ?: "操作失败")
            }
        }
    }

    private fun shareGroup() {
        val chat = groupInfo?.optJSONObject("chat") ?: dialog ?: JSONObject()
        val title = chat.optString("title").ifBlank { initialTitle }.ifBlank { "群聊$chatId" }
        val count = chat.optInt("member_count", dialog?.optInt("member_count", 0) ?: 0)
        val card = JSONObject()
            .put("kind", "group")
            .put("group_id", chatId)
            .put("title", title)
            .put("member_count", count)
            .put("avatar_media_id", chat.optLong("avatar_media_id", dialog?.optLong("avatar_media_id", 0) ?: 0))
        val body = JSONObject().put("card", card).toString()
        lifecycleScope.launch {
            val dialogs = withContext(Dispatchers.IO) { Db.dialogsAll() }
            if (dialogs.isEmpty()) {
                toast("暂无可发送的会话")
                return@launch
            }
            val titles = dialogs.map { d -> d.optString("title").ifBlank { "会话${d.optLong("chat_id", 0)}" } }
            showActions("分享群名片到", titles) { which ->
                val target = dialogs[which].optLong("chat_id", 0)
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) { ChatRepo.sendMessage(target, 7, body) }
                        toast("群名片已发送")
                    } catch (e: Exception) {
                        toast(e.message ?: "发送失败")
                    }
                }
            }
        }
    }
}
