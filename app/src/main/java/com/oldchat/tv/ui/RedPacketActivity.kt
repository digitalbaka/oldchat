package com.oldchat.tv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.oldchat.tv.R
import com.oldchat.tv.data.ApiException
import com.oldchat.tv.data.RedPacketRepo
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RedPacketActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_PACKET_ID = "packet_id"

        fun start(context: Context, packetId: String) {
            context.startActivity(
                Intent(context, RedPacketActivity::class.java).putExtra(EXTRA_PACKET_ID, packetId)
            )
        }
    }

    private val tvCreator by lazy { findViewById<TextView>(R.id.tv_creator) }
    private val tvTitle by lazy { findViewById<TextView>(R.id.tv_title) }
    private val tvMyAmount by lazy { findViewById<TextView>(R.id.tv_my_amount) }
    private val tvMyUnit by lazy { findViewById<TextView>(R.id.tv_my_unit) }
    private val tvStatus by lazy { findViewById<TextView>(R.id.tv_status) }
    private val tvSummary by lazy { findViewById<TextView>(R.id.tv_summary) }
    private val tvEmpty by lazy { findViewById<TextView>(R.id.tv_empty) }
    private val btnClaim by lazy { findViewById<Button>(R.id.btn_claim) }
    private val btnRefresh by lazy { findViewById<Button>(R.id.btn_refresh) }
    private val claimAdapter = ClaimAdapter()
    private var packetId = ""
    private var loading = false
    private var claiming = false
    private var hasDetail = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_red_packet)
        packetId = intent.getStringExtra(EXTRA_PACKET_ID).orEmpty()
        if (packetId.isBlank()) {
            finish()
            return
        }
        findViewById<Button>(R.id.btn_back).setOnClickListener { finish() }
        btnRefresh.setOnClickListener { loadDetail() }
        btnClaim.setOnClickListener { claim() }
        findViewById<RecyclerView>(R.id.rv_claims).apply {
            layoutManager = LinearLayoutManager(this@RedPacketActivity)
            adapter = claimAdapter
        }
        loadDetail()
    }

    private fun loadDetail() {
        if (loading || claiming) return
        loading = true
        btnRefresh.isEnabled = false
        btnClaim.isEnabled = false
        if (!hasDetail) tvStatus.text = "正在打开红包…"
        lifecycleScope.launch {
            try {
                val detail = RedPacketRepo.detail(packetId)
                if (isFinishing || isDestroyed) return@launch
                hasDetail = true
                renderDetail(detail)
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) {
                    val message = errorText(e)
                    if (hasDetail) {
                        Toast.makeText(this@RedPacketActivity, "刷新失败：$message", Toast.LENGTH_LONG).show()
                    } else {
                        tvStatus.text = "加载失败：$message"
                        tvEmpty.text = "可点击右上角“刷新”重试"
                    }
                }
            } finally {
                loading = false
                if (!isFinishing && !isDestroyed) {
                    btnRefresh.isEnabled = true
                    if (hasDetail && btnClaim.visibility == View.VISIBLE) btnClaim.isEnabled = true
                }
            }
        }
    }

    private fun renderDetail(detail: JSONObject) {
        val claims = detail.optJSONArray("claims")
        val claimCount = claims?.length() ?: 0
        val total = detail.optInt("total_count", 0)
        val claimedCount = detail.optInt("claimed_count", claimCount)
        val remaining = detail.optInt("remaining_count", (total - claimedCount).coerceAtLeast(0))
        val totalAmount = detail.optInt("total_amount", 0)
        val claimedAmount = detail.optInt("claimed_amount", 0)
        val mine = detail.optInt("my_claim_amount", 0)
        val canClaim = detail.optBoolean("can_claim", false)

        tvCreator.text = detail.optString("creator_name").ifBlank { "好友" } + " 发出的旧聊红包"
        tvTitle.text = detail.optString("title").ifBlank { "恭喜发财，大吉大利" }
        tvMyAmount.visibility = if (mine > 0) View.VISIBLE else View.GONE
        tvMyUnit.visibility = if (mine > 0) View.VISIBLE else View.GONE
        tvMyAmount.text = mine.toString()
        tvStatus.text = when {
            mine > 0 -> "你已领取 $mine 旧币"
            remaining <= 0 -> "手慢了，红包已被抢完"
            canClaim -> "红包仍可领取"
            else -> "暂不可领取"
        }
        tvSummary.text = "已领取 $claimedCount / $total 个，共 $claimedAmount / $totalAmount 旧币"
        btnClaim.visibility = if (canClaim) View.VISIBLE else View.GONE
        btnClaim.isEnabled = true
        btnClaim.text = "拆开红包"

        var maxAmount = 0
        val rows = ArrayList<ClaimRow>()
        if (claims != null) {
            for (i in 0 until claims.length()) {
                val item = claims.optJSONObject(i) ?: continue
                val amount = item.optInt("amount", 0)
                if (amount > maxAmount) maxAmount = amount
                rows.add(
                    ClaimRow(
                        name = item.optString("display_name").ifBlank { "用户 ${item.optLong("uid", 0)}" },
                        avatarUrl = item.optString("avatar_url"),
                        amount = amount,
                        createdAt = item.optLong("created_at", 0)
                    )
                )
            }
        }
        val showBest = remaining == 0 && rows.size > 1 && maxAmount > 0
        claimAdapter.submit(rows, if (showBest) maxAmount else 0)
        tvEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        tvEmpty.text = "还没有人领取"
    }

    private fun claim() {
        if (claiming || loading) return
        claiming = true
        btnClaim.isEnabled = false
        btnClaim.text = "领取中…"
        btnRefresh.isEnabled = false
        lifecycleScope.launch {
            try {
                val (amount, balance) = RedPacketRepo.claim(packetId)
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(
                        this@RedPacketActivity,
                        "领到 $amount 旧币" + if (balance >= 0) "，余额 $balance" else "",
                        Toast.LENGTH_LONG
                    ).show()
                }
                btnClaim.visibility = View.GONE
                claiming = false
                loadDetail()
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@RedPacketActivity, "领取失败：${errorText(e)}", Toast.LENGTH_LONG).show()
                    btnClaim.isEnabled = true
                    btnClaim.text = "拆开红包"
                    btnRefresh.isEnabled = true
                }
            } finally {
                claiming = false
            }
        }
    }

    private fun errorText(e: Exception): String {
        val api = e as? ApiException ?: return e.message ?: "网络错误"
        return when {
            api.code.startsWith("FLOOD_WAIT") -> "操作太频繁，请稍后再试"
            api.code == "UNAUTHORIZED" -> "登录已失效，请返回重新登录"
            api.code.startsWith("HTTP_") -> "主服拒绝了请求（${api.message.take(120)}）"
            else -> api.message.ifBlank { "红包操作失败" }
        }
    }

    private data class ClaimRow(
        val name: String,
        val avatarUrl: String,
        val amount: Int,
        val createdAt: Long
    )

    private inner class ClaimAdapter : RecyclerView.Adapter<ClaimAdapter.VH>() {
        private val items = ArrayList<ClaimRow>()
        private var bestAmount = 0

        fun submit(rows: List<ClaimRow>, best: Int) {
            items.clear()
            items.addAll(rows)
            bestAmount = best
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutInflater.from(parent.context).inflate(R.layout.item_red_packet_claim, parent, false))
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position], bestAmount)
        }

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            private val avatar = view.findViewById<ImageView>(R.id.iv_avatar)
            private val name = view.findViewById<TextView>(R.id.tv_name)
            private val best = view.findViewById<TextView>(R.id.tv_best)
            private val time = view.findViewById<TextView>(R.id.tv_time)
            private val amount = view.findViewById<TextView>(R.id.tv_amount)

            fun bind(row: ClaimRow, bestAmount: Int) {
                name.text = row.name
                avatar.loadAvatar(0, row.avatarUrl, row.name)
                amount.text = "${row.amount} 旧币"
                best.visibility = if (bestAmount > 0 && row.amount == bestAmount) View.VISIBLE else View.GONE
                val timeText = formatClaimTime(row.createdAt)
                time.text = timeText
                time.visibility = if (timeText.isBlank()) View.GONE else View.VISIBLE
                itemView.focusScale(1.02f)
            }
        }
    }
}

private fun formatClaimTime(value: Long): String {
    if (value <= 0) return ""
    val ms = if (value < 100_000_000_000L) value * 1000 else value
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
}
