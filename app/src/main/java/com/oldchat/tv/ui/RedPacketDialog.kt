package com.oldchat.tv.ui

import android.app.Dialog
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.oldchat.tv.R
import com.oldchat.tv.data.RedPacketInfo
import com.oldchat.tv.data.moneyText
import com.oldchat.tv.data.redPacketInfoOf
import com.oldchat.tv.databinding.DialogRedPacketBinding
import org.json.JSONObject

/**
 * 电视端红包面板。
 *
 * 协议现状：api-docs.md 的 31 个白名单方法只把红包作为 `type = 5` 只读消息展示，
 * 能力边界明确写明“不支持拆发红包”，也没有任何领取/查询红包的 RPC。
 * 因此这里完整展示红包信息，并把「开红包」做成默认焦点与首选操作；
 * 领取接口一旦在后端开放，只需在这里补一次 RPC 调用即可。
 */
object RedPacketDialog {

    fun show(activity: AppCompatActivity, message: JSONObject, senderName: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        val info = redPacketInfoOf(message)
        val view = DialogRedPacketBinding.inflate(activity.layoutInflater)
        bind(view, info, senderName)

        val dialog = Dialog(activity, R.style.Theme_OldChatTv_Dialog)
        dialog.setContentView(view.root)
        dialog.setCanceledOnTouchOutside(true)

        view.btnRpClose.setOnClickListener { dialog.dismiss() }
        view.btnRpOpen.setOnClickListener {
            if (info == null || info.packetId.isBlank()) {
                view.tvRpStatus.visibility = View.VISIBLE
                view.tvRpStatus.text = "红包信息不完整，无法领取"
                return@setOnClickListener
            }
            // 文档 §1 能力边界：开放网关不支持拆发红包，没有领取接口。
            view.tvRpStatus.visibility = View.VISIBLE
            view.tvRpStatus.text = "开放网关暂未提供红包领取接口，当前仅支持查看红包信息。"
            activity.toast("当前协议暂不支持领取红包")
        }

        dialog.setOnShowListener {
            // 硬性要求：打开红包后焦点必须落在「开红包」，而不是「返回」。
            view.btnRpOpen.requestFocus()
        }
        dialog.show()
        view.btnRpOpen.post { view.btnRpOpen.requestFocus() }
    }

    private fun bind(view: DialogRedPacketBinding, info: RedPacketInfo?, senderName: String) {
        view.tvRpFrom.text = if (senderName.isBlank()) "红包" else "$senderName 发出的红包"
        view.tvRpGreeting.text = info?.greeting?.ifBlank { "恭喜发财，大吉大利" } ?: "红包"
        view.tvRpAmount.text = info?.let { moneyText(it.amount) }.orEmpty().ifBlank { "红包" }
        view.tvRpCount.text = when {
            info == null || info.count <= 0 -> ""
            else -> "共 ${info.count} 个"
        }
        view.tvRpStatus.visibility = View.GONE
    }
}
