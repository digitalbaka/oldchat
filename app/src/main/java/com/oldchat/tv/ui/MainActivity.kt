package com.oldchat.tv.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.oldchat.tv.BuildConfig
import com.oldchat.tv.R
import com.oldchat.tv.data.Api
import com.oldchat.tv.data.ApiException
import com.oldchat.tv.data.AuthBus
import com.oldchat.tv.data.ChatRepo
import com.oldchat.tv.data.Db
import com.oldchat.tv.data.FriendRepo
import com.oldchat.tv.data.MediaRepo
import com.oldchat.tv.data.MiniAppInfo
import com.oldchat.tv.data.MomentsRepo
import com.oldchat.tv.data.Session
import com.oldchat.tv.data.SyncBus
import com.oldchat.tv.data.SyncEngine
import com.oldchat.tv.data.UpdateChecker
import com.oldchat.tv.data.UpdateInfo
import com.oldchat.tv.data.UpdateInstaller
import com.oldchat.tv.data.avatarMediaId
import com.oldchat.tv.data.avatarUrl
import com.oldchat.tv.data.displayName
import com.oldchat.tv.data.momentMediaRefs
import com.oldchat.tv.data.userId
import com.oldchat.tv.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var dialogAdapter: DialogAdapter
    private lateinit var contactAdapter: ContactAdapter
    private lateinit var momentAdapter: MomentAdapter

    private var friends: List<JSONObject> = emptyList()
    private var groupDialogs: List<JSONObject> = emptyList()
    private var currentTab = 0
    private var contactMode = 0
    private var momentScope = MomentsRepo.scopePublic()
    private var momentLoaded = false
    private var momentLoading = false
    private var dialogReloadJob: Job? = null
    private var expiredHandled = false
    private var lastFriendsRefresh = 0L
    private var firstResume = true

    private val composeLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) loadMoments(true)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Session.isLoggedIn) {
            goLogin()
            return
        }
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.tvMeVersion.text = "旧聊TV v${BuildConfig.VERSION_NAME}"

        setupTabs()
        setupDialogs()
        setupContacts()
        setupMoments()
        setupMe()
        observeSync()

        loadDialogsFromDb()
        loadContactsCache()
        loadMeCache()
        selectTab(0)
        b.tabMessages.requestFocus()

        lifecycleScope.launch {
            refreshDialogs(false)
            refreshFriends(false)
            refreshMe()
        }
        autoCheckUpdate()
    }

    override fun onResume() {
        super.onResume()
        SyncEngine.start()
        if (firstResume) {
            firstResume = false
            return
        }
        // 休眠唤醒 / 从其他页面返回：立刻补一次增量并刷新会话列表，不等长轮询超时。
        SyncEngine.wake()
        scheduleDialogReload()
    }

    // ---------------- 导航 ----------------

    private fun setupTabs() {
        val tabs = listOf(
            b.tabMessages to 0,
            b.tabContacts to 1,
            b.tabMoments to 2,
            b.tabMe to 3
        )
        tabs.forEach { (tab, index) ->
            tab.setOnClickListener { selectTab(index) }
            tab.setOnFocusChangeListener { v, hasFocus ->
                v.animate().cancel()
                v.animate().scaleX(if (hasFocus) 1.04f else 1f)
                    .scaleY(if (hasFocus) 1.04f else 1f).setDuration(120).start()
                if (hasFocus) selectTab(index)
            }
        }
    }

    private fun selectTab(index: Int) {
        currentTab = index
        b.panelMessages.visibility = if (index == 0) View.VISIBLE else View.GONE
        b.panelContacts.visibility = if (index == 1) View.VISIBLE else View.GONE
        b.panelMoments.visibility = if (index == 2) View.VISIBLE else View.GONE
        b.panelMe.visibility = if (index == 3) View.VISIBLE else View.GONE
        b.tabMessages.isSelected = index == 0
        b.tabContacts.isSelected = index == 1
        b.tabMoments.isSelected = index == 2
        b.tabMe.isSelected = index == 3

        b.tabMessages.nextFocusRightId = R.id.rv_dialogs
        b.tabContacts.nextFocusRightId = R.id.btn_refresh_contacts
        b.tabMoments.nextFocusRightId = R.id.btn_moments_refresh
        b.tabMe.nextFocusRightId = R.id.btn_my_moments

        when (index) {
            1 -> {
                loadContactsCache()
                if (friends.isEmpty() && groupDialogs.isEmpty()) refreshFriends(true)
            }
            2 -> if (!momentLoaded) loadMoments(false)
            3 -> loadMeCache()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 朋友圈页：先把焦点交回「广场」，不要一按返回就直接跳回消息页。
        if (currentTab == 2) {
            val focus = currentFocus
            if (focus != null && focus.id != R.id.chip_moments_public && focus.id != R.id.tab_moments) {
                b.chipMomentsPublic.requestFocus()
                return
            }
        }
        if (currentTab != 0) {
            selectTab(0)
            b.tabMessages.requestFocus()
        } else {
            super.onBackPressed()
        }
    }

    // ---------------- 同步事件 ----------------

    private fun observeSync() {
        lifecycleScope.launch {
            SyncBus.events.collect { event ->
                when {
                    event.kind == 8 -> {
                        loadContactsCache()
                        scheduleDialogReload()
                    }
                    event.kind == 100 || event.kind in 1..7 -> scheduleDialogReload()
                }
            }
        }
        lifecycleScope.launch {
            SyncBus.connection.collect { connected ->
                b.tvConnState.text = if (connected) "已连接" else "重连中…"
            }
        }
        lifecycleScope.launch {
            AuthBus.expired.collect { handleExpired() }
        }
    }

    private fun scheduleDialogReload() {
        dialogReloadJob?.cancel()
        dialogReloadJob = lifecycleScope.launch {
            delay(120)
            loadDialogsFromDb()
        }
    }

    // ---------------- 会话 ----------------

    private fun setupDialogs() {
        dialogAdapter = DialogAdapter(
            onClick = { row -> ChatActivity.start(this, row.chatId) },
            onLongClick = { row -> showDialogActions(row) }
        )
        b.rvDialogs.layoutManager = LinearLayoutManager(this)
        b.rvDialogs.adapter = dialogAdapter
        b.btnRefreshDialogs.setOnClickListener { refreshDialogs(true) }
        b.tvDialogsEmpty.setOnClickListener { refreshDialogs(true) }
    }

    private fun loadDialogsFromDb() {
        lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) {
                val dialogs = Db.dialogsAll()
                val peers = dialogs.filter { it.optInt("type", 1) == 1 }
                    .map { it.optLong("peer_user_id", 0) }
                    .filter { it > 0 }
                val users = Db.usersGet(peers)
                val friendMap = HashMap<Long, JSONObject>()
                Db.friendsAll().forEach { f ->
                    val uid = f.optJSONObject("user")?.optLong("user_id", 0) ?: 0
                    if (uid > 0) friendMap[uid] = f
                }
                dialogs.map { toDialogRow(it, users, friendMap) }
            }
            val sorted = rows.sortedWith(compareBy<DialogRow> { !it.pinned }.thenByDescending { it.time })
            dialogAdapter.submit(sorted)
            b.tvDialogsEmpty.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun toDialogRow(
        d: JSONObject,
        users: Map<Long, JSONObject>,
        friends: Map<Long, JSONObject>
    ): DialogRow {
        val chatId = d.optLong("chat_id", 0)
        val isGroup = d.optInt("type", 1) == 2
        val peerId = d.optLong("peer_user_id", 0)
        val user = users[peerId]
        val friend = friends[peerId]
        val remark = friend?.optString("remark").orEmpty()
        val serverTitle = d.optString("title")
        val title = when {
            isGroup -> serverTitle.ifBlank { "群聊$chatId" }
            remark.isNotBlank() -> remark
            serverTitle.isNotBlank() -> serverTitle
            user != null -> user.displayName()
            peerId > 0 -> "用户$peerId"
            else -> "会话$chatId"
        }
        val avatarId = if (isGroup) d.optLong("avatar_media_id", 0) else (user?.avatarMediaId() ?: 0)
        val avatarUrl = if (isGroup) d.optString("avatar_url") else user?.avatarUrl().orEmpty()
        val muted = d.optBoolean("muted", false) || d.optLong("mute_until", 0) > System.currentTimeMillis()
        return DialogRow(
            chatId = chatId,
            title = title,
            preview = d.optString("last_preview").ifBlank { "暂无消息" },
            time = d.optLong("activity_ms", 0),
            unread = d.optInt("unread", 0),
            mentions = d.optInt("mentions", 0),
            muted = muted,
            pinned = d.optBoolean("pinned", false),
            isGroup = isGroup,
            avatarMediaId = avatarId,
            avatarUrl = avatarUrl,
            avatarChatId = if (isGroup) chatId else 0,
            peerUserId = peerId
        )
    }

    private fun showDialogActions(row: DialogRow) {
        val items = mutableListOf<String>()
        items.add(if (row.muted) "取消免打扰" else "免打扰")
        items.add("标记已读")
        items.add(if (row.isGroup) "群资料" else "查看资料")
        showActions(row.title, items) { which ->
            when (which) {
                0 -> lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) { ChatRepo.setDialogSettings(row.chatId, !row.muted, null) }
                        loadDialogsFromDb()
                    } catch (e: Exception) {
                        toast(e.message ?: "操作失败")
                    }
                }
                1 -> lifecycleScope.launch {
                    val top = withContext(Dispatchers.IO) { Db.dialogGet(row.chatId)?.optLong("top_seq", 0) ?: 0 }
                    ChatRepo.markRead(row.chatId, top)
                    loadDialogsFromDb()
                }
                2 -> if (row.isGroup) {
                    GroupInfoActivity.start(this, row.chatId)
                } else if (row.peerUserId > 0) {
                    UserProfileActivity.start(this, row.peerUserId)
                }
            }
        }
    }

    private fun refreshDialogs(full: Boolean) {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { ChatRepo.refreshDialogs(full) }
                loadDialogsFromDb()
            } catch (e: ApiException) {
                if (e.code == "UNAUTHORIZED") handleExpired() else toast(e.message)
            } catch (_: Exception) {
                toast("刷新失败，请检查网络")
            }
        }
    }

    // ---------------- 通讯录 ----------------

    private fun setupContacts() {
        contactAdapter = ContactAdapter(
            onClick = { item ->
                if (item.isGroup) {
                    ChatActivity.start(this, item.chatId)
                } else {
                    openFriendChat(item)
                }
            },
            onLongClick = { item ->
                if (item.isGroup) {
                    GroupInfoActivity.start(this, item.chatId)
                } else {
                    showFriendActions(item)
                }
            }
        )
        b.rvContacts.layoutManager = LinearLayoutManager(this)
        b.rvContacts.adapter = contactAdapter
        b.btnAddFriend.setOnClickListener { startActivity(Intent(this, AddFriendActivity::class.java)) }
        b.btnFriendRequests.setOnClickListener { startActivity(Intent(this, FriendRequestsActivity::class.java)) }
        b.btnCreateGroup.setOnClickListener { startActivity(Intent(this, CreateGroupActivity::class.java)) }
        b.btnRefreshContacts.setOnClickListener { refreshFriends(true) }
        b.tabFriends.setOnClickListener { selectContactMode(0) }
        b.tabGroups.setOnClickListener { selectContactMode(1) }
        b.tabFriends.setOnFocusChangeListener { v, has ->
            v.animate().cancel()
            v.animate().scaleX(if (has) 1.03f else 1f).scaleY(if (has) 1.03f else 1f).setDuration(100).start()
        }
        b.tabGroups.setOnFocusChangeListener { v, has ->
            v.animate().cancel()
            v.animate().scaleX(if (has) 1.03f else 1f).scaleY(if (has) 1.03f else 1f).setDuration(100).start()
        }
        selectContactMode(0)
    }

    private fun selectContactMode(mode: Int) {
        contactMode = mode
        b.tabFriends.isSelected = mode == 0
        b.tabGroups.isSelected = mode == 1
        renderContacts()
    }

    private fun loadContactsCache() {
        lifecycleScope.launch {
            val pair = withContext(Dispatchers.IO) {
                FriendRepo.cached() to Db.dialogsAll().filter { it.optInt("type", 1) == 2 }
            }
            friends = pair.first
            groupDialogs = pair.second
            renderContacts()
        }
    }

    private fun renderContacts() {
        val rows = if (contactMode == 0) {
            friends.map { f ->
                val user = f.optJSONObject("user") ?: JSONObject()
                val remark = f.optString("remark")
                val name = remark.ifBlank { user.displayName() }
                val online = f.optBoolean("is_online", false)
                val sub = buildString {
                    if (online) append("在线 · ")
                    append(user.optString("username"))
                    val code = user.optString("uid_code")
                    if (code.isNotBlank()) append(" · ").append(code)
                }
                ContactItem(
                    userId = user.userId(),
                    chatId = f.optLong("chat_id", 0),
                    name = name,
                    sub = sub,
                    avatarMediaId = user.avatarMediaId(),
                    avatarUrl = user.avatarUrl(),
                    avatarChatId = 0,
                    online = online,
                    isGroup = false,
                    tag = ""
                )
            }
        } else {
            groupDialogs.map { d ->
                val chatId = d.optLong("chat_id", 0)
                val title = d.optString("title").ifBlank { "群聊$chatId" }
                val unread = d.optInt("unread", 0)
                val sub = buildString {
                    append("群聊")
                    val count = d.optInt("member_count", 0)
                    if (count > 0) append(" · ").append(count).append("人")
                    if (unread > 0) append(" · ").append(unread).append("条未读")
                }
                ContactItem(
                    userId = 0,
                    chatId = chatId,
                    name = title,
                    sub = sub,
                    avatarMediaId = d.optLong("avatar_media_id", 0),
                    avatarUrl = d.optString("avatar_url"),
                    avatarChatId = chatId,
                    online = false,
                    isGroup = true,
                    tag = "群"
                )
            }
        }
        contactAdapter.submit(rows)
        b.tvContactsEmpty.text = if (contactMode == 0) "暂无好友" else "暂无群聊"
        b.tvContactsEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun openFriendChat(item: ContactItem) {
        if (item.chatId > 0) {
            ChatActivity.start(this, item.chatId)
            return
        }
        lifecycleScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { ChatRepo.openDirect(item.userId) }
                val chatId = r.optJSONObject("chat")?.optLong("chat_id", 0) ?: 0
                if (chatId > 0) {
                    loadDialogsFromDb()
                    ChatActivity.start(this@MainActivity, chatId)
                }
            } catch (e: ApiException) {
                if (e.code == "UNAUTHORIZED") handleExpired() else toast(e.message)
            } catch (_: Exception) {
                toast("打开会话失败")
            }
        }
    }

    private fun showFriendActions(item: ContactItem) {
        showActions(item.name, listOf("发消息", "查看资料", "设置备注")) { which ->
            when (which) {
                0 -> openFriendChat(item)
                1 -> UserProfileActivity.start(this, item.userId)
                2 -> lifecycleScope.launch {
                    val current = withContext(Dispatchers.IO) {
                        Db.friendGet(item.userId)?.optString("remark").orEmpty()
                    }
                    showInputDialog("设置备注", current, "备注名") { remark ->
                        lifecycleScope.launch {
                            try {
                                withContext(Dispatchers.IO) { FriendRepo.remark(item.userId, remark) }
                                loadContactsCache()
                                loadDialogsFromDb()
                            } catch (e: Exception) {
                                toast(e.message ?: "设置失败")
                            }
                        }
                    }
                }
            }
        }
    }

    private fun refreshFriends(showToast: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastFriendsRefresh < 3000) return
        lastFriendsRefresh = now
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { FriendRepo.refresh() }
                loadContactsCache()
                if (showToast) toast("好友列表已刷新")
            } catch (e: ApiException) {
                if (e.code == "UNAUTHORIZED") handleExpired() else if (showToast) toast(e.message)
            } catch (_: Exception) {
                if (showToast) toast("刷新失败，请检查网络")
            }
        }
    }

    // ---------------- 朋友圈 ----------------

    private fun setupMoments() {
        momentAdapter = MomentAdapter(
            myUserId = Session.userId,
            onAuthor = { m ->
                val author = m.optJSONObject("author") ?: JSONObject()
                val uid = author.userId()
                if (uid > 0) UserMomentsActivity.start(this, uid, author.displayName())
            },
            onImage = { m, index, isVideo ->
                val ref = momentMediaRefs(m).getOrNull(index)
                if (ref != null) {
                    if (isVideo) {
                        VideoDialog(
                            host = this@MainActivity,
                            chatId = ref.chatId,
                            mediaId = ref.mediaId,
                            title = "朋友圈视频",
                            fileName = "",
                            isAudio = false
                        ).show()
                    } else {
                        ImageViewActivity.start(
                            this@MainActivity,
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
                        host = this@MainActivity,
                        chatId = coverRef.chatId,
                        mediaId = coverRef.mediaId,
                        title = info.title.ifBlank { info.displayName },
                        fileName = "",
                        isAudio = false
                    ).show()
                    coverRef != null -> ImageViewActivity.start(
                        this@MainActivity,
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
                        momentAdapter.update(updated)
                    } catch (e: Exception) {
                        toast(e.message ?: "操作失败")
                    }
                }
            },
            onComment = { m -> commentMoment(m, 0, "评论") },
            onDelete = { m ->
                showConfirm("删除动态", "确定删除这条朋友圈吗？") {
                    lifecycleScope.launch {
                        try {
                            withContext(Dispatchers.IO) { MomentsRepo.delete(m.optLong("id", 0)) }
                            loadMoments(true)
                        } catch (e: Exception) {
                            toast(e.message ?: "删除失败")
                        }
                    }
                }
            },
            onReply = { m, comment ->
                val author = comment.optJSONObject("author") ?: JSONObject()
                commentMoment(m, author.userId(), "回复 ${author.displayName()}")
            }
        )
        b.rvMoments.layoutManager = LinearLayoutManager(this)
        b.rvMoments.adapter = momentAdapter
        b.chipMomentsPublic.setOnClickListener { selectMomentScope(MomentsRepo.scopePublic(), true) }
        b.chipMomentsFriends.setOnClickListener { selectMomentScope(MomentsRepo.scopeFriends(), true) }
        b.btnMomentsRefresh.setOnClickListener { loadMoments(true) }
        b.btnMomentsCompose.setOnClickListener {
            composeLauncher.launch(Intent(this, MomentComposeActivity::class.java))
        }
        b.btnMomentsMore.setOnClickListener { loadMoreMoments() }
        selectMomentScope(MomentsRepo.scopePublic(), false)
    }

    /** 朋友圈小程序卡片只读展示：接口未开放小程序容器，不伪造打开跳转。 */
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

    private fun commentMoment(moment: JSONObject, replyToUserId: Long, title: String) {        showInputDialog(title, "", "说点什么…") { text ->
            if (text.isBlank()) return@showInputDialog
            lifecycleScope.launch {
                try {
                    val updated = withContext(Dispatchers.IO) {
                        MomentsRepo.comment(moment.optLong("id", 0), replyToUserId, text)
                    }
                    momentAdapter.update(updated)
                } catch (e: Exception) {
                    toast(e.message ?: "评论失败")
                }
            }
        }
    }

    private fun selectMomentScope(scope: String, load: Boolean) {
        momentScope = scope
        momentLoaded = false
        b.chipMomentsPublic.isSelected = scope == MomentsRepo.scopePublic()
        b.chipMomentsFriends.isSelected = scope == MomentsRepo.scopeFriends()
        momentAdapter.submit(emptyList())
        b.tvMomentsEmpty.visibility = View.GONE
        if (load) loadMoments(false)
    }

    private fun loadMoments(refresh: Boolean) {
        if (momentLoading) return
        momentLoading = true
        b.btnMomentsMore.isEnabled = false
        b.btnMomentsMore.text = if (refresh) "刷新中…" else "加载中…"
        val scope = momentScope
        lifecycleScope.launch {
            try {
                val list = withContext(Dispatchers.IO) { MomentsRepo.load(scope, 0, refresh) }
                if (scope != momentScope) return@launch
                momentAdapter.submit(list)
                momentLoaded = true
                b.tvMomentsEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                val hasMore = MomentsRepo.canLoadMore(scope)
                b.btnMomentsMore.isEnabled = hasMore
                b.btnMomentsMore.text = if (hasMore) "加载更多" else "没有更多了"
            } catch (e: ApiException) {
                if (e.code == "UNAUTHORIZED") handleExpired() else toast(e.message)
                b.btnMomentsMore.isEnabled = true
                b.btnMomentsMore.text = "加载更多"
            } catch (_: Exception) {
                toast("朋友圈加载失败")
                b.btnMomentsMore.isEnabled = true
                b.btnMomentsMore.text = "加载更多"
            } finally {
                momentLoading = false
            }
        }
    }

    private fun loadMoreMoments() {
        if (momentLoading) return
        momentLoading = true
        b.btnMomentsMore.isEnabled = false
        b.btnMomentsMore.text = "加载中…"
        val scope = momentScope
        lifecycleScope.launch {
            try {
                val pair = withContext(Dispatchers.IO) { MomentsRepo.loadMore(scope, 0) }
                if (scope != momentScope) return@launch
                momentAdapter.append(pair.first)
                b.btnMomentsMore.isEnabled = pair.second
                b.btnMomentsMore.text = if (pair.second) "加载更多" else "没有更多了"
            } catch (e: Exception) {
                toast(e.message ?: "加载失败")
                b.btnMomentsMore.isEnabled = true
                b.btnMomentsMore.text = "加载更多"
            } finally {
                momentLoading = false
            }
        }
    }

    // ---------------- 我的 ----------------

    private fun setupMe() {
        b.btnMyMoments.setOnClickListener {
            UserMomentsActivity.start(this, Session.userId, Session.nickname)
        }
        b.btnDownloads.setOnClickListener { DownloadsActivity.start(this) }
        b.btnCache.setOnClickListener {
            showConfirm(
                "缓存管理",
                "本地缓存占用 ${MediaRepo.totalText()}（图片/语音/文件与更新安装包共用，上限约 100MB，超出自动按最近使用清理）。\n清理后图片/语音需要重新下载。",
                "清理"
            ) {
                MediaRepo.clearAll()
                toast("媒体缓存已清理")
                loadMeCache()
            }
        }
        b.btnCheckUpdate.setOnClickListener { checkUpdateManually() }
        b.btnAbout.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("关于旧聊TV")
                .setMessage(
                    "旧聊 Next 第三方电视客户端\n" +
                        "版本 v${BuildConfig.VERSION_NAME}\n\n" +
                        "支持登录、聊天、朋友圈、群聊与媒体收发；\n" +
                        "不含小程序功能。\n" +
                        "所有数据与媒体均缓存在本地，按最近使用自动复用。"
                )
                .setPositiveButton("知道了", null)
                .show()
        }
        b.btnLogout.setOnClickListener {
            showConfirm("退出登录", "退出后将清除本地聊天与媒体缓存，确定吗？", "退出") {
                lifecycleScope.launch {
                    runCatching { withContext(Dispatchers.IO) { Api.logout() } }
                    Session.clearLocal()
                    SyncEngine.stop()
                    goLogin()
                }
            }
        }
    }

    // ---------------- 更新检查 ----------------

    private fun autoCheckUpdate() {
        lifecycleScope.launch {
            val info = runCatching { UpdateChecker.check(false) }.getOrNull() ?: return@launch
            if (info.hasUpdate && info.latestCode > UpdateInstaller.ignoredCode()) showUpdateDialog(info)
        }
    }

    private fun checkUpdateManually() {
        b.btnCheckUpdate.isEnabled = false
        b.btnCheckUpdate.text = "检查中…"
        lifecycleScope.launch {
            val info = runCatching { UpdateChecker.check(true) }.getOrNull()
            b.btnCheckUpdate.isEnabled = true
            b.btnCheckUpdate.text = "检查更新"
            if (info == null) {
                toast("检查更新失败，请检查网络后重试")
                return@launch
            }
            if (info.hasUpdate) {
                showUpdateDialog(info)
            } else {
                val latest = info.latestName.ifBlank { info.latestCode.toString() }
                toast("当前 v${BuildConfig.VERSION_NAME} 已是最新版本（服务端 $latest）")
            }
        }
    }

    private fun showUpdateDialog(info: UpdateInfo) {
        val size = if (info.fileSize > 0) formatSize(info.fileSize) else "未知大小"
        val cacheText = if (info.fileSize > 0 && info.fileSize > 95L * 1024 * 1024) {
            "安装包比缓存上限大，下载时会清空媒体缓存。"
        } else {
            "安装包会存到电视本地缓存，与图片/语音共用约 100MB 上限。"
        }
        val message = buildString {
            append("最新版本：v").append(info.latestName.ifBlank { info.latestCode.toString() }).append("\n")
            append("安装包大小：").append(size).append("\n")
            if (info.changelog.isNotBlank()) append("\n").append(info.changelog.trim()).append("\n")
            append("\n").append(cacheText)
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(if (info.force) "发现新版本（强制更新）" else "发现新版本")
            .setMessage(message)
            .setPositiveButton("更新") { _, _ -> startUpdateDownload(info) }
            .setNeutralButton("复制链接") { _, _ -> copyUpdateUrl(info) }
        if (!info.force) {
            builder.setNegativeButton("忽略更新") { _, _ -> ignoreUpdate(info) }
        }
        builder.setCancelable(!info.force).show()
    }

    /** 忽略该版本：写入 kv，自动检查时同版本不再弹窗（手动检查仍会提示）。 */
    private fun ignoreUpdate(info: UpdateInfo) {
        UpdateInstaller.ignore(info.latestCode)
        toast("已忽略 v${info.latestName.ifBlank { info.latestCode.toString() }}，可在「我的 → 检查更新」重新查看")
    }

    private fun startUpdateDownload(info: UpdateInfo) {
        if (info.downloadUrl.isBlank()) {
            toast("服务端未返回下载地址")
            return
        }
        if (!UpdateInstaller.canInstall(this)) {
            showConfirm(
                "需要安装权限",
                "系统需要允许旧聊TV安装应用。请在打开的设置页里打开允许开关，然后回到这里再点“更新”。",
                "去设置"
            ) { UpdateInstaller.openInstallSettings(this) }
            return
        }
        val pd = ProgressDialogCompat(this).apply {
            setMessage("正在下载更新…")
            setMax(100)
            setHorizontal(true)
            show()
        }
        lifecycleScope.launch {
            val apk = try {
                withContext(Dispatchers.IO) {
                    UpdateInstaller.download(info) { percent ->
                        runOnUiThread {
                            if (percent < 0) {
                                pd.setHorizontal(false)
                            } else {
                                pd.setHorizontal(true)
                                pd.progress = percent
                                pd.setMessage("正在下载更新… $percent%")
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                null
            }
            pd.dismiss()
            if (isFinishing || isDestroyed) return@launch
            loadMeCache()
            if (apk == null) {
                showConfirm(
                    "更新下载失败",
                    "安装包没有下载成功，请检查电视网络后重试；也可以复制下载链接到其它设备下载安装。",
                    "复制链接"
                ) { copyUpdateUrl(info) }
                return@launch
            }
            val error = UpdateInstaller.install(this@MainActivity, apk)
            if (error != null) toast(error)
        }
    }

    private fun copyUpdateUrl(info: UpdateInfo) {
        if (info.downloadUrl.isBlank()) {
            toast("服务端未返回下载地址")
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("update", info.downloadUrl))
        toast("下载链接已复制")
    }

    private fun loadMeCache() {
        val user = Session.meUser() ?: return
        val full = Session.meFull()
        val name = user.displayName()
        b.tvMeName.text = name
        b.tvMeUid.text = buildString {
            val username = user.optString("username")
            if (username.isNotBlank()) append(username)
            val code = user.optString("uid_code")
            if (code.isNotBlank()) {
                if (isNotEmpty()) append(" · ")
                append(code)
            }
            val id = user.optLong("user_id", 0)
            if (id > 0) {
                if (isNotEmpty()) append(" · ")
                append("ID ").append(id)
            }
        }
        val title = user.optString("title")
        b.tvMeTitle.text = title
        b.tvMeTitle.visibility = if (title.isBlank()) View.GONE else View.VISIBLE
        val bio = user.optString("bio")
        b.tvMeBio.text = bio
        b.tvMeBio.visibility = if (bio.isBlank()) View.GONE else View.VISIBLE
        b.ivMeAvatar.loadAvatar(user.avatarMediaId(), user.avatarUrl(), name, 0)
        val stats = buildString {
            append("金币 ").append(full?.optInt("coins", 0) ?: 0)
            val days = full?.optInt("checkin_days", 0) ?: 0
            if (days > 0) append(" · 累计签到 ").append(days).append(" 天")
            val streak = full?.optInt("checkin_streak", 0) ?: 0
            if (streak > 0) append(" · 连续 ").append(streak).append(" 天")
            if (full?.optBoolean("checked_in_today", false) == true) append(" · 今日已签到")
        }
        b.tvMeStats.text = stats
        b.btnCache.text = "缓存管理（${MediaRepo.totalText()}）"
    }

    private suspend fun refreshMe() {
        try {
            val r = withContext(Dispatchers.IO) { Api.me() }
            Session.saveMe(r)
            loadMeCache()
        } catch (e: ApiException) {
            if (e.code == "UNAUTHORIZED") handleExpired()
        } catch (_: Exception) {
        }
    }

    // ---------------- 登录态 ----------------

    private fun handleExpired() {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            runOnUiThread { handleExpired() }
            return
        }
        if (expiredHandled) return
        expiredHandled = true
        Session.clearLocal()
        SyncEngine.stop()
        toast("登录状态已失效，请重新登录")
        goLogin()
    }

    private fun goLogin() {
        startActivity(
            Intent(this, LoginActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }
}
