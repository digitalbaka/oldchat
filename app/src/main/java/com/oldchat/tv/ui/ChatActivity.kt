package com.oldchat.tv.ui

import android.Manifest
import android.app.ProgressDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.oldchat.tv.R
import com.oldchat.tv.data.ApiException
import com.oldchat.tv.data.ChatRepo
import com.oldchat.tv.data.Db
import com.oldchat.tv.data.MediaRepo
import com.oldchat.tv.data.MediaUploader
import com.oldchat.tv.data.Session
import com.oldchat.tv.data.SyncBus
import com.oldchat.tv.data.avatarMediaId
import com.oldchat.tv.data.avatarUrl
import com.oldchat.tv.data.cardInfoOf
import com.oldchat.tv.data.displayName
import com.oldchat.tv.data.fileInfoOf
import com.oldchat.tv.data.mediaRefOf
import com.oldchat.tv.data.messageIsVideo
import com.oldchat.tv.data.messagePreview
import com.oldchat.tv.data.miniAppInfoOf
import com.oldchat.tv.data.parseMessageBody
import com.oldchat.tv.data.voiceDuration
import com.oldchat.tv.databinding.ActivityChatBinding
import com.oldchat.tv.databinding.DialogQrBinding
import com.oldchat.tv.qr.QrBridge
import com.oldchat.tv.qr.QrUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

class ChatActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_CHAT_ID = "chat_id"
        fun start(context: Context, chatId: Long) {
            context.startActivity(Intent(context, ChatActivity::class.java).putExtra(EXTRA_CHAT_ID, chatId))
        }
    }

    private lateinit var b: ActivityChatBinding
    private var chatId = 0L
    private var myUserId = 0L
    private var isGroup = false
    private var peerUserId = 0L
    private lateinit var adapter: MessageAdapter
    private val users = HashMap<Long, JSONObject>()
    private var dialog: JSONObject? = null
    private var peerUser: JSONObject? = null
    private var quoteMessage: JSONObject? = null
    private var loadingOlder = false
    private var onlineFetched = false
    private var syncJob: Job? = null
    private var mediaPlayer: MediaPlayer? = null
    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null
    private var recordStartAt = 0L
    private var recordDialog: AlertDialog? = null
    private var recordTicker: Job? = null

    /** 扫码输入用：弹窗与服务 key，关闭弹窗即注销 */
    private var qrDialog: AlertDialog? = null
    private var qrKey: String? = null

    private val galleryLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val data = result.data ?: return@registerForActivityResult
            val paths = data.getStringArrayListExtra(GalleryActivity.EXTRA_PATHS) ?: return@registerForActivityResult
            val mimes = data.getStringArrayListExtra(GalleryActivity.EXTRA_MIMES) ?: ArrayList()
            sendMediaFiles(paths, mimes)
        }

    private val fileLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val path = result.data?.getStringExtra(FileBrowserActivity.EXTRA_PATH) ?: return@registerForActivityResult
            sendMediaFiles(listOf(path), listOf(MediaUploader.mimeOf(File(path))))
        }

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startRecording() else toast("需要麦克风权限才能录音")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        chatId = intent.getLongExtra(EXTRA_CHAT_ID, 0)
        if (chatId <= 0) {
            finish()
            return
        }
        b = ActivityChatBinding.inflate(layoutInflater)
        setContentView(b.root)
        myUserId = Session.userId
        dialog = ChatRepo.dialog(chatId)
        isGroup = dialog?.optInt("type", 1) == 2
        peerUserId = dialog?.optLong("peer_user_id", 0) ?: 0
        Session.meUser()?.let { users[myUserId] = it }

        adapter = MessageAdapter(
            myUserId = myUserId,
            isGroup = isGroup,
            chatId = chatId,
            onClick = { message -> handleMessageClick(message) },
            onLongClick = { message -> showMessageActions(message) }
        )
        val lm = LinearLayoutManager(this).apply { stackFromEnd = true }
        b.rvMessages.layoutManager = lm
        b.rvMessages.adapter = adapter
        b.rvMessages.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
                if (dy < 0 && adapter.loadedCount() >= 8) {
                    val first = lm.findFirstVisibleItemPosition()
                    if (first == 0 && !loadingOlder) loadOlder()
                }
            }
        })

        b.btnBack.setOnClickListener { finish() }
        b.btnOlder.setOnClickListener { loadOlder() }
        b.btnInfo.setOnClickListener {
            if (isGroup) {
                GroupInfoActivity.start(this, chatId)
            } else if (peerUserId > 0) {
                UserProfileActivity.start(this, peerUserId)
            }
        }
        b.btnSend.setOnClickListener { sendText() }
        b.btnImage.setOnClickListener {
            galleryLauncher.launch(
                Intent(this, GalleryActivity::class.java)
                    .putExtra(GalleryActivity.EXTRA_MULTI, true)
                    .putExtra(GalleryActivity.EXTRA_MAX, 9)
            )
        }
        b.btnFile.setOnClickListener {
            fileLauncher.launch(
                Intent(this, FileBrowserActivity::class.java)
                    .putExtra(FileBrowserActivity.EXTRA_MODE, "any")
            )
        }
        b.btnEmoji.setOnClickListener { showEmojiPanel() }
        b.btnVoice.setOnClickListener { toggleRecording() }
        b.btnQr.setOnClickListener { showQrInput() }
        b.btnQuoteCancel.setOnClickListener { clearQuote() }
        b.tvVoiceHint.visibility = View.GONE
        b.llQuoteBar.visibility = View.GONE

        b.etInput.setOnEditorActionListener { _, actionId, event ->
            val enter = event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER &&
                event.action == android.view.KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEND || enter) {
                sendText()
                true
            } else {
                false
            }
        }
        b.etInput.nextFocusUpId = R.id.rv_messages

        updateHeader()
        loadOnOpen()
        observeSync()
        b.btnImage.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        ChatRepo.activeChatId = chatId
        refreshNewFromDb()
    }

    override fun onPause() {
        super.onPause()
        if (ChatRepo.activeChatId == chatId) ChatRepo.activeChatId = 0
    }

    override fun onDestroy() {
        closeQrDialog()
        QrBridge.stopAll()
        cancelRecording(true)
        mediaPlayer?.release()
        mediaPlayer = null
        super.onDestroy()
    }

    // ---------------- 数据 ----------------

    private fun loadOnOpen() {
        lifecycleScope.launch {
            // 1) 先用本地库秒开
            val cached = withContext(Dispatchers.IO) { ChatRepo.cachedMessages(chatId) }
            val cachedUsers = withContext(Dispatchers.IO) { loadUserMap(cached) }
            users.putAll(cachedUsers)
            adapter.submit(cached, users)
            scrollToBottom()
            markRead()

            // 2) 只补齐缺失区间
            try {
                val list = withContext(Dispatchers.IO) { ChatRepo.loadMessages(chatId) }
                val map = withContext(Dispatchers.IO) { loadUserMap(list) }
                users.putAll(map)
                adapter.submit(list, users)
                scrollToBottom()
                markRead()
                ensureSenders(list)
            } catch (e: ApiException) {
                if (e.code != "UNAUTHORIZED") toast(e.message)
            } catch (_: Exception) {
                toast("消息加载失败，请检查网络")
            }
        }
    }

    private suspend fun loadUserMap(list: List<JSONObject>): Map<Long, JSONObject> {
        val ids = HashSet<Long>()
        list.forEach { m -> m.optLong("sender_id", 0).takeIf { it > 0 }?.let { ids.add(it) } }
        if (peerUserId > 0) ids.add(peerUserId)
        return Db.usersGet(ids)
    }

    private fun ensureSenders(list: List<JSONObject>) {
        val ids = list.map { it.optLong("sender_id", 0) }.filter { it > 0 && !users.containsKey(it) }.distinct()
        if (ids.isEmpty()) return
        lifecycleScope.launch {
            try {
                ChatRepo.ensureUsers(ids)
                val map = withContext(Dispatchers.IO) { Db.usersGet(ids) }
                users.putAll(map)
                adapter.replaceUsers(users)
            } catch (_: Exception) {
            }
        }
    }

    private fun refreshNewFromDb() {
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) { ChatRepo.newMessages(chatId, adapter.lastSeq()) }
            if (list.isEmpty()) {
                markRead()
                return@launch
            }
            val map = withContext(Dispatchers.IO) { loadUserMap(list) }
            users.putAll(map)
            adapter.appendAll(list)
            ensureSenders(list)
            scrollToBottom()
            markRead()
        }
    }

    private fun markRead() {
        val max = adapter.lastSeq()
        if (max > 0) lifecycleScope.launch { ChatRepo.markRead(chatId, max) }
    }

    private fun observeSync() {
        syncJob = lifecycleScope.launch {
            SyncBus.events.collect { event ->
                if (event.chatId != chatId && !(event.kind == 100 && event.chatId == 0L)) return@collect
                when (event.kind) {
                    1 -> refreshNewFromDb()
                    2, 3, 4, 5, 6, 7, 100 -> {
                        if (event.kind == 100 && event.chatId == 0L) refreshNewFromDb()
                        updateHeader()
                    }
                }
            }
        }
    }

    private fun scrollToBottom() {
        if (adapter.itemCount == 0) return
        b.rvMessages.post {
            (b.rvMessages.layoutManager as? LinearLayoutManager)
                ?.scrollToPositionWithOffset(adapter.itemCount - 1, 0)
        }
    }

    private fun loadOlder() {
        if (loadingOlder) return
        loadingOlder = true
        b.btnOlder.isEnabled = false
        lifecycleScope.launch {
            try {
                val minSeq = adapter.firstSeq()
                val list = withContext(Dispatchers.IO) { ChatRepo.loadOlder(chatId, minSeq) }
                if (list.isEmpty()) {
                    toast("没有更早的消息了")
                } else {
                    val lm = b.rvMessages.layoutManager as LinearLayoutManager
                    val pos = lm.findFirstVisibleItemPosition()
                    val offset = lm.findViewByPosition(pos)?.top ?: 0
                    val before = adapter.loadedCount()
                    val map = withContext(Dispatchers.IO) { loadUserMap(list) }
                    users.putAll(map)
                    adapter.prepend(list)
                    val added = adapter.loadedCount() - before
                    b.rvMessages.post { lm.scrollToPositionWithOffset(pos + added, offset) }
                }
            } catch (e: Exception) {
                toast(e.message ?: "加载更早消息失败")
            } finally {
                loadingOlder = false
                b.btnOlder.isEnabled = true
            }
        }
    }

    // ---------------- 标题 / 公告 ----------------

    private fun updateHeader() {
        lifecycleScope.launch {
            dialog = ChatRepo.dialog(chatId) ?: dialog
            isGroup = dialog?.optInt("type", 1) == 2
            adapter.setGroup(isGroup)
            if (isGroup) {
                b.btnInfo.text = "群资料"
                val count = dialog?.optInt("member_count", 0) ?: 0
                b.tvSubtitle.text = if (count > 0) "群聊 · ${count}人" else "群聊"
                b.tvTitle.text = dialog?.optString("title")?.ifBlank { "群聊$chatId" } ?: "群聊$chatId"
                val cached = ChatRepo.cachedGroupInfo(chatId)
                val chat = cached?.optJSONObject("chat")
                val announcement = chat?.optString("announcement").orEmpty()
                if (announcement.isNotBlank()) {
                    b.tvAnnouncement.visibility = View.VISIBLE
                    b.tvAnnouncement.text = "群公告：$announcement"
                } else {
                    b.tvAnnouncement.visibility = View.GONE
                }
                if (cached == null) {
                    runCatching { ChatRepo.fetchGroupInfo(chatId) }.onSuccess { updateHeader() }
                }
                if (!onlineFetched) {
                    onlineFetched = true
                    val online = withContext(Dispatchers.IO) { ChatRepo.onlineCount(chatId) }
                    if (online > 0) {
                        val c = dialog?.optInt("member_count", 0) ?: 0
                        b.tvSubtitle.text = if (c > 0) "群聊 · ${c}人 · ${online}在线" else "${online}人在线"
                    }
                }
            } else {
                b.btnInfo.text = "资料"
                b.tvAnnouncement.visibility = View.GONE
                if (peerUserId > 0) {
                    val user = withContext(Dispatchers.IO) { Db.userGet(peerUserId) }
                    peerUser = user
                    val friend = withContext(Dispatchers.IO) { Db.friendGet(peerUserId) }
                    val remark = friend?.optString("remark").orEmpty()
                    val title = remark.ifBlank { user?.displayName() ?: dialog?.optString("title").orEmpty() }
                    b.tvTitle.text = title.ifBlank { "聊天" }
                    b.tvSubtitle.text = if (friend?.optBoolean("is_online", false) == true) "在线" else "私聊"
                    if (user == null) {
                        val fetched = runCatching {
                            ChatRepo.ensureUsers(listOf(peerUserId))
                            Db.userGet(peerUserId)
                        }.getOrNull()
                        if (fetched != null) {
                            peerUser = fetched
                            users[peerUserId] = fetched
                            updateHeader()
                        }
                    }
                } else {
                    b.tvTitle.text = dialog?.optString("title").orEmpty().ifBlank { "聊天" }
                    b.tvSubtitle.text = "私聊"
                }
            }
        }
    }

    // ---------------- 发送 ----------------

    private fun sendText() {
        val text = b.etInput.text.toString().trim()
        if (text.isEmpty()) return
        val quote = quoteMessage
        val body: String
        val replySeq: Long?
        if (quote != null) {
            val seq = quote.optLong("seq", 0)
            val q = JSONObject()
                .put("id", "$chatId:$seq")
                .put("text", messagePreview(quote))
                .put("user_id", quote.optLong("sender_id", 0))
            body = JSONObject().put("text", text).put("quote", q).toString()
            replySeq = seq
        } else {
            body = text
            replySeq = null
        }
        b.btnSend.isEnabled = false
        b.etInput.isEnabled = false
        lifecycleScope.launch {
            try {
                val message = withContext(Dispatchers.IO) {
                    ChatRepo.sendMessage(chatId, 1, body, replySeq = replySeq)
                }
                adapter.append(message)
                b.etInput.setText("")
                clearQuote()
                scrollToBottom()
            } catch (e: ApiException) {
                if (e.code == "UNAUTHORIZED") toast("登录已失效，请返回重新登录") else toast(e.message)
            } catch (_: Exception) {
                toast("发送失败，请检查网络")
            } finally {
                b.btnSend.isEnabled = true
                b.etInput.isEnabled = true
                b.etInput.requestFocus()
            }
        }
    }

    private fun sendMediaFiles(paths: List<String>, mimes: List<String>) {
        if (paths.isEmpty()) return
        val pd = ProgressDialog(this).apply {
            setMessage("准备上传…")
            setCancelable(false)
            setMax(100)
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            show()
        }
        lifecycleScope.launch {
            var sent = 0
            try {
                paths.forEachIndexed { index, path ->
                    val file = File(path)
                    if (!file.isFile) return@forEachIndexed
                    val mime = mimes.getOrNull(index) ?: MediaUploader.mimeOf(file)
                    val isImage = mime.startsWith("image/")
                    pd.setMessage(if (isImage) "上传图片 ${index + 1}/${paths.size}" else "上传文件…")
                    val uploaded = MediaUploader.upload(file, mime) { percent ->
                        runOnUiThread { pd.progress = percent }
                    }
                    val type = if (isImage) 2 else 4
                    val body = if (isImage) "" else file.name
                    val message = withContext(Dispatchers.IO) {
                        ChatRepo.sendMessage(chatId, type, body, uploaded.mediaId)
                    }
                    adapter.append(message)
                    sent++
                    scrollToBottom()
                }
                if (sent > 0) toast(if (sent == 1) "已发送" else "已发送 $sent 个")
            } catch (e: ApiException) {
                toast(e.message)
            } catch (e: Exception) {
                toast("发送失败：${e.message ?: "网络错误"}")
            } finally {
                pd.dismiss()
                paths.forEach { p ->
                    val f = File(p)
                    if (f.absolutePath.contains("${File(cacheDir, "pick").absolutePath}")) f.delete()
                }
            }
        }
    }

    // ---------------- 消息操作 ----------------

    private fun handleMessageClick(message: JSONObject) {
        if (message.optBoolean("deleted", false)) return
        when (message.optInt("type", 1)) {
            2 -> {
                if (messageIsVideo(message)) {
                    playVideo(message)
                } else {
                    ImageViewActivity.start(
                        this,
                        chatId,
                        mediaRefOf(message, chatId)?.mediaId ?: 0
                    )
                }
            }
            3 -> playVoice(message)
            4 -> {
                if (messageIsVideo(message)) playVideo(message) else showMessageActions(message)
            }
            5 -> showRedPacket(message)
            7 -> openCard(message)
            8 -> showMiniAppInfo(message)
            else -> showMessageActions(message)
        }
    }

    private fun showRedPacket(message: JSONObject) {
        val senderId = message.optLong("sender_id", 0)
        val name = if (senderId == myUserId) "我" else users[senderId]?.displayName().orEmpty()
        RedPacketDialog.show(this, message, name)
    }

    private fun playVideo(message: JSONObject) {
        val ref = mediaRefOf(message, chatId) ?: run {
            toast("视频不可用")
            return
        }
        val info = fileInfoOf(message)
        VideoPlayer.playMedia(this, ref.chatId, ref.mediaId, info.name.ifBlank { "视频" })
    }

    private fun showMessageActions(message: JSONObject) {
        if (message.optBoolean("deleted", false)) return
        val type = message.optInt("type", 1)
        val mine = message.optLong("sender_id", 0) == myUserId
        val items = mutableListOf<String>()
        when (type) {
            1 -> {
                items.add("复制文本")
                items.add("引用")
                if (mine) {
                    items.add("编辑")
                    items.add("撤回")
                }
            }
            2 -> {
                if (messageIsVideo(message)) items.add("播放视频") else items.add("查看大图")
                items.add("引用")
            }
            3 -> {
                items.add("播放语音")
                items.add("引用")
            }
            4 -> {
                if (messageIsVideo(message)) items.add("播放视频")
                items.add("下载并打开")
                items.add("引用")
            }
            5 -> items.add("查看红包")
            7 -> items.add("查看名片")
            8 -> items.add("查看小程序信息")
            else -> items.add("引用")
        }
        if (!mine && message.optLong("sender_id", 0) > 0) items.add("查看发送者资料")
        if (mine && type != 1) items.add("撤回")
        if (mine && type == 1) {
            // 已在上方添加
        }
        showActions("消息操作", items) { which ->
            when (items[which]) {
                "复制文本" -> copyText(parseMessageBody(1, message.optString("body")).text)
                "引用" -> setQuote(message)
                "查看大图" -> ImageViewActivity.start(
                    this,
                    chatId,
                    mediaRefOf(message, chatId)?.mediaId ?: 0
                )
                "播放视频" -> playVideo(message)
                "播放语音" -> playVoice(message)
                "下载并打开" -> downloadAndOpen(message)
                "查看红包" -> showRedPacket(message)
                "查看名片" -> openCard(message)
                "查看小程序信息" -> showMiniAppInfo(message)
                "查看发送者资料" -> UserProfileActivity.start(this, message.optLong("sender_id", 0))
                "编辑" -> editMessage(message)
                "撤回" -> confirmRecall(message)
            }
        }
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("message", text))
        toast("已复制")
    }

    private fun setQuote(message: JSONObject) {
        quoteMessage = message
        val name = users[message.optLong("sender_id", 0)]?.displayName() ?: "消息"
        b.llQuoteBar.visibility = View.VISIBLE
        b.tvQuoteText.text = "引用 $name：${messagePreview(message).take(50)}"
        b.etInput.requestFocus()
    }

    private fun clearQuote() {
        quoteMessage = null
        b.llQuoteBar.visibility = View.GONE
    }

    private fun editMessage(message: JSONObject) {
        val original = parseMessageBody(1, message.optString("body")).text
        showInputDialog("编辑消息", original, "消息内容") { text ->
            if (text.isBlank() || text == original) return@showInputDialog
            lifecycleScope.launch {
                try {
                    val updated = withContext(Dispatchers.IO) {
                        ChatRepo.editMessage(chatId, message.optLong("seq", 0), text)
                    }
                    if (updated != null) adapter.update(updated)
                } catch (e: Exception) {
                    toast(e.message ?: "编辑失败")
                }
            }
        }
    }

    private fun confirmRecall(message: JSONObject) {
        showConfirm("撤回消息", "确定撤回这条消息吗？", "撤回") {
            lifecycleScope.launch {
                try {
                    val updated = withContext(Dispatchers.IO) {
                        ChatRepo.recallMessage(chatId, message.optLong("seq", 0))
                    }
                    if (updated != null) adapter.update(updated)
                } catch (e: Exception) {
                    toast(e.message ?: "撤回失败")
                }
            }
        }
    }

    private fun playVoice(message: JSONObject) {
        val ref = mediaRefOf(message, chatId)
        if (ref == null) {
            toast("语音不可用")
            return
        }
        lifecycleScope.launch {
            val pd = ProgressDialog.show(this@ChatActivity, null, "加载语音…", true, false)
            val file = withContext(Dispatchers.IO) { MediaRepo.file(ref.chatId, ref.mediaId, "orig") }
            pd.dismiss()
            if (file == null) {
                toast("语音已过期或下载失败")
                return@launch
            }
            try {
                mediaPlayer?.release()
                mediaPlayer = MediaPlayer().apply {
                    setDataSource(file.absolutePath)
                    setOnCompletionListener { mp ->
                        runCatching { mp.release() }
                        if (mediaPlayer === mp) mediaPlayer = null
                    }
                    setOnPreparedListener { mp ->
                        mp.start()
                        val seconds = voiceDuration(message)
                        toast(if (seconds > 0) "正在播放语音（${formatDuration(seconds)}）" else "正在播放语音")
                    }
                    setOnErrorListener { mp, _, _ ->
                        runCatching { mp.release() }
                        if (mediaPlayer === mp) mediaPlayer = null
                        // 老电视的系统解码器可能不支持该语音封装，交给外部播放器兜底。
                        toast("系统播放器不支持该语音格式，尝试外部播放器")
                        VideoPlayer.openExternal(this@ChatActivity, file, "audio/*")
                        true
                    }
                    prepareAsync()
                }
            } catch (_: Exception) {
                toast("无法播放语音")
            }
        }
    }

    private fun downloadAndOpen(message: JSONObject) {
        val mediaId = message.optLong("media_id", 0)
        if (mediaId <= 0) {
            toast("文件不可用")
            return
        }
        val info = fileInfoOf(message)
        lifecycleScope.launch {
            val pd = ProgressDialog.show(this@ChatActivity, null, "下载文件…", true, false)
            val file = withContext(Dispatchers.IO) { MediaRepo.file(chatId, mediaId, "orig") }
            pd.dismiss()
            if (file == null) {
                toast("文件已过期或下载失败")
                return@launch
            }
            val mime = mimeForName(info.name)
            try {
                val uri = FileProvider.getUriForFile(this@ChatActivity, "$packageName.fileprovider", file)
                val intent = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(intent)
            } catch (_: Exception) {
                toast("文件已缓存：${file.absolutePath}")
            }
        }
    }

    private fun mimeForName(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    private fun openCard(message: JSONObject) {
        val card = cardInfoOf(message.optString("body")) ?: run {
            toast("名片信息不完整")
            return
        }
        if (card.kind == "group" && card.chatId > 0) {
            GroupInfoActivity.start(this, card.chatId)
        } else if (card.userId > 0) {
            UserProfileActivity.start(this, card.userId)
        } else {
            toast("名片信息不完整")
        }
    }

    private fun showMiniAppInfo(message: JSONObject) {
        val mini = miniAppInfoOf(message.optString("body"))
        AlertDialog.Builder(this)
            .setTitle(mini?.title?.ifBlank { "小程序" } ?: "小程序")
            .setMessage(
                buildString {
                    append("电视版暂不支持打开小程序，仅展示卡片。\n")
                    if (!mini?.appId.isNullOrBlank()) append("AppID：").append(mini?.appId).append("\n")
                    if (!mini?.desc.isNullOrBlank()) append(mini?.desc)
                }
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    // ---------------- 扫码输入 ----------------

    /** 电视上出二维码，手机同 Wi-Fi 扫码打字，提交后回填到本机输入框（不自动发送） */
    private fun showQrInput() {
        if (qrDialog != null) return
        val title = b.tvTitle.text.toString().ifBlank { "聊天" }
        val session = QrBridge.register(
            QrBridge.Target.ChatInput(title) { text ->
                closeQrDialog()
                if (text.isNotBlank()) {
                    val start = b.etInput.selectionStart.coerceAtLeast(0)
                    val end = b.etInput.selectionEnd.coerceAtLeast(0)
                    val lo = minOf(start, end)
                    val hi = maxOf(start, end)
                    b.etInput.text.replace(lo, hi, text)
                    b.btnSend.requestFocus()
                    toast("已填入输入框，按确认键发送")
                }
            }
        )
        if (session == null) {
            toast(QrBridge.lastError ?: "扫码服务启动失败，请检查电视网络")
            return
        }
        qrKey = session.key
        lifecycleScope.launch {
            val view = DialogQrBinding.inflate(layoutInflater)
            view.tvQrTip.text = "手机与电视连同一 Wi-Fi\n扫码后可直接用手机打字，提交后回填到电视输入框"
            view.tvQrUrl.text = session.url
            val bitmap = try {
                withContext(Dispatchers.Default) { QrUtils.makeQr(session.url, dp(360)) }
            } catch (e: Exception) {
                closeQrDialog()
                toast("二维码生成失败：${e.message ?: "未知错误"}")
                return@launch
            }
            if (isFinishing || isDestroyed) return@launch
            view.ivQr.setImageBitmap(bitmap)
            qrDialog = AlertDialog.Builder(this@ChatActivity)
                .setTitle("手机扫码输入")
                .setView(view.root)
                .setPositiveButton("关闭", null)
                .setOnDismissListener {
                    qrDialog = null
                    qrKey?.let { QrBridge.unregister(it) }
                    qrKey = null
                }
                .show()
        }
    }

    private fun closeQrDialog() {
        qrDialog?.dismiss()
        qrDialog = null
        qrKey?.let { QrBridge.unregister(it) }
        qrKey = null
    }

    // ---------------- 表情 ----------------

    private fun showEmojiPanel() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_emoji, null)
        val grid = view.findViewById<android.widget.GridLayout>(R.id.grid_emoji)
        val emojis = listOf(
            "😀", "😄", "😁", "😆", "😅", "😂", "🙂", "😉",
            "😊", "😍", "😘", "😜", "🤔", "😐", "😴", "😭",
            "😡", "👍", "👎", "👏", "🙏", "💪", "👌", "❤️",
            "💔", "🎉", "🔥", "🌹", "🍺", "☕", "🌙", "⭐"
        )
        emojis.forEach { emoji ->
            val tv = TextView(this).apply {
                text = emoji
                textSize = 24f
                gravity = android.view.Gravity.CENTER
                isFocusable = true
                isClickable = true
                layoutParams = android.widget.GridLayout.LayoutParams().apply {
                    width = dp(54)
                    height = dp(54)
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                }
                setBackgroundResource(R.drawable.bg_item_focus)
                focusScale(1.08f)
            }
            tv.setOnClickListener {
                val start = b.etInput.selectionStart.coerceAtLeast(0)
                b.etInput.text.insert(start, emoji)
                b.etInput.requestFocus()
            }
            grid.addView(tv)
        }
        AlertDialog.Builder(this)
            .setTitle("选择表情")
            .setView(view)
            .setPositiveButton("关闭", null)
            .show()
    }

    // ---------------- 录音 ----------------

    private fun toggleRecording() {
        if (recorder != null) {
            stopRecordingAndSend()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            startRecording()
        }
    }

    private fun startRecording() {
        val dir = File(cacheDir, "record").apply { mkdirs() }
        val file = File(dir, "voice_${System.currentTimeMillis()}.m4a")
        val mr = MediaRecorder()
        try {
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioSamplingRate(44100)
            mr.setAudioEncodingBitRate(64000)
            mr.setOutputFile(file.absolutePath)
            mr.prepare()
            mr.start()
        } catch (_: Exception) {
            runCatching { mr.release() }
            file.delete()
            toast("无法录音：电视可能没有麦克风")
            return
        }
        recorder = mr
        recordFile = file
        recordStartAt = System.currentTimeMillis()
        b.tvVoiceHint.visibility = View.VISIBLE
        b.tvVoiceHint.text = "录音中… 0 秒"
        b.btnVoice.text = "停止"
        recordTicker = lifecycleScope.launch {
            while (true) {
                delay(500)
                val seconds = ((System.currentTimeMillis() - recordStartAt) / 1000).toInt()
                b.tvVoiceHint.text = "录音中… $seconds 秒"
            }
        }
        recordDialog = AlertDialog.Builder(this)
            .setTitle("正在录音")
            .setMessage("按“停止并发送”结束录音。")
            .setPositiveButton("停止并发送") { _, _ -> stopRecordingAndSend() }
            .setNegativeButton("取消") { _, _ -> cancelRecording(true) }
            .setOnCancelListener { cancelRecording(true) }
            .show()
    }

    private fun stopRecordingAndSend() {
        val mr = recorder ?: return
        val file = recordFile
        val seconds = ((System.currentTimeMillis() - recordStartAt) / 1000).toInt().coerceAtLeast(1)
        recorder = null
        recordTicker?.cancel()
        recordTicker = null
        recordDialog?.dismiss()
        recordDialog = null
        b.tvVoiceHint.visibility = View.GONE
        b.btnVoice.text = "语音"
        try {
            mr.stop()
        } catch (_: Exception) {
        }
        runCatching { mr.release() }
        if (file == null || !file.isFile || file.length() <= 0) {
            toast("录音失败")
            file?.delete()
            return
        }
        if (seconds < 1) {
            toast("录音太短")
            file.delete()
            return
        }
        val pd = ProgressDialog(this).apply {
            setMessage("发送语音…")
            setCancelable(false)
            show()
        }
        lifecycleScope.launch {
            try {
                val uploaded = MediaUploader.upload(file, "audio/mp4") { p -> runOnUiThread { pd.setMessage("发送语音… $p%") } }
                val body = JSONObject().put("duration", seconds).toString()
                val message = withContext(Dispatchers.IO) {
                    ChatRepo.sendMessage(chatId, 3, body, uploaded.mediaId)
                }
                adapter.append(message)
                scrollToBottom()
            } catch (e: Exception) {
                toast(e.message ?: "语音发送失败")
            } finally {
                pd.dismiss()
                file.delete()
            }
        }
    }

    private fun cancelRecording(deleteFile: Boolean) {
        recordTicker?.cancel()
        recordTicker = null
        recordDialog?.dismiss()
        recordDialog = null
        b.tvVoiceHint.visibility = View.GONE
        b.btnVoice.text = "语音"
        val mr = recorder
        recorder = null
        if (mr != null) {
            runCatching { mr.stop() }
            runCatching { mr.release() }
        }
        if (deleteFile) recordFile?.delete()
        recordFile = null
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
