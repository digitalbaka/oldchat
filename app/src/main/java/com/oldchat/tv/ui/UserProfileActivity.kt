package com.oldchat.tv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.oldchat.tv.R
import com.oldchat.tv.data.Api
import com.oldchat.tv.data.ApiException
import com.oldchat.tv.data.ChatRepo
import com.oldchat.tv.data.Db
import com.oldchat.tv.data.FriendRepo
import com.oldchat.tv.data.Session
import com.oldchat.tv.data.avatarMediaId
import com.oldchat.tv.data.avatarUrl
import com.oldchat.tv.data.displayName
import com.oldchat.tv.databinding.ActivityUserProfileBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class UserProfileActivity : AppCompatActivity() {

    companion object {
        fun start(context: Context, userId: Long) {
            context.startActivity(Intent(context, UserProfileActivity::class.java).putExtra("user_id", userId))
        }
    }

    private lateinit var b: ActivityUserProfileBinding
    private var userId = 0L
    private var user: JSONObject? = null
    private var friend: JSONObject? = null
    private var requestSent = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        userId = intent.getLongExtra("user_id", 0)
        if (userId <= 0) {
            finish()
            return
        }
        b = ActivityUserProfileBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.btnBack.setOnClickListener { finish() }
        b.btnMessage.setOnClickListener { openChat() }
        b.btnAdd.setOnClickListener { addFriend() }
        b.btnRemark.setOnClickListener { setRemark() }
        b.btnMoments.setOnClickListener {
            UserMomentsActivity.start(this, userId, user?.displayName() ?: "TA")
        }
        b.btnSendCard.setOnClickListener { sendCard() }
        loadCache()
        refreshProfile()
    }

    private fun loadCache() {
        lifecycleScope.launch {
            val pair = withContext(Dispatchers.IO) { Db.userGet(userId) to Db.friendGet(userId) }
            if (user == null) user = pair.first
            friend = pair.second
            render()
        }
    }

    private fun refreshProfile() {
        lifecycleScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { Api.usersProfile(userId) }
                val u = r.optJSONObject("user") ?: r
                if (u.optLong("user_id", 0) > 0) {
                    if (r.has("is_friend")) u.put("is_friend", r.optBoolean("is_friend", false))
                    if (r.has("request_status")) u.put("request_status", r.optInt("request_status", 0))
                    Db.userPut(u)
                    user = u
                    if (u.optBoolean("is_friend", false) && friend == null) {
                        friend = withContext(Dispatchers.IO) { Db.friendGet(userId) }
                    }
                    render()
                }
            } catch (e: ApiException) {
                if (e.code != "UNAUTHORIZED") b.tvStatus.text = e.message
            } catch (_: Exception) {
            }
        }
    }

    private fun render() {
        val u = user ?: return
        val name = friend?.optString("remark")?.takeIf { it.isNotBlank() } ?: u.displayName()
        b.tvName.text = name
        b.tvUsername.text = u.optString("username")
        b.tvUid.text = buildString {
            val code = u.optString("uid_code")
            if (code.isNotBlank()) append(code)
            val id = u.optLong("user_id", 0)
            if (id > 0) {
                if (isNotEmpty()) append(" · ")
                append("ID ").append(id)
            }
        }
        val title = u.optString("title")
        b.tvTitle.text = title
        b.tvTitle.visibility = if (title.isBlank()) View.GONE else View.VISIBLE
        val bio = u.optString("bio")
        b.tvBio.text = bio
        b.tvBio.visibility = if (bio.isBlank()) View.GONE else View.VISIBLE
        b.ivAvatar.loadAvatar(u.avatarMediaId(), u.avatarUrl(), name, 0)
        b.tvStats.text = buildString {
            val reputation = u.optInt("reputation", 0)
            if (reputation > 0) append("声望 ").append(reputation)
            val titles = u.optJSONArray("titles")
            if (titles != null && titles.length() > 0) {
                if (isNotEmpty()) append(" · ")
                val names = ArrayList<String>()
                for (i in 0 until titles.length()) {
                    val t = titles.optJSONObject(i)
                    if (t != null) names.add(t.optString("name"))
                    else names.add(titles.optString(i))
                }
                append(names.filter { it.isNotBlank() }.joinToString(" / "))
            }
        }

        val isSelf = userId == Session.userId
        val isFriend = friend != null || u.optBoolean("is_friend", false)
        b.btnAdd.visibility = if (!isSelf && !isFriend) View.VISIBLE else View.GONE
        b.btnRemark.visibility = if (isFriend && !isSelf) View.VISIBLE else View.GONE
        b.btnMessage.visibility = if (!isSelf) View.VISIBLE else View.GONE
        b.tvStatus.text = when {
            isSelf -> "这是你自己"
            isFriend -> "已是好友"
            requestSent -> "好友申请已发送"
            else -> ""
        }
    }

    private fun openChat() {
        lifecycleScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { ChatRepo.openDirect(userId) }
                val chatId = r.optJSONObject("chat")?.optLong("chat_id", 0) ?: 0
                if (chatId > 0) ChatActivity.start(this@UserProfileActivity, chatId)
            } catch (e: ApiException) {
                b.tvStatus.text = e.message
            } catch (_: Exception) {
                b.tvStatus.text = "打开会话失败"
            }
        }
    }

    private fun addFriend() {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { FriendRepo.sendRequest(userId) }
                b.tvStatus.text = "好友申请已发送"
                b.btnAdd.visibility = View.GONE
                requestSent = true
                user?.put("request_status", 0)
            } catch (e: ApiException) {
                b.tvStatus.text = e.message
            } catch (_: Exception) {
                b.tvStatus.text = "发送失败，请检查网络"
            }
        }
    }

    private fun setRemark() {
        val current = friend?.optString("remark").orEmpty()
        showInputDialog("设置备注", current, "备注名") { remark ->
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) { FriendRepo.remark(userId, remark) }
                    friend = withContext(Dispatchers.IO) { Db.friendGet(userId) }
                    render()
                    toast("备注已更新")
                } catch (e: Exception) {
                    toast(e.message ?: "设置失败")
                }
            }
        }
    }

    private fun sendCard() {
        val u = user ?: return
        val name = friend?.optString("remark")?.takeIf { it.isNotBlank() } ?: u.displayName()
        val card = JSONObject()
            .put("kind", "user")
            .put("user_id", userId)
            .put("username", u.optString("username"))
            .put("nickname", name)
            .put("avatar_media_id", u.optLong("avatar_media_id", 0))
        val body = JSONObject().put("card", card).toString()
        lifecycleScope.launch {
            val dialogs = withContext(Dispatchers.IO) { Db.dialogsAll() }
            if (dialogs.isEmpty()) {
                toast("暂无可发送的会话")
                return@launch
            }
            val titles = dialogs.map { d ->
                d.optString("title").ifBlank { "会话${d.optLong("chat_id", 0)}" }
            }
            showActions("发送名片到", titles) { which ->
                val targetChat = dialogs[which].optLong("chat_id", 0)
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) { ChatRepo.sendMessage(targetChat, 7, body) }
                        toast("名片已发送")
                    } catch (e: Exception) {
                        toast(e.message ?: "发送失败")
                    }
                }
            }
        }
    }
}
