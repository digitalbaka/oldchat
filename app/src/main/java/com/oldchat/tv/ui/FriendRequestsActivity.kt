package com.oldchat.tv.ui

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.oldchat.tv.data.ApiException
import com.oldchat.tv.data.FriendRepo
import com.oldchat.tv.databinding.ActivityFriendRequestsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FriendRequestsActivity : AppCompatActivity() {

    private lateinit var b: ActivityFriendRequestsBinding
    private lateinit var adapter: RequestAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityFriendRequestsBinding.inflate(layoutInflater)
        setContentView(b.root)
        adapter = RequestAdapter { request ->
            val status = request.optInt("status", 0)
            if (status != 0) {
                request.optJSONObject("from_user")?.optLong("user_id", 0)?.takeIf { it > 0 }
                    ?.let { UserProfileActivity.start(this, it) }
            } else {
                showActions("好友申请", listOf("同意", "拒绝")) { which ->
                    respond(request, which == 0)
                }
            }
        }
        b.rvRequests.layoutManager = LinearLayoutManager(this)
        b.rvRequests.adapter = adapter
        b.btnBack.setOnClickListener { finish() }
        loadCache()
        refresh()
    }

    private fun loadCache() {
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) { FriendRepo.cachedRequests() }
            adapter.submit(list)
            b.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun refresh() {
        lifecycleScope.launch {
            try {
                val list = withContext(Dispatchers.IO) { FriendRepo.refreshRequests() }
                adapter.submit(list)
                b.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            } catch (e: ApiException) {
                if (e.code != "UNAUTHORIZED") toast(e.message)
            } catch (_: Exception) {
                toast("加载失败，请检查网络")
            }
        }
    }

    private fun respond(request: org.json.JSONObject, accept: Boolean) {
        val id = request.optLong("id", 0)
        if (id <= 0) return
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { FriendRepo.respond(id, accept) }
                toast(if (accept) "已同意好友申请" else "已拒绝好友申请")
                loadCache()
            } catch (e: Exception) {
                toast(e.message ?: "操作失败")
            }
        }
    }
}
