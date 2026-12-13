package com.oldchat.tv.ui

import android.app.ProgressDialog
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.oldchat.tv.data.ChatRepo
import com.oldchat.tv.data.Db
import com.oldchat.tv.data.FriendRepo
import com.oldchat.tv.databinding.ActivityCreateGroupBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CreateGroupActivity : AppCompatActivity() {

    private lateinit var b: ActivityCreateGroupBinding
    private lateinit var adapter: SelectableFriendAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityCreateGroupBinding.inflate(layoutInflater)
        setContentView(b.root)
        adapter = SelectableFriendAdapter {
            b.tvStatus.text = "已选 ${adapter.selectedIds().size} 人"
        }
        b.rvFriends.layoutManager = LinearLayoutManager(this)
        b.rvFriends.adapter = adapter
        b.btnBack.setOnClickListener { finish() }
        b.btnCreate.setOnClickListener { create() }
        loadFriends()
    }

    private fun loadFriends() {
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) { FriendRepo.cached() }
            adapter.submit(list)
            b.tvStatus.text = "已选 0 人"
            if (list.isEmpty()) {
                lifecycleScope.launch {
                    runCatching {
                        val fresh = withContext(Dispatchers.IO) { FriendRepo.refresh() }
                        adapter.submit(fresh)
                    }
                }
            }
        }
    }

    private fun create() {
        val title = b.etTitle.text.toString().trim()
        val ids = adapter.selectedIds()
        if (title.isBlank()) {
            toast("请输入群名称")
            return
        }
        if (ids.isEmpty()) {
            toast("请至少选择一位好友")
            return
        }
        val pd = ProgressDialog(this).apply {
            setMessage("正在创建群聊…")
            setCancelable(false)
            show()
        }
        lifecycleScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { ChatRepo.createGroup(title, ids) }
                val chatId = r.optJSONObject("chat")?.optLong("chat_id", 0) ?: 0
                if (chatId > 0) {
                    ChatActivity.start(this@CreateGroupActivity, chatId)
                    finish()
                } else {
                    toast("创建成功但未返回会话")
                }
            } catch (e: Exception) {
                toast(e.message ?: "创建失败")
            } finally {
                pd.dismiss()
            }
        }
    }
}
