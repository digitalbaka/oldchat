package com.oldchat.tv.ui

import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.oldchat.tv.data.Api
import com.oldchat.tv.data.ApiException
import com.oldchat.tv.data.ChatRepo
import com.oldchat.tv.data.Db
import com.oldchat.tv.data.FriendRepo
import com.oldchat.tv.data.Session
import com.oldchat.tv.data.avatarMediaId
import com.oldchat.tv.data.avatarUrl
import com.oldchat.tv.data.displayName
import com.oldchat.tv.databinding.ActivityAddFriendBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class AddFriendActivity : AppCompatActivity() {

    private lateinit var b: ActivityAddFriendBinding
    private var resultUser: JSONObject? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityAddFriendBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.btnBack.setOnClickListener { finish() }
        b.btnSearch.setOnClickListener { search() }
        b.etQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                search()
                true
            } else {
                false
            }
        }
        b.btnResultProfile.setOnClickListener {
            resultUser?.optLong("user_id", 0)?.takeIf { it > 0 }?.let { UserProfileActivity.start(this, it) }
        }
        b.btnResultAdd.setOnClickListener { addFriend() }
        b.btnResultMessage.setOnClickListener { openChat() }
        b.etQuery.requestFocus()
    }

    private fun search() {
        val q = b.etQuery.text.toString().trim()
        if (q.isBlank()) {
            b.tvStatus.text = "请输入用户名、USR 号或数字 ID"
            return
        }
        b.tvStatus.text = "搜索中…"
        b.llResult.visibility = View.GONE
        lifecycleScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { Api.usersFind(q) }
                val u = r.optJSONObject("user") ?: r.takeIf { it.optLong("user_id", 0) > 0 }
                if (u == null || u.optLong("user_id", 0) <= 0) {
                    b.tvStatus.text = "未找到用户"
                    b.llResult.visibility = View.GONE
                    return@launch
                }
                Db.userPut(u)
                resultUser = u
                render(u)
                b.tvStatus.text = ""
            } catch (e: ApiException) {
                b.tvStatus.text = if (e.code == "USER_NOT_FOUND") "未找到用户" else e.message
            } catch (_: Exception) {
                b.tvStatus.text = "搜索失败，请检查网络"
            }
        }
    }

    private fun render(u: JSONObject) {
        val name = u.displayName()
        b.ivAvatar.loadAvatar(u.avatarMediaId(), u.avatarUrl(), name, 0)
        b.tvName.text = name
        b.tvSub.text = buildString {
            val username = u.optString("username")
            if (username.isNotBlank()) append(username)
            val code = u.optString("uid_code")
            if (code.isNotBlank()) {
                if (isNotEmpty()) append(" · ")
                append(code)
            }
            if (u.optBoolean("is_friend", false)) {
                if (isNotEmpty()) append(" · ")
                append("已是好友")
            }
        }
        b.llResult.visibility = View.VISIBLE
        b.btnResultAdd.visibility = if (u.optBoolean("is_friend", false) || u.optLong("user_id", 0) == Session.userId) View.GONE else View.VISIBLE
    }

    private fun addFriend() {
        val u = resultUser ?: return
        val id = u.optLong("user_id", 0)
        if (id <= 0) return
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { FriendRepo.sendRequest(id) }
                b.tvStatus.text = "好友申请已发送"
                b.btnResultAdd.visibility = View.GONE
            } catch (e: ApiException) {
                b.tvStatus.text = e.message
            } catch (_: Exception) {
                b.tvStatus.text = "发送失败，请检查网络"
            }
        }
    }

    private fun openChat() {
        val u = resultUser ?: return
        val id = u.optLong("user_id", 0)
        if (id <= 0) return
        lifecycleScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { ChatRepo.openDirect(id) }
                val chatId = r.optJSONObject("chat")?.optLong("chat_id", 0) ?: 0
                if (chatId > 0) {
                    ChatActivity.start(this@AddFriendActivity, chatId)
                    finish()
                }
            } catch (e: ApiException) {
                b.tvStatus.text = e.message
            } catch (_: Exception) {
                b.tvStatus.text = "打开会话失败"
            }
        }
    }
}
